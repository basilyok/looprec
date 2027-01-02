package com.basilyok.looprec.tasker

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import com.basilyok.looprec.service.RecorderRuntimeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Tasker `State → Plugin → LoopRec → Is Recording` condition.
 *
 * Lets a Tasker profile stay active exactly while LoopRec records, so its Enter/Exit tasks can
 * set a *global* variable (e.g. `%LoopRecRecording`) or an `If` can use `%PACTIVE`.
 * Tasker's "Invert" checkbox gives "Not Recording".
 *
 * Must remain a plain `Activity` without `noHistory`/`taskAffinity` so the result reaches Tasker.
 */
class IsRecordingConditionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_OK, TaskerConditionProtocol.buildConditionResultIntent())
        finish()
    }
}

/** Answers Tasker's `QUERY_CONDITION` with satisfied (16) / unsatisfied (17). */
class TaskerConditionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (intent?.action != TaskerProtocol.ACTION_QUERY_CONDITION) return
        val status = TaskerActionDispatcher.currentStatus()
        if (isOrderedBroadcast) {
            resultCode = TaskerConditionProtocol.resultCodeFor(status.isRecording)
            setResultExtras(
                Bundle().apply {
                    putBundle(
                        TaskerProtocol.EXTRA_VARIABLES_BUNDLE,
                        TaskerProtocol.buildVariablesBundle(status)
                    )
                }
            )
        }
    }
}

object TaskerConditionProtocol {
    private const val TAG = "LoopRecTaskerCond"
    const val CONDITION_IS_RECORDING = "is_recording"
    const val CONDITION_BLURB = "LoopRec is recording"

    fun resultCodeFor(isRecording: Boolean): Int =
        if (isRecording) TaskerProtocol.RESULT_CONDITION_SATISFIED
        else TaskerProtocol.RESULT_CONDITION_UNSATISFIED

    fun buildConditionResultIntent(): Intent {
        val bundle = Bundle().apply {
            putInt(TaskerProtocol.KEY_PROTOCOL_VERSION, TaskerProtocol.PROTOCOL_VERSION)
            putString(TaskerProtocol.KEY_CONDITION, CONDITION_IS_RECORDING)
        }
        return Intent().apply {
            putExtra(TaskerProtocol.EXTRA_BUNDLE, bundle)
            putExtra(TaskerProtocol.EXTRA_STRING_BLURB, CONDITION_BLURB)
            putExtra(
                TaskerProtocol.EXTRA_RELEVANT_VARIABLES,
                TaskerProtocol.relevantVariablesFor(TaskerControlAction.GET_STATUS)
            )
        }
    }

    /** Tells Tasker to re-query our condition immediately (instead of waiting for its poll). */
    fun requestRequery(context: Context) {
        val base = Intent(TaskerProtocol.ACTION_REQUEST_QUERY).apply {
            putExtra(TaskerProtocol.EXTRA_ACTIVITY, IsRecordingConditionActivity::class.java.name)
        }
        runCatching { context.sendBroadcast(Intent(base)) }
            .onFailure { Log.w(TAG, "REQUEST_QUERY broadcast failed", it) }
        TaskerProtocol.TASKER_PACKAGES.forEach { pkg ->
            runCatching { context.sendBroadcast(Intent(base).setPackage(pkg)) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var started = false

    /** Watches recorder state for the app process lifetime and re-queries Tasker on every change. */
    fun startStateWatcher(context: Context) {
        if (started) return
        started = true
        val appContext = context.applicationContext
        scope.launch {
            RecorderRuntimeState.snapshot
                .map { it.isRecording to it.isExtendedCapture }
                .distinctUntilChanged()
                .drop(1)
                .collect { requestRequery(appContext) }
        }
    }
}
