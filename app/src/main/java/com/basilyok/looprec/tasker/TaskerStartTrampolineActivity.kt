package com.basilyok.looprec.tasker

import android.app.Activity
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.basilyok.looprec.service.LoopRecordingService
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Transparent, zero-animation trampoline activity used on Android 14+ when Tasker starts
 * recording from the background (requires "Display over other apps" permission).
 * Stays visibly active until [LoopRecordingService] finishes promoting itself to a
 * microphone foreground service so while-in-use mic access is granted cleanly.
 */
class TaskerStartTrampolineActivity : ComponentActivity() {

    private var launched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        disableTransitions()
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        }
    }

    override fun onResume() {
        super.onResume()
        if (launched) return
        launched = true

        val requestId = intent?.getStringExtra(EXTRA_REQUEST_ID)?.takeIf { it.isNotBlank() }
        if (requestId == null) {
            finishWithoutAnimation()
            return
        }

        val startErr = runCatching {
            LoopRecordingService.startRecordingForTasker(this, requestId)
        }.exceptionOrNull()

        if (startErr != null) {
            TaskerCommandBus.complete(
                requestId,
                TaskerCommandResult(
                    success = false,
                    status = "start_failed",
                    isRecording = false,
                    errorMessage = startErr.message ?: "Unable to start LoopRec recording service."
                )
            )
            finishWithoutAnimation()
            return
        }

        lifecycleScope.launch {
            withTimeoutOrNull(4_000L) {
                TaskerCommandBus.awaitIfPending(requestId)
            }
            finishWithoutAnimation()
        }
    }

    private fun disableTransitions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun finishWithoutAnimation() {
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        const val EXTRA_REQUEST_ID = "com.basilyok.looprec.tasker.EXTRA_REQUEST_ID"
    }
}
