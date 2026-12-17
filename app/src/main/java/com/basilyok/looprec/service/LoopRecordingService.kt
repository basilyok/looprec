package com.basilyok.looprec.service

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.basilyok.looprec.LoopRecApplication
import com.basilyok.looprec.MainActivity
import com.basilyok.looprec.R
import com.basilyok.looprec.audio.LowPowerAudioEngine
import com.basilyok.looprec.model.LoopSettings
import com.basilyok.looprec.util.FormattingUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Low-power foreground microphone service maintaining the rolling audio loop buffer.
 *
 * Key battery optimizations:
 * - Zero notification polling: uses native SystemUI chronometer (`setUsesChronometer(true)`),
 *   avoiding 1 Hz `NotificationManager.notify()` IPC wakeups.
 * - Zero background UI timer ticks: when [RecorderRuntimeState.uiVisible] is false or
 *   `ACTION_SCREEN_OFF` fires, the stats ticker suspends completely (`0` coroutine wakeups/sec).
 * - Holds a non-reference-counted `PARTIAL_WAKE_LOCK` strictly during active capture and
 *   releases it immediately on stop/destroy.
 * - Listens to `ACTION_BATTERY_LOW` to optionally auto-save and stop before battery depletion.
 */
class LoopRecordingService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val exportMutex = Mutex()

    private lateinit var app: LoopRecApplication
    private lateinit var audioEngine: LowPowerAudioEngine

    private var wakeLock: PowerManager.WakeLock? = null
    private var settingsCollectorJob: Job? = null
    private var uiTelemetryJob: Job? = null
    private var sessionStartEpochMs: Long = 0L
    private var currentSettings: LoopSettings = LoopSettings()
    private var isScreenInteractive: Boolean = true
    private var receiversRegistered: Boolean = false

    private val powerAndScreenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenInteractive = false
                    syncPowerFlags()
                }
                Intent.ACTION_SCREEN_ON -> {
                    isScreenInteractive = true
                    syncPowerFlags()
                }
                Intent.ACTION_BATTERY_LOW -> {
                    if (audioEngine.isRunning() && currentSettings.autoStopOnLowBattery) {
                        handleLowBatteryStop()
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        app = application as LoopRecApplication
        val slabDir = File(cacheDir, "loop_slabs")
        audioEngine = LowPowerAudioEngine(
            slabDirectory = slabDir,
            initialLoopDurationSeconds = LoopSettings.DEFAULT_LOOP_SECONDS
        )
        val powerManager = getSystemService(PowerManager::class.java)
        isScreenInteractive = powerManager?.isInteractive ?: true
        wakeLock = powerManager?.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "LoopRec:AudioLoopWakeLock"
        )?.apply {
            setReferenceCounted(false)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startLoopRecording()
            ACTION_SAVE_LOOP -> saveCurrentLoop(fromNotification = intent.getBooleanExtra(EXTRA_FROM_NOTIFICATION, false))
            ACTION_CLEAR_BUFFER -> {
                audioEngine.clearBuffer()
                publishEngineStatsOnce()
                RecorderRuntimeState.emitEvent(RecorderRuntimeState.Event.Message("Loop buffer cleared."))
            }
            ACTION_STOP -> stopLoopRecordingAndService()
            else -> {
                if (!audioEngine.isRunning()) {
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startLoopRecording() {
        if (audioEngine.isRunning()) return

        val hasMicPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasMicPermission) {
            RecorderRuntimeState.update {
                it.copy(
                    isRecording = false,
                    lastErrorMessage = "Microphone permission is required to record."
                )
            }
            stopSelf()
            return
        }

        serviceScope.launch {
            val initialSettings = app.settingsRepository.settingsFlow.first()
            currentSettings = initialSettings
            sessionStartEpochMs = System.currentTimeMillis()

            val foregroundStarted = runCatching {
                val notification = buildRecordingNotification(initialSettings)
                val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                } else {
                    0
                }
                ServiceCompat.startForeground(
                    this@LoopRecordingService,
                    NOTIFICATION_ID_RECORDING,
                    notification,
                    fgsType
                )
            }.isSuccess

            if (!foregroundStarted) {
                RecorderRuntimeState.update {
                    it.copy(
                        isRecording = false,
                        lastErrorMessage = "Could not start foreground microphone service."
                    )
                }
                stopSelf()
                return@launch
            }

            acquireWakeLockSafely()
            registerSystemReceivers()
            syncPowerFlags()

            var startupError: String? = null
            audioEngine.start(
                preset = initialSettings.qualityPreset,
                loopDurationSeconds = initialSettings.clampedLoopSeconds,
                onFatalError = { errorMsg ->
                    startupError = errorMsg
                    serviceScope.launch {
                        RecorderRuntimeState.update {
                            it.copy(isRecording = false, lastErrorMessage = errorMsg)
                        }
                        stopLoopRecordingAndService()
                    }
                }
            )

            if (!audioEngine.isRunning()) {
                RecorderRuntimeState.update {
                    it.copy(
                        isRecording = false,
                        lastErrorMessage = startupError ?: "Unable to start audio capture."
                    )
                }
                stopLoopRecordingAndService()
                return@launch
            }

            val activeCfg = audioEngine.getActiveConfig()
            RecorderRuntimeState.update {
                it.copy(
                    isRecording = true,
                    bufferedDurationMs = 0L,
                    targetLoopDurationMs = initialSettings.clampedLoopSeconds * 1_000L,
                    bufferedBytes = 0L,
                    sealedSlabCount = 0,
                    normalizedInputLevel = 0f,
                    activeSampleRateHz = activeCfg?.sampleRateHz ?: initialSettings.qualityPreset.sampleRateHz,
                    activeChannelCount = activeCfg?.channelCount ?: initialSettings.qualityPreset.channelCount,
                    activeBitRateBps = activeCfg?.bitRateBps ?: initialSettings.qualityPreset.bitRateBps,
                    activePreset = initialSettings.qualityPreset,
                    lastErrorMessage = null
                )
            }

            observeLiveSettingsChanges()
            observeUiTelemetryTicker()
        }
    }

    private fun observeLiveSettingsChanges() {
        settingsCollectorJob?.cancel()
        settingsCollectorJob = serviceScope.launch {
            app.settingsRepository.settingsFlow.collectLatest { newSettings ->
                val previous = currentSettings
                currentSettings = newSettings
                syncPowerFlags()

                if (!audioEngine.isRunning()) return@collectLatest

                // Dynamic loop length update happens seamlessly in place without dropping audio
                if (newSettings.clampedLoopSeconds != previous.clampedLoopSeconds) {
                    audioEngine.updateLoopDurationSeconds(newSettings.clampedLoopSeconds)
                    RecorderRuntimeState.update {
                        it.copy(targetLoopDurationMs = newSettings.clampedLoopSeconds * 1_000L)
                    }
                    publishEngineStatsOnce()
                    updateForegroundNotification(newSettings)
                }

                // Audio quality preset change reconfigures hardware sample rate & AAC encoder
                if (newSettings.qualityPreset != previous.qualityPreset) {
                    withContext(Dispatchers.IO) {
                        audioEngine.stop()
                        audioEngine.start(
                            preset = newSettings.qualityPreset,
                            loopDurationSeconds = newSettings.clampedLoopSeconds,
                            onFatalError = { err ->
                                serviceScope.launch {
                                    RecorderRuntimeState.update {
                                        it.copy(isRecording = false, lastErrorMessage = err)
                                    }
                                    stopLoopRecordingAndService()
                                }
                            }
                        )
                    }
                    val activeCfg = audioEngine.getActiveConfig()
                    RecorderRuntimeState.update {
                        it.copy(
                            bufferedDurationMs = 0L,
                            bufferedBytes = 0L,
                            activeSampleRateHz = activeCfg?.sampleRateHz ?: newSettings.qualityPreset.sampleRateHz,
                            activeChannelCount = activeCfg?.channelCount ?: newSettings.qualityPreset.channelCount,
                            activeBitRateBps = activeCfg?.bitRateBps ?: newSettings.qualityPreset.bitRateBps,
                            activePreset = newSettings.qualityPreset
                        )
                    }
                    updateForegroundNotification(newSettings)
                    RecorderRuntimeState.emitEvent(
                        RecorderRuntimeState.Event.Message(
                            "Switched quality to ${newSettings.qualityPreset.title}."
                        )
                    )
                }
            }
        }
    }

    /**
     * Runs a lightweight UI telemetry refresh ONLY when the user is actively looking at the app
     * with the screen on. When backgrounded or screen-off, this coroutine suspends completely
     * (0 timer wakeups per second).
     */
    private fun observeUiTelemetryTicker() {
        uiTelemetryJob?.cancel()
        uiTelemetryJob = serviceScope.launch {
            combine(
                RecorderRuntimeState.uiVisible,
                app.settingsRepository.settingsFlow
            ) { uiVisible, settings ->
                uiVisible to settings.showLiveLevelMeter
            }.collectLatest { (uiVisible, showMeter) ->
                syncPowerFlags()
                if (!uiVisible || !audioEngine.isRunning()) {
                    return@collectLatest
                }
                val intervalMs = if (showMeter) 250L else 1_000L
                while (isActive && audioEngine.isRunning() && isScreenInteractive) {
                    publishEngineStatsOnce()
                    delay(intervalMs)
                }
            }
        }
    }

    private fun publishEngineStatsOnce() {
        if (!audioEngine.isRunning()) return
        val stats = audioEngine.getBufferStats()
        val level = audioEngine.getNormalizedInputLevel()
        RecorderRuntimeState.update { state ->
            state.copy(
                bufferedDurationMs = stats.bufferedDurationMs,
                targetLoopDurationMs = stats.maxDurationUs / 1_000L,
                bufferedBytes = stats.bufferedBytes,
                sealedSlabCount = stats.sealedSlabCount,
                normalizedInputLevel = level
            )
        }
    }

    private fun saveCurrentLoop(fromNotification: Boolean) {
        if (!audioEngine.isRunning()) return
        serviceScope.launch {
            exportMutex.withLock {
                RecorderRuntimeState.update { it.copy(isSaving = true) }
                try {
                    val nowEpochMs = System.currentTimeMillis()
                    val (clipId, outputFile) = app.savedClipsRepository.allocateNewExportTarget(nowEpochMs)
                    val activeCfg = audioEngine.getActiveConfig()

                    val exportResult = withContext(Dispatchers.IO) {
                        audioEngine.exportCurrentLoop(outputFile)
                    }

                    exportResult.fold(
                        onSuccess = { res ->
                            val savedClip = app.savedClipsRepository.registerSavedClip(
                                id = clipId,
                                audioFile = res.file,
                                createdAtEpochMs = nowEpochMs,
                                durationMs = res.durationMs,
                                sizeBytes = res.sizeBytes,
                                sampleRateHz = activeCfg?.sampleRateHz ?: currentSettings.qualityPreset.sampleRateHz,
                                channelCount = activeCfg?.channelCount ?: currentSettings.qualityPreset.channelCount,
                                bitRateBps = activeCfg?.bitRateBps ?: currentSettings.qualityPreset.bitRateBps
                            )
                            RecorderRuntimeState.emitEvent(
                                RecorderRuntimeState.Event.ClipSaved(savedClip)
                            )
                            if (fromNotification || !RecorderRuntimeState.uiVisible.value) {
                                postSavedClipNotification(
                                    title = "Loop saved (${FormattingUtils.formatClockDuration(savedClip.durationMs)})",
                                    body = "${savedClip.displayName} · ${FormattingUtils.formatByteSize(savedClip.sizeBytes)}"
                                )
                            }
                        },
                        onFailure = { err ->
                            val msg = err.message ?: "Failed to save loop."
                            RecorderRuntimeState.emitEvent(RecorderRuntimeState.Event.Message(msg))
                        }
                    )
                } finally {
                    RecorderRuntimeState.update { it.copy(isSaving = false) }
                }
            }
        }
    }

    private fun handleLowBatteryStop() {
        serviceScope.launch {
            if (currentSettings.autoSaveOnLowBatteryStop &&
                audioEngine.getBufferStats().bufferedDurationMs >= 1_000L
            ) {
                exportMutex.withLock {
                    val now = System.currentTimeMillis()
                    val (clipId, outputFile) = app.savedClipsRepository.allocateNewExportTarget(now)
                    val cfg = audioEngine.getActiveConfig()
                    val res = withContext(Dispatchers.IO) {
                        audioEngine.exportCurrentLoop(outputFile)
                    }.getOrNull()
                    if (res != null) {
                        app.savedClipsRepository.registerSavedClip(
                            id = clipId,
                            audioFile = res.file,
                            createdAtEpochMs = now,
                            durationMs = res.durationMs,
                            sizeBytes = res.sizeBytes,
                            sampleRateHz = cfg?.sampleRateHz ?: currentSettings.qualityPreset.sampleRateHz,
                            channelCount = cfg?.channelCount ?: currentSettings.qualityPreset.channelCount,
                            bitRateBps = cfg?.bitRateBps ?: currentSettings.qualityPreset.bitRateBps,
                            customTitle = "Low-Battery AutoSave (${FormattingUtils.formatClockDuration(res.durationMs)})"
                        )
                    }
                }
            }
            postSavedClipNotification(
                title = "LoopRec paused for low battery",
                body = if (currentSettings.autoSaveOnLowBatteryStop) {
                    "Your rolling loop buffer was automatically saved before stopping."
                } else {
                    "Loop recording stopped automatically to conserve remaining battery."
                }
            )
            stopLoopRecordingAndService()
        }
    }

    private fun stopLoopRecordingAndService() {
        settingsCollectorJob?.cancel()
        uiTelemetryJob?.cancel()
        unregisterSystemReceivers()

        val engineRef = audioEngine
        if (engineRef.isRunning()) {
            engineRef.stop()
            engineRef.clearBuffer()
        }

        releaseWakeLockSafely()

        RecorderRuntimeState.update {
            it.copy(
                isRecording = false,
                isSaving = false,
                bufferedDurationMs = 0L,
                bufferedBytes = 0L,
                sealedSlabCount = 0,
                normalizedInputLevel = 0f
            )
        }

        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun syncPowerFlags() {
        val uiEffectivelyVisible = RecorderRuntimeState.uiVisible.value && isScreenInteractive
        audioEngine.updatePowerFlags(
            ecoCoalescedReads = currentSettings.ecoCoalescedReads,
            uiVisible = uiEffectivelyVisible,
            showLevelMeter = currentSettings.showLiveLevelMeter
        )
    }

    private fun acquireWakeLockSafely() {
        runCatching {
            val wl = wakeLock ?: return
            if (!wl.isHeld) {
                // Bounded 12-hour acquisition prevents orphaned infinite wake locks
                wl.acquire(12L * 60L * 60L * 1_000L)
            }
        }
    }

    private fun releaseWakeLockSafely() {
        runCatching {
            val wl = wakeLock ?: return
            if (wl.isHeld) {
                wl.release()
            }
        }
    }

    private fun registerSystemReceivers() {
        if (receiversRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_BATTERY_LOW)
        }
        ContextCompat.registerReceiver(
            this,
            powerAndScreenReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        receiversRegistered = true
    }

    private fun unregisterSystemReceivers() {
        if (!receiversRegistered) return
        runCatching { unregisterReceiver(powerAndScreenReceiver) }
        receiversRegistered = false
    }

    private fun updateForegroundNotification(settings: LoopSettings) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (hasNotificationPermission()) {
            manager.notify(NOTIFICATION_ID_RECORDING, buildRecordingNotification(settings))
        }
    }

    private fun buildRecordingNotification(settings: LoopSettings): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            REQ_OPEN_APP,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val saveLoopIntent = PendingIntent.getService(
            this,
            REQ_SAVE_LOOP,
            Intent(this, LoopRecordingService::class.java).apply {
                action = ACTION_SAVE_LOOP
                putExtra(EXTRA_FROM_NOTIFICATION, true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            REQ_STOP_LOOP,
            Intent(this, LoopRecordingService::class.java).apply {
                action = ACTION_STOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val windowLabel = FormattingUtils.formatLoopWindowShort(settings.clampedLoopSeconds)
        val contentText = "Keeping last $windowLabel · ${settings.qualityPreset.specsLabel}"

        return NotificationCompat.Builder(this, LoopRecApplication.CHANNEL_ACTIVE_RECORDING)
            .setSmallIcon(R.drawable.ic_stat_loop_mic)
            .setContentTitle("Loop recording active")
            .setContentText(contentText)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setUsesChronometer(true)
            .setWhen(sessionStartEpochMs.takeIf { it > 0L } ?: System.currentTimeMillis())
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(
                0,
                getString(R.string.notif_action_save),
                saveLoopIntent
            )
            .addAction(
                0,
                getString(R.string.notif_action_stop),
                stopIntent
            )
            .build()
    }

    private fun postSavedClipNotification(title: String, body: String) {
        if (!hasNotificationPermission()) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val openAppIntent = PendingIntent.getActivity(
            this,
            REQ_OPEN_SAVED,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(this, LoopRecApplication.CHANNEL_SAVED_CLIPS)
            .setSmallIcon(R.drawable.ic_stat_loop_mic)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openAppIntent)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID_SAVED, notification)
    }

    private fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    override fun onDestroy() {
        unregisterSystemReceivers()
        if (audioEngine.isRunning()) {
            audioEngine.stop()
            audioEngine.clearBuffer()
        }
        releaseWakeLockSafely()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.basilyok.looprec.action.START"
        const val ACTION_STOP = "com.basilyok.looprec.action.STOP"
        const val ACTION_SAVE_LOOP = "com.basilyok.looprec.action.SAVE_LOOP"
        const val ACTION_CLEAR_BUFFER = "com.basilyok.looprec.action.CLEAR_BUFFER"

        private const val EXTRA_FROM_NOTIFICATION = "extra_from_notification"

        private const val NOTIFICATION_ID_RECORDING = 1001
        private const val NOTIFICATION_ID_SAVED = 1002

        private const val REQ_OPEN_APP = 10
        private const val REQ_SAVE_LOOP = 11
        private const val REQ_STOP_LOOP = 12
        private const val REQ_OPEN_SAVED = 13

        fun startRecording(context: Context) {
            val intent = Intent(context, LoopRecordingService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stopRecording(context: Context) {
            val intent = Intent(context, LoopRecordingService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun saveCurrentLoop(context: Context) {
            val intent = Intent(context, LoopRecordingService::class.java).apply {
                action = ACTION_SAVE_LOOP
            }
            context.startService(intent)
        }

        fun clearBuffer(context: Context) {
            val intent = Intent(context, LoopRecordingService::class.java).apply {
                action = ACTION_CLEAR_BUFFER
            }
            context.startService(intent)
        }
    }
}
