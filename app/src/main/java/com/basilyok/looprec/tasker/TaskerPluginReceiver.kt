package com.basilyok.looprec.tasker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Single Locale/Tasker `FIRE_SETTING` BroadcastReceiver handling all LoopRec plugin actions.
 * Uses `goAsync()` and supports Tasker's `RESULT_CODE_PENDING` + completion intent protocol
 * if a long extended-clip export takes longer than 7 seconds.
 */
class TaskerPluginReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null || intent == null) return
        if (!TaskerProtocol.isSupportedReceiverIntentAction(intent.action)) return

        val appContext = context.applicationContext
        val (rawAction, customTitle) = TaskerProtocol.extractActionConfig(intent)
        val ordered = isOrderedBroadcast
        val supportsAsyncCompletion = ordered && TaskerProtocol.hasCompletionIntent(intent)
        val pendingResult = goAsync()

        receiverScope.launch {
            val executionDeferred = async {
                TaskerActionDispatcher.execute(
                    context = appContext,
                    rawAction = rawAction,
                    customTitle = customTitle
                )
            }

            val fastResult = withTimeoutOrNull(FAST_RESULT_TIMEOUT_MS) {
                executionDeferred.await()
            }

            if (fastResult != null) {
                finishWithResult(pendingResult, ordered, fastResult)
                return@launch
            }

            if (!supportsAsyncCompletion) {
                if (ordered) {
                    pendingResult.resultCode = TaskerProtocol.RESULT_CODE_OK
                }
                pendingResult.finish()
                return@launch
            }

            // Signal pending to Tasker immediately to avoid BroadcastReceiver ANR,
            // then deliver the final result once the long export completes.
            pendingResult.resultCode = TaskerProtocol.RESULT_CODE_PENDING
            pendingResult.finish()

            val finalResult = withTimeoutOrNull(EXTENDED_COMPLETION_TIMEOUT_MS) {
                executionDeferred.await()
            } ?: TaskerCommandResult(
                success = false,
                status = "timeout",
                isRecording = false,
                errorMessage = "Timed out waiting for LoopRec action to finish."
            )

            TaskerProtocol.signalFinish(
                context = appContext,
                originalFireIntent = intent,
                resultCode = if (finalResult.success) {
                    TaskerProtocol.RESULT_CODE_OK
                } else {
                    TaskerProtocol.RESULT_CODE_FAILED
                },
                vars = TaskerProtocol.buildVariablesBundle(finalResult)
            )
        }
    }

    private fun finishWithResult(
        pendingResult: PendingResult,
        ordered: Boolean,
        result: TaskerCommandResult
    ) {
        if (ordered) {
            pendingResult.resultCode = if (result.success) {
                TaskerProtocol.RESULT_CODE_OK
            } else {
                TaskerProtocol.RESULT_CODE_FAILED
            }
            val extras = Bundle().apply {
                putBundle(TaskerProtocol.EXTRA_VARIABLES_BUNDLE, TaskerProtocol.buildVariablesBundle(result))
            }
            pendingResult.setResultExtras(extras)
        }
        pendingResult.finish()
    }

    companion object {
        private const val FAST_RESULT_TIMEOUT_MS = 7_000L
        private const val EXTENDED_COMPLETION_TIMEOUT_MS = 50_000L
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
