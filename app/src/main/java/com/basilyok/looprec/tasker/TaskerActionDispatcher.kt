package com.basilyok.looprec.tasker

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.basilyok.looprec.service.LoopRecordingService
import com.basilyok.looprec.service.RecorderRuntimeState
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Coordinates Tasker/Locale plugin actions against [LoopRecordingService],
 * handling Android 14+ background microphone foreground-service start restrictions cleanly.
 */
object TaskerActionDispatcher {

    const val BACKGROUND_START_ERROR_MSG =
        "Android blocked starting the microphone from the background. " +
            "Open LoopRec → Settings → Tasker & Automation and grant 'Display over other apps' " +
            "(and 'Unrestricted' battery)."

    private const val START_TIMEOUT_MS = 6_000L
    private const val COMMAND_TIMEOUT_MS = 15_000L

    suspend fun execute(
        context: Context,
        rawAction: String?,
        customTitle: String? = null
    ): TaskerCommandResult {
        val action = TaskerControlAction.fromIdOrAlias(rawAction)
            ?: return TaskerCommandResult(
                success = false,
                status = "unknown_action",
                isRecording = LoopRecordingService.isRunningNow(),
                isExtendedCapture = RecorderRuntimeState.snapshot.value.isExtendedCapture,
                errorMessage = "Unknown LoopRec action: '${rawAction.orEmpty()}'."
            )

        return when (action) {
            TaskerControlAction.GET_STATUS -> currentStatus()
            TaskerControlAction.START_RECORDING -> executeStart(context)
            TaskerControlAction.STOP_RECORDING -> {
                if (!LoopRecordingService.isRunningNow()) {
                    TaskerCommandResult(
                        success = true,
                        status = "already_stopped",
                        isRecording = false,
                        isExtendedCapture = false
                    )
                } else {
                    dispatchToRunningService(
                        context = context,
                        serviceAction = LoopRecordingService.ACTION_STOP,
                        customTitle = null,
                        timeoutMs = COMMAND_TIMEOUT_MS
                    )
                }
            }
            TaskerControlAction.SAVE_LOOP -> {
                if (!LoopRecordingService.isRunningNow()) {
                    notRecordingError()
                } else {
                    dispatchToRunningService(
                        context = context,
                        serviceAction = LoopRecordingService.ACTION_SAVE_LOOP,
                        customTitle = customTitle,
                        timeoutMs = COMMAND_TIMEOUT_MS
                    )
                }
            }
            TaskerControlAction.SAVE_AND_CONTINUE -> {
                if (!LoopRecordingService.isRunningNow()) {
                    notRecordingError()
                } else {
                    dispatchToRunningService(
                        context = context,
                        serviceAction = LoopRecordingService.ACTION_SAVE_AND_CONTINUE,
                        customTitle = null,
                        timeoutMs = COMMAND_TIMEOUT_MS
                    )
                }
            }
            TaskerControlAction.FINISH_CLIP -> {
                if (!LoopRecordingService.isRunningNow()) {
                    notRecordingError()
                } else {
                    dispatchToRunningService(
                        context = context,
                        serviceAction = LoopRecordingService.ACTION_FINISH_CLIP,
                        customTitle = customTitle,
                        timeoutMs = COMMAND_TIMEOUT_MS
                    )
                }
            }
            TaskerControlAction.DISCARD_CLIP -> {
                if (!LoopRecordingService.isRunningNow()) {
                    notRecordingError()
                } else {
                    dispatchToRunningService(
                        context = context,
                        serviceAction = LoopRecordingService.ACTION_DISCARD_CLIP,
                        customTitle = null,
                        timeoutMs = COMMAND_TIMEOUT_MS
                    )
                }
            }
            TaskerControlAction.RESET_LOOP -> {
                if (!LoopRecordingService.isRunningNow()) {
                    notRecordingError()
                } else {
                    dispatchToRunningService(
                        context = context,
                        serviceAction = LoopRecordingService.ACTION_CLEAR_BUFFER,
                        customTitle = null,
                        timeoutMs = COMMAND_TIMEOUT_MS
                    )
                }
            }
        }
    }

    private suspend fun executeStart(context: Context): TaskerCommandResult {
        if (LoopRecordingService.isRunningNow()) {
            return TaskerCommandResult(
                success = true,
                status = "already_recording",
                isRecording = true,
                isExtendedCapture = RecorderRuntimeState.snapshot.value.isExtendedCapture
            )
        }

        val hasMicPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMicPermission) {
            return TaskerCommandResult(
                success = false,
                status = "permission_denied",
                isRecording = false,
                errorMessage = "Microphone permission is required. Open LoopRec once to grant microphone access."
            )
        }

        val canOverlay = Settings.canDrawOverlays(context)
        // On Android 14+, starting a microphone FGS from the background fails with SecurityException
        // unless an activity of ours is foregrounded (allowed via SYSTEM_ALERT_WINDOW).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            !RecorderRuntimeState.uiVisible.value &&
            canOverlay
        ) {
            return launchStartViaTrampoline(context)
        }

        val (requestId, deferred) = TaskerCommandBus.register()
        try {
            val startErr = runCatching {
                LoopRecordingService.startRecordingForTasker(context, requestId)
            }.exceptionOrNull()

            if (startErr != null) {
                val blocked = startErr is SecurityException || startErr is IllegalStateException
                if (blocked && canOverlay) {
                    return launchStartViaTrampoline(context)
                }
                return TaskerCommandResult(
                    success = false,
                    status = if (blocked) "background_start_blocked" else "start_failed",
                    isRecording = false,
                    errorMessage = if (blocked) BACKGROUND_START_ERROR_MSG else (startErr.message ?: "Unable to start recording."),
                    backgroundStartBlocked = blocked
                )
            }

            val result = withTimeoutOrNull(START_TIMEOUT_MS) { deferred.await() }
                ?: return TaskerCommandResult(
                    success = false,
                    status = "timeout",
                    isRecording = LoopRecordingService.isRunningNow(),
                    errorMessage = "Timed out waiting for LoopRec to start recording."
                )

            if (result.backgroundStartBlocked) {
                return if (canOverlay) {
                    launchStartViaTrampoline(context)
                } else {
                    result.copy(errorMessage = BACKGROUND_START_ERROR_MSG)
                }
            }
            return result
        } finally {
            TaskerCommandBus.remove(requestId)
        }
    }

    private suspend fun launchStartViaTrampoline(context: Context): TaskerCommandResult {
        val (requestId, deferred) = TaskerCommandBus.register()
        try {
            val trampolineIntent = Intent(context, TaskerStartTrampolineActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION or
                        Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                )
                putExtra(TaskerStartTrampolineActivity.EXTRA_REQUEST_ID, requestId)
            }
            val launchErr = runCatching {
                context.startActivity(trampolineIntent)
            }.exceptionOrNull()

            if (launchErr != null) {
                return TaskerCommandResult(
                    success = false,
                    status = "background_start_blocked",
                    isRecording = false,
                    errorMessage = BACKGROUND_START_ERROR_MSG,
                    backgroundStartBlocked = true
                )
            }

            return withTimeoutOrNull(START_TIMEOUT_MS) { deferred.await() }
                ?: TaskerCommandResult(
                    success = false,
                    status = "timeout",
                    isRecording = LoopRecordingService.isRunningNow(),
                    errorMessage = "Timed out waiting for LoopRec to start recording."
                )
        } finally {
            TaskerCommandBus.remove(requestId)
        }
    }

    private suspend fun dispatchToRunningService(
        context: Context,
        serviceAction: String,
        customTitle: String?,
        timeoutMs: Long
    ): TaskerCommandResult {
        val (requestId, deferred) = TaskerCommandBus.register()
        try {
            val sendErr = runCatching {
                LoopRecordingService.sendTaskerCommand(
                    context = context,
                    actionName = serviceAction,
                    requestId = requestId,
                    customTitle = customTitle
                )
            }.exceptionOrNull()

            if (sendErr != null) {
                return TaskerCommandResult(
                    success = false,
                    status = "service_unavailable",
                    isRecording = LoopRecordingService.isRunningNow(),
                    isExtendedCapture = RecorderRuntimeState.snapshot.value.isExtendedCapture,
                    errorMessage = sendErr.message ?: "LoopRec recording service is unavailable."
                )
            }

            return withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: TaskerCommandResult(
                    success = false,
                    status = "timeout",
                    isRecording = LoopRecordingService.isRunningNow(),
                    isExtendedCapture = RecorderRuntimeState.snapshot.value.isExtendedCapture,
                    errorMessage = "Timed out waiting for LoopRec to finish the command."
                )
        } finally {
            TaskerCommandBus.remove(requestId)
        }
    }

    /** Read-only snapshot of recorder state; never starts or touches the recording service. */
    fun currentStatus(): TaskerCommandResult {
        val recording = LoopRecordingService.isRunningNow()
        val snapshot = RecorderRuntimeState.snapshot.value
        val extended = recording && snapshot.isExtendedCapture
        return TaskerCommandResult(
            success = true,
            status = when {
                extended -> "extended_capture"
                recording -> "recording"
                else -> "idle"
            },
            isRecording = recording,
            isExtendedCapture = extended,
            bufferedDurationMs = if (recording) snapshot.bufferedDurationMs else 0L
        )
    }

    private fun notRecordingError(): TaskerCommandResult = TaskerCommandResult(
        success = false,
        status = "not_recording",
        isRecording = false,
        isExtendedCapture = false,
        errorMessage = "LoopRec is not currently recording."
    )
}
