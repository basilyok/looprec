package com.basilyok.looprec.service

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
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
import com.basilyok.looprec.audio.M4aLoopExporter
import com.basilyok.looprec.model.LoopSettings
import com.basilyok.looprec.model.SavedClip
import com.basilyok.looprec.tasker.TaskerClipInfo
import com.basilyok.looprec.tasker.TaskerCommandBus
import com.basilyok.looprec.tasker.TaskerCommandResult
import com.basilyok.looprec.util.FormattingUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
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
import java.util.Collections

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
    private val pendingTaskerRequests: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    private lateinit var app: LoopRecApplication
    private lateinit var audioEngine: LowPowerAudioEngine

    private var wakeLock: PowerManager.WakeLock? = null
    private var settingsCollectorJob: Job? = null
    private var uiTelemetryJob: Job? = null
    private var sessionStartEpochMs: Long = 0L
    private var currentSettings: LoopSettings = LoopSettings()
    private var isScreenInteractive: Boolean = true
    private var receiversRegistered: Boolean = false

    // Extended clip ("save last X & keep recording") state
    private var extendedStartWallMs: Long = 0L
    private var extendedPreRollMs: Long = 0L
    private var extendedCapJob: Job? = null
    private var stopRequested: Boolean = false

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
        activeInstance = this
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
        val requestId = intent?.getStringExtra(EXTRA_TASKER_REQUEST_ID)?.takeIf { it.isNotBlank() }
        if (requestId != null) {
            pendingTaskerRequests.add(requestId)
        }
        val customTitle = intent?.getStringExtra(EXTRA_CUSTOM_TITLE)?.takeIf { it.isNotBlank() }

        when (intent?.action) {
            ACTION_START -> startLoopRecording(requestId)
            ACTION_SAVE_LOOP -> saveCurrentLoop(
                fromNotification = intent.getBooleanExtra(EXTRA_FROM_NOTIFICATION, false),
                requestId = requestId,
                customTitle = customTitle
            )
            ACTION_SAVE_AND_CONTINUE -> startExtendedClip(requestId)
            ACTION_FINISH_CLIP -> finishExtendedClip(
                fromNotification = intent.getBooleanExtra(EXTRA_FROM_NOTIFICATION, false),
                requestId = requestId,
                customTitle = customTitle
            )
            ACTION_DISCARD_CLIP -> discardExtendedClip(requestId)
            ACTION_CLEAR_BUFFER -> clearBuffer(requestId)
            ACTION_STOP -> requestStop(requestId)
            else -> {
                completeTasker(
                    requestId,
                    TaskerCommandResult(
                        success = false,
                        status = "unknown_action",
                        isRecording = audioEngine.isRunning(),
                        isExtendedCapture = audioEngine.isExtendedCaptureActive(),
                        errorMessage = "Unsupported service action."
                    )
                )
                if (!audioEngine.isRunning()) {
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun clearBuffer(requestId: String?) {
        if (!audioEngine.isRunning()) {
            completeTasker(
                requestId,
                TaskerCommandResult(
                    success = false,
                    status = "not_recording",
                    isRecording = false,
                    isExtendedCapture = false,
                    errorMessage = "LoopRec is not currently recording."
                )
            )
            return
        }
        if (audioEngine.isExtendedCaptureActive()) {
            val msg = "Finish or discard the current clip before resetting the buffer."
            RecorderRuntimeState.emitEvent(RecorderRuntimeState.Event.Message(msg))
            completeTasker(
                requestId,
                TaskerCommandResult(
                    success = false,
                    status = "extended_capture_active",
                    isRecording = true,
                    isExtendedCapture = true,
                    errorMessage = msg
                )
            )
            return
        }
        audioEngine.clearBuffer()
        publishEngineStatsOnce()
        RecorderRuntimeState.emitEvent(RecorderRuntimeState.Event.Message("Loop buffer cleared."))
        completeTasker(
            requestId,
            TaskerCommandResult(
                success = true,
                status = "buffer_reset",
                isRecording = true,
                isExtendedCapture = false
            )
        )
    }

    private fun startLoopRecording(requestId: String?) {
        if (audioEngine.isRunning()) {
            completeTasker(
                requestId,
                TaskerCommandResult(
                    success = true,
                    status = "already_recording",
                    isRecording = true,
                    isExtendedCapture = audioEngine.isExtendedCaptureActive()
                )
            )
            return
        }
        stopRequested = false

        val hasMicPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasMicPermission) {
            val msg = "Microphone permission is required to record."
            RecorderRuntimeState.update {
                it.copy(
                    isRecording = false,
                    lastErrorMessage = msg
                )
            }
            completeTasker(
                requestId,
                TaskerCommandResult(
                    success = false,
                    status = "permission_denied",
                    isRecording = false,
                    errorMessage = msg
                )
            )
            stopSelf()
            return
        }

        serviceScope.launch {
            val initialSettings = app.settingsRepository.settingsFlow.first()
            currentSettings = initialSettings
            sessionStartEpochMs = System.currentTimeMillis()

            val fgsResult = runCatching {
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
            }

            if (fgsResult.isFailure) {
                val fgsErr = fgsResult.exceptionOrNull()
                val blocked = fgsErr != null && isBackgroundStartRestriction(fgsErr)
                val msg = if (blocked) {
                    "Android blocked starting the microphone from the background."
                } else {
                    fgsErr?.message ?: "Could not start foreground microphone service."
                }
                RecorderRuntimeState.update {
                    it.copy(
                        isRecording = false,
                        lastErrorMessage = msg
                    )
                }
                completeTasker(
                    requestId,
                    TaskerCommandResult(
                        success = false,
                        status = if (blocked) "background_start_blocked" else "start_failed",
                        isRecording = false,
                        errorMessage = msg,
                        backgroundStartBlocked = blocked
                    )
                )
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
                        requestStop()
                    }
                }
            )

            if (!audioEngine.isRunning()) {
                val msg = startupError ?: "Unable to start audio capture."
                RecorderRuntimeState.update {
                    it.copy(
                        isRecording = false,
                        lastErrorMessage = msg
                    )
                }
                completeTasker(
                    requestId,
                    TaskerCommandResult(
                        success = false,
                        status = "engine_start_failed",
                        isRecording = false,
                        errorMessage = msg
                    )
                )
                requestStop()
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

            completeTasker(
                requestId,
                TaskerCommandResult(
                    success = true,
                    status = "recording_started",
                    isRecording = true,
                    isExtendedCapture = false
                )
            )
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
                    // Restarting the encoder resets the buffer, so save any in-progress clip first.
                    exportMutex.withLock {
                        if (audioEngine.isExtendedCaptureActive()) {
                            finishExtendedClipLocked(notify = false)
                        }
                    }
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
                                    requestStop()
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
                normalizedInputLevel = level,
                isExtendedCapture = stats.isPinned,
                extendedClipDurationMs = if (stats.isPinned) stats.pinnedDurationMs else 0L
            )
        }
    }

    /**
     * Shared export → register → notify pipeline. Runs non-cancellably so a clip that has
     * started exporting is never left half-written if the service scope is torn down.
     */
    private suspend fun exportAndRegister(
        titlePrefix: String,
        notify: Boolean,
        customTitleOverride: String? = null,
        exporter: (File) -> Result<M4aLoopExporter.ExportResult>
    ): Result<SavedClip> = withContext(NonCancellable) {
        val nowEpochMs = System.currentTimeMillis()
        val (clipId, outputFile) = app.savedClipsRepository.allocateNewExportTarget(nowEpochMs)
        val activeCfg = audioEngine.getActiveConfig()

        val exportResult = withContext(Dispatchers.IO) { exporter(outputFile) }

        exportResult.fold(
            onSuccess = { res ->
                val cleanedOverride = customTitleOverride?.trim()?.takeIf { it.isNotEmpty() }
                val savedClip = app.savedClipsRepository.registerSavedClip(
                    id = clipId,
                    audioFile = res.file,
                    createdAtEpochMs = nowEpochMs,
                    durationMs = res.durationMs,
                    sizeBytes = res.sizeBytes,
                    sampleRateHz = activeCfg?.sampleRateHz ?: currentSettings.qualityPreset.sampleRateHz,
                    channelCount = activeCfg?.channelCount ?: currentSettings.qualityPreset.channelCount,
                    bitRateBps = activeCfg?.bitRateBps ?: currentSettings.qualityPreset.bitRateBps,
                    customTitle = cleanedOverride
                        ?: FormattingUtils.buildDefaultClipTitle(nowEpochMs, res.durationMs, titlePrefix),
                    titleManuallyEdited = cleanedOverride != null
                )
                app.cloudWorkScheduler.onClipSaved(savedClip.id)
                RecorderRuntimeState.emitEvent(RecorderRuntimeState.Event.ClipSaved(savedClip))
                if (notify || !RecorderRuntimeState.uiVisible.value) {
                    postSavedClipNotification(
                        title = "$titlePrefix saved (${FormattingUtils.formatClockDuration(savedClip.durationMs)})",
                        body = "${savedClip.displayName} · ${FormattingUtils.formatByteSize(savedClip.sizeBytes)}"
                    )
                }
                Result.success(savedClip)
            },
            onFailure = { err ->
                val msg = err.message ?: "Failed to save clip."
                RecorderRuntimeState.emitEvent(RecorderRuntimeState.Event.Message(msg))
                Result.failure(err)
            }
        )
    }

    private fun saveCurrentLoop(
        fromNotification: Boolean,
        requestId: String? = null,
        customTitle: String? = null
    ) {
        if (!audioEngine.isRunning()) {
            completeTasker(
                requestId,
                TaskerCommandResult(
                    success = false,
                    status = "not_recording",
                    isRecording = false,
                    isExtendedCapture = false,
                    errorMessage = "LoopRec is not currently recording."
                )
            )
            return
        }
        serviceScope.launch {
            exportMutex.withLock {
                if (!audioEngine.isRunning()) {
                    completeTasker(
                        requestId,
                        TaskerCommandResult(
                            success = false,
                            status = "not_recording",
                            isRecording = false,
                            isExtendedCapture = false,
                            errorMessage = "LoopRec is not currently recording."
                        )
                    )
                    return@withLock
                }
                RecorderRuntimeState.update { it.copy(isSaving = true) }
                try {
                    val saveResult = exportAndRegister(
                        titlePrefix = "Loop",
                        notify = fromNotification,
                        customTitleOverride = customTitle
                    ) { file ->
                        audioEngine.exportCurrentLoop(file)
                    }
                    saveResult.fold(
                        onSuccess = { clip ->
                            completeTasker(
                                requestId,
                                TaskerCommandResult(
                                    success = true,
                                    status = "loop_saved",
                                    isRecording = audioEngine.isRunning(),
                                    isExtendedCapture = audioEngine.isExtendedCaptureActive(),
                                    clip = clip.toTaskerClipInfo()
                                )
                            )
                        },
                        onFailure = { err ->
                            completeTasker(
                                requestId,
                                TaskerCommandResult(
                                    success = false,
                                    status = "save_failed",
                                    isRecording = audioEngine.isRunning(),
                                    isExtendedCapture = audioEngine.isExtendedCaptureActive(),
                                    errorMessage = err.message ?: "Failed to save loop."
                                )
                            )
                        }
                    )
                } finally {
                    RecorderRuntimeState.update { it.copy(isSaving = false) }
                }
            }
        }
    }

    // ---------------------------------------------------------------------------------------
    // Extended clip: "Save last X & keep recording"
    // ---------------------------------------------------------------------------------------

    private fun startExtendedClip(requestId: String? = null) {
        if (!audioEngine.isRunning() || stopRequested) {
            completeTasker(
                requestId,
                TaskerCommandResult(
                    success = false,
                    status = "not_recording",
                    isRecording = false,
                    isExtendedCapture = false,
                    errorMessage = "LoopRec is not currently recording."
                )
            )
            return
        }
        serviceScope.launch {
            exportMutex.withLock {
                if (!audioEngine.isRunning() || stopRequested) {
                    completeTasker(
                        requestId,
                        TaskerCommandResult(
                            success = false,
                            status = "not_recording",
                            isRecording = false,
                            isExtendedCapture = false,
                            errorMessage = "LoopRec is not currently recording."
                        )
                    )
                    return@withLock
                }
                if (audioEngine.isExtendedCaptureActive()) {
                    completeTasker(
                        requestId,
                        TaskerCommandResult(
                            success = true,
                            status = "extended_already_active",
                            isRecording = true,
                            isExtendedCapture = true
                        )
                    )
                    return@withLock
                }
                val preRollUs = audioEngine.beginExtendedCapture()
                if (preRollUs == null) {
                    completeTasker(
                        requestId,
                        TaskerCommandResult(
                            success = false,
                            status = "no_buffered_audio",
                            isRecording = audioEngine.isRunning(),
                            isExtendedCapture = false,
                            errorMessage = "No buffered audio is available to start an extended clip."
                        )
                    )
                    return@withLock
                }
                extendedStartWallMs = System.currentTimeMillis()
                extendedPreRollMs = preRollUs / 1_000L
                RecorderRuntimeState.update {
                    it.copy(
                        isExtendedCapture = true,
                        extendedPreRollMs = extendedPreRollMs,
                        extendedClipDurationMs = extendedPreRollMs
                    )
                }
                updateForegroundNotification(currentSettings)

                // Single safety-cap timer (no polling): auto-finish very long clips.
                extendedCapJob?.cancel()
                extendedCapJob = serviceScope.launch {
                    delay(EXTENDED_CLIP_MAX_MS)
                    extendedCapJob = null
                    exportMutex.withLock {
                        if (audioEngine.isExtendedCaptureActive()) {
                            finishExtendedClipLocked(notify = true)
                        }
                    }
                    RecorderRuntimeState.emitEvent(
                        RecorderRuntimeState.Event.Message(
                            "Clip reached the ${EXTENDED_CLIP_MAX_MS / 3_600_000L}h limit and was saved."
                        )
                    )
                }

                RecorderRuntimeState.emitEvent(
                    RecorderRuntimeState.Event.Message(
                        "Saving last ${FormattingUtils.formatClockDuration(extendedPreRollMs)} and continuing — tap Finish to save."
                    )
                )
                completeTasker(
                    requestId,
                    TaskerCommandResult(
                        success = true,
                        status = "extended_capture_started",
                        isRecording = true,
                        isExtendedCapture = true
                    )
                )
            }
        }
    }

    private fun finishExtendedClip(
        fromNotification: Boolean,
        requestId: String? = null,
        customTitle: String? = null
    ) {
        serviceScope.launch {
            exportMutex.withLock {
                if (!audioEngine.isExtendedCaptureActive()) {
                    completeTasker(
                        requestId,
                        TaskerCommandResult(
                            success = false,
                            status = "no_extended_clip",
                            isRecording = audioEngine.isRunning(),
                            isExtendedCapture = false,
                            errorMessage = "No extended clip is currently active."
                        )
                    )
                    return@withLock
                }
                val res = finishExtendedClipLocked(
                    notify = fromNotification,
                    customTitleOverride = customTitle
                )
                res.fold(
                    onSuccess = { clip ->
                        completeTasker(
                            requestId,
                            TaskerCommandResult(
                                success = true,
                                status = "extended_clip_saved",
                                isRecording = audioEngine.isRunning(),
                                isExtendedCapture = false,
                                clip = clip.toTaskerClipInfo()
                            )
                        )
                    },
                    onFailure = { err ->
                        completeTasker(
                            requestId,
                            TaskerCommandResult(
                                success = false,
                                status = "save_failed",
                                isRecording = audioEngine.isRunning(),
                                isExtendedCapture = false,
                                errorMessage = err.message ?: "Failed to save extended clip."
                            )
                        )
                    }
                )
            }
        }
    }

    /** Must be called while holding [exportMutex]. */
    private suspend fun finishExtendedClipLocked(
        notify: Boolean,
        titlePrefix: String = "Extended Clip",
        customTitleOverride: String? = null
    ): Result<SavedClip> {
        val capJob = extendedCapJob
        extendedCapJob = null
        if (capJob != null && capJob !== currentCoroutineContext()[Job]) capJob.cancel()

        RecorderRuntimeState.update { it.copy(isSaving = true) }
        return try {
            exportAndRegister(
                titlePrefix = titlePrefix,
                notify = notify,
                customTitleOverride = customTitleOverride
            ) { file ->
                audioEngine.finishExtendedCapture(file)
            }
        } finally {
            resetExtendedState()
            RecorderRuntimeState.update { it.copy(isSaving = false) }
            if (audioEngine.isRunning() && !stopRequested) {
                updateForegroundNotification(currentSettings)
                publishEngineStatsOnce()
            }
        }
    }

    private fun discardExtendedClip(requestId: String? = null) {
        serviceScope.launch {
            exportMutex.withLock {
                if (!audioEngine.isExtendedCaptureActive()) {
                    completeTasker(
                        requestId,
                        TaskerCommandResult(
                            success = false,
                            status = "no_extended_clip",
                            isRecording = audioEngine.isRunning(),
                            isExtendedCapture = false,
                            errorMessage = "No extended clip is currently active."
                        )
                    )
                    return@withLock
                }
                extendedCapJob?.cancel()
                extendedCapJob = null
                audioEngine.cancelExtendedCapture()
                resetExtendedState()
                if (audioEngine.isRunning()) {
                    updateForegroundNotification(currentSettings)
                    publishEngineStatsOnce()
                }
                RecorderRuntimeState.emitEvent(
                    RecorderRuntimeState.Event.Message("Clip discarded. Loop recording continues.")
                )
                completeTasker(
                    requestId,
                    TaskerCommandResult(
                        success = true,
                        status = "extended_clip_discarded",
                        isRecording = audioEngine.isRunning(),
                        isExtendedCapture = false
                    )
                )
            }
        }
    }

    private fun resetExtendedState() {
        extendedStartWallMs = 0L
        extendedPreRollMs = 0L
        RecorderRuntimeState.update {
            it.copy(isExtendedCapture = false, extendedClipDurationMs = 0L, extendedPreRollMs = 0L)
        }
    }

    private fun handleLowBatteryStop() {
        if (stopRequested) return
        serviceScope.launch {
            var savedSomething = false
            exportMutex.withLock {
                if (audioEngine.isExtendedCaptureActive()) {
                    savedSomething = finishExtendedClipLocked(
                        notify = false,
                        titlePrefix = "Low-Battery Clip"
                    ).isSuccess
                } else if (currentSettings.autoSaveOnLowBatteryStop &&
                    audioEngine.getBufferStats().bufferedDurationMs >= 1_000L
                ) {
                    savedSomething = exportAndRegister(
                        titlePrefix = "Low-Battery AutoSave",
                        notify = false
                    ) { file -> audioEngine.exportCurrentLoop(file) }.isSuccess
                }
            }
            postSavedClipNotification(
                title = "LoopRec paused for low battery",
                body = if (savedSomething) {
                    "Your audio was automatically saved before stopping."
                } else {
                    "Loop recording stopped automatically to conserve remaining battery."
                }
            )
            requestStop()
        }
    }

    /**
     * Stops recording. If an extended clip is in progress it is finished and saved first so
     * the user never loses it by tapping Stop.
     */
    private fun requestStop(requestId: String? = null) {
        if (!audioEngine.isRunning() && !audioEngine.isExtendedCaptureActive() && !stopRequested) {
            completeTasker(
                requestId,
                TaskerCommandResult(
                    success = true,
                    status = "already_stopped",
                    isRecording = false,
                    isExtendedCapture = false
                )
            )
            stopSelf()
            return
        }
        if (stopRequested) {
            completeTasker(
                requestId,
                TaskerCommandResult(
                    success = true,
                    status = "stopping",
                    isRecording = false,
                    isExtendedCapture = false
                )
            )
            return
        }
        stopRequested = true
        serviceScope.launch {
            var savedClip: SavedClip? = null
            exportMutex.withLock {
                if (audioEngine.isExtendedCaptureActive()) {
                    savedClip = finishExtendedClipLocked(
                        notify = !RecorderRuntimeState.uiVisible.value
                    ).getOrNull()
                }
            }
            teardownAndStopSelf()
            completeTasker(
                requestId,
                TaskerCommandResult(
                    success = true,
                    status = "stopped",
                    isRecording = false,
                    isExtendedCapture = false,
                    clip = savedClip?.toTaskerClipInfo()
                )
            )
        }
    }

    private fun teardownAndStopSelf() {
        settingsCollectorJob?.cancel()
        uiTelemetryJob?.cancel()
        extendedCapJob?.cancel()
        extendedCapJob = null
        unregisterSystemReceivers()

        val engineRef = audioEngine
        if (engineRef.isRunning()) {
            engineRef.stop()
        }
        engineRef.cancelExtendedCapture()
        engineRef.clearBuffer()

        releaseWakeLockSafely()

        extendedStartWallMs = 0L
        extendedPreRollMs = 0L
        RecorderRuntimeState.update {
            it.copy(
                isRecording = false,
                isSaving = false,
                bufferedDurationMs = 0L,
                bufferedBytes = 0L,
                sealedSlabCount = 0,
                normalizedInputLevel = 0f,
                isExtendedCapture = false,
                extendedClipDurationMs = 0L,
                extendedPreRollMs = 0L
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

        val builder = NotificationCompat.Builder(this, LoopRecApplication.CHANNEL_ACTIVE_RECORDING)
            .setSmallIcon(R.drawable.ic_stat_loop_mic)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setUsesChronometer(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        if (extendedStartWallMs > 0L) {
            val finishClipIntent = PendingIntent.getService(
                this,
                REQ_FINISH_CLIP,
                Intent(this, LoopRecordingService::class.java).apply {
                    action = ACTION_FINISH_CLIP
                    putExtra(EXTRA_FROM_NOTIFICATION, true)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            // Chronometer counts the full clip length (pre-roll + live) with zero polling.
            return builder
                .setContentTitle("Recording clip — loop continues")
                .setContentText(
                    "Includes ${FormattingUtils.formatClockDuration(extendedPreRollMs)} pre-roll · tap Finish Clip to save"
                )
                .setWhen(extendedStartWallMs - extendedPreRollMs)
                .addAction(0, getString(R.string.notif_action_finish_clip), finishClipIntent)
                .addAction(0, getString(R.string.notif_action_stop_save), stopIntent)
                .build()
        }

        val saveContinueIntent = PendingIntent.getService(
            this,
            REQ_SAVE_CONTINUE,
            Intent(this, LoopRecordingService::class.java).apply {
                action = ACTION_SAVE_AND_CONTINUE
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val windowLabel = FormattingUtils.formatLoopWindowShort(settings.clampedLoopSeconds)
        val contentText = "Keeping last $windowLabel · ${settings.qualityPreset.specsLabel}"

        return builder
            .setContentTitle("Loop recording active")
            .setContentText(contentText)
            .setWhen(sessionStartEpochMs.takeIf { it > 0L } ?: System.currentTimeMillis())
            .addAction(0, getString(R.string.notif_action_save), saveLoopIntent)
            .addAction(0, getString(R.string.notif_action_save_continue), saveContinueIntent)
            .addAction(0, getString(R.string.notif_action_stop), stopIntent)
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

    private fun completeTasker(requestId: String?, result: TaskerCommandResult) {
        if (requestId.isNullOrBlank()) return
        pendingTaskerRequests.remove(requestId)
        TaskerCommandBus.complete(requestId, result)
    }

    private fun isBackgroundStartRestriction(error: Throwable): Boolean {
        if (error is SecurityException) return true
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            error is ForegroundServiceStartNotAllowedException
    }

    private fun SavedClip.toTaskerClipInfo(): TaskerClipInfo = TaskerClipInfo(
        id = id,
        displayName = displayName,
        filePath = file.absolutePath,
        durationMs = durationMs
    )

    override fun onDestroy() {
        unregisterSystemReceivers()
        if (audioEngine.isRunning()) {
            audioEngine.stop()
        }
        audioEngine.cancelExtendedCapture()
        audioEngine.clearBuffer()
        releaseWakeLockSafely()

        val remaining = synchronized(pendingTaskerRequests) {
            val copy = pendingTaskerRequests.toList()
            pendingTaskerRequests.clear()
            copy
        }
        remaining.forEach { requestId ->
            TaskerCommandBus.complete(
                requestId,
                TaskerCommandResult(
                    success = false,
                    status = "service_destroyed",
                    isRecording = false,
                    isExtendedCapture = false,
                    errorMessage = "LoopRec recording service stopped before completing the action."
                )
            )
        }
        if (activeInstance === this) {
            activeInstance = null
        }

        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.basilyok.looprec.action.START"
        const val ACTION_STOP = "com.basilyok.looprec.action.STOP"
        const val ACTION_SAVE_LOOP = "com.basilyok.looprec.action.SAVE_LOOP"
        const val ACTION_CLEAR_BUFFER = "com.basilyok.looprec.action.CLEAR_BUFFER"
        const val ACTION_SAVE_AND_CONTINUE = "com.basilyok.looprec.action.SAVE_AND_CONTINUE"
        const val ACTION_FINISH_CLIP = "com.basilyok.looprec.action.FINISH_CLIP"
        const val ACTION_DISCARD_CLIP = "com.basilyok.looprec.action.DISCARD_CLIP"

        const val EXTRA_TASKER_REQUEST_ID = "extra_tasker_request_id"
        const val EXTRA_CUSTOM_TITLE = "extra_custom_title"

        @Volatile
        private var activeInstance: LoopRecordingService? = null

        fun isRunningNow(): Boolean = activeInstance?.audioEngine?.isRunning() == true

        /** Safety cap so a forgotten extended clip cannot fill storage indefinitely. */
        private const val EXTENDED_CLIP_MAX_MS = 4L * 60L * 60L * 1_000L

        private const val EXTRA_FROM_NOTIFICATION = "extra_from_notification"

        private const val NOTIFICATION_ID_RECORDING = 1001
        private const val NOTIFICATION_ID_SAVED = 1002

        private const val REQ_OPEN_APP = 10
        private const val REQ_SAVE_LOOP = 11
        private const val REQ_STOP_LOOP = 12
        private const val REQ_OPEN_SAVED = 13
        private const val REQ_SAVE_CONTINUE = 14
        private const val REQ_FINISH_CLIP = 15

        fun startRecording(context: Context) {
            val intent = Intent(context, LoopRecordingService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startRecordingForTasker(context: Context, requestId: String) {
            val intent = Intent(context, LoopRecordingService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TASKER_REQUEST_ID, requestId)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun sendTaskerCommand(
            context: Context,
            actionName: String,
            requestId: String,
            customTitle: String? = null
        ) {
            val intent = Intent(context, LoopRecordingService::class.java).apply {
                action = actionName
                putExtra(EXTRA_TASKER_REQUEST_ID, requestId)
                if (!customTitle.isNullOrBlank()) {
                    putExtra(EXTRA_CUSTOM_TITLE, customTitle.trim())
                }
            }
            context.startService(intent)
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

        fun startExtendedClip(context: Context) = sendAction(context, ACTION_SAVE_AND_CONTINUE)

        fun finishExtendedClip(context: Context) = sendAction(context, ACTION_FINISH_CLIP)

        fun discardExtendedClip(context: Context) = sendAction(context, ACTION_DISCARD_CLIP)

        private fun sendAction(context: Context, actionName: String) {
            val intent = Intent(context, LoopRecordingService::class.java).apply {
                action = actionName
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
