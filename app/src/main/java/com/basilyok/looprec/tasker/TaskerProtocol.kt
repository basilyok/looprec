package com.basilyok.looprec.tasker

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log

/**
 * Public Locale/Tasker plugin protocol constants and serialization helpers.
 * Uses only standard intent contracts with zero dependency on external plugin SDKs
 * (avoiding taskerpluginlibrary's Android 14+ specialUse foreground service requirements).
 */
object TaskerProtocol {
    private const val TAG = "LoopRecTasker"

    const val ACTION_EDIT_SETTING = "com.twofortyfouram.locale.intent.action.EDIT_SETTING"
    const val ACTION_FIRE_SETTING = "com.twofortyfouram.locale.intent.action.FIRE_SETTING"
    const val EXTRA_BUNDLE = "com.twofortyfouram.locale.intent.extra.BUNDLE"
    const val EXTRA_STRING_BLURB = "com.twofortyfouram.locale.intent.extra.BLURB"
    const val EXTRA_ACTIVITY = "com.twofortyfouram.locale.intent.extra.ACTIVITY"

    // Locale/Tasker State (condition) plugin protocol.
    const val ACTION_EDIT_CONDITION = "com.twofortyfouram.locale.intent.action.EDIT_CONDITION"
    const val ACTION_QUERY_CONDITION = "com.twofortyfouram.locale.intent.action.QUERY_CONDITION"
    const val ACTION_REQUEST_QUERY = "com.twofortyfouram.locale.intent.action.REQUEST_QUERY"
    const val RESULT_CONDITION_SATISFIED = 16
    const val RESULT_CONDITION_UNSATISFIED = 17
    const val RESULT_CONDITION_UNKNOWN = 18
    const val KEY_CONDITION = "com.basilyok.looprec.tasker.CONDITION"
    val TASKER_PACKAGES = listOf("net.dinglisch.android.taskerm", "net.dinglisch.android.tasker")

    const val KEY_PROTOCOL_VERSION = "com.basilyok.looprec.tasker.PROTOCOL_VERSION"
    const val PROTOCOL_VERSION = 1
    const val KEY_ACTION = "com.basilyok.looprec.tasker.ACTION"
    const val KEY_CUSTOM_TITLE = "com.basilyok.looprec.tasker.CUSTOM_TITLE"

    const val SHORTCUT_ACTION_PREFIX = "com.basilyok.looprec.shortcut."

    const val BROADCAST_ACTION_START = "com.basilyok.looprec.action.START"
    const val BROADCAST_ACTION_SAVE_LOOP = "com.basilyok.looprec.action.SAVE_LOOP"
    const val BROADCAST_ACTION_SAVE_AND_CONTINUE = "com.basilyok.looprec.action.SAVE_AND_CONTINUE"
    const val BROADCAST_ACTION_FINISH_CLIP = "com.basilyok.looprec.action.FINISH_CLIP"
    const val BROADCAST_ACTION_DISCARD_CLIP = "com.basilyok.looprec.action.DISCARD_CLIP"
    const val BROADCAST_ACTION_CLEAR_BUFFER = "com.basilyok.looprec.action.CLEAR_BUFFER"
    const val BROADCAST_ACTION_RESET_LOOP = "com.basilyok.looprec.action.RESET_LOOP"
    const val BROADCAST_ACTION_STOP = "com.basilyok.looprec.action.STOP"

    const val EXTRA_VARIABLES_BUNDLE = "net.dinglisch.android.tasker.extras.VARIABLES"
    const val EXTRA_RELEVANT_VARIABLES = "net.dinglisch.android.tasker.RELEVANT_VARIABLES"
    const val EXTRA_VARIABLE_REPLACE_KEYS = "net.dinglisch.android.tasker.extras.VARIABLE_REPLACE_KEYS"
    const val EXTRA_REQUESTED_TIMEOUT = "net.dinglisch.android.tasker.extras.REQUESTED_TIMEOUT"
    const val EXTRA_PLUGIN_COMPLETION_INTENT = "net.dinglisch.android.tasker.extras.COMPLETION_INTENT"
    const val EXTRA_RESULT_CODE = "net.dinglisch.android.tasker.extras.RESULT_CODE"
    const val EXTRA_CALL_SERVICE_PACKAGE = "net.dinglisch.android.tasker.EXTRA_CALL_SERVICE_PACKAGE"
    const val EXTRA_CALL_SERVICE = "net.dinglisch.android.tasker.EXTRA_CALL_SERVICE"
    const val EXTRA_CALL_SERVICE_FOREGROUND = "net.dinglisch.android.tasker.EXTRA_CALL_SERVICE_FOREGROUND"

    const val RESULT_CODE_OK = Activity.RESULT_OK
    const val RESULT_CODE_FAILED = Activity.RESULT_FIRST_USER + 1
    const val RESULT_CODE_PENDING = Activity.RESULT_FIRST_USER + 2

    const val DEFAULT_TIMEOUT_MS = 15_000

    const val VAR_STATUS = "%looprec_status"
    const val VAR_IS_RECORDING = "%looprec_is_recording"
    const val VAR_IS_EXTENDED = "%looprec_is_extended"
    const val VAR_BUFFERED_MS = "%looprec_buffered_ms"
    const val VAR_CLIP_ID = "%looprec_clip_id"
    const val VAR_CLIP_NAME = "%looprec_clip_name"
    const val VAR_CLIP_PATH = "%looprec_clip_path"
    const val VAR_CLIP_DURATION_MS = "%looprec_clip_duration_ms"
    const val VAR_ERR_MSG = "%errmsg"

    fun shortcutIntentAction(action: TaskerControlAction): String =
        "$SHORTCUT_ACTION_PREFIX${action.id}"

    fun actionIdFromIntentAction(intentAction: String?): String? {
        val raw = intentAction?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (raw.startsWith(SHORTCUT_ACTION_PREFIX)) {
            val suffix = raw.removePrefix(SHORTCUT_ACTION_PREFIX)
            return TaskerControlAction.fromIdOrAlias(suffix)?.id
        }
        return when (raw) {
            BROADCAST_ACTION_START -> TaskerControlAction.START_RECORDING.id
            BROADCAST_ACTION_SAVE_LOOP -> TaskerControlAction.SAVE_LOOP.id
            BROADCAST_ACTION_SAVE_AND_CONTINUE -> TaskerControlAction.SAVE_AND_CONTINUE.id
            BROADCAST_ACTION_FINISH_CLIP -> TaskerControlAction.FINISH_CLIP.id
            BROADCAST_ACTION_DISCARD_CLIP -> TaskerControlAction.DISCARD_CLIP.id
            BROADCAST_ACTION_CLEAR_BUFFER,
            BROADCAST_ACTION_RESET_LOOP -> TaskerControlAction.RESET_LOOP.id
            BROADCAST_ACTION_STOP -> TaskerControlAction.STOP_RECORDING.id
            else -> null
        }
    }

    fun actionIdFromEditActivityClassName(activityClassName: String?): String? {
        val simpleName = activityClassName?.trim()?.substringAfterLast('.')?.takeIf { it.isNotEmpty() }
            ?: return null
        return when (simpleName) {
            "StartRecordingTaskerActivity" -> TaskerControlAction.START_RECORDING.id
            "SaveLoopTaskerActivity" -> TaskerControlAction.SAVE_LOOP.id
            "SaveAndContinueTaskerActivity" -> TaskerControlAction.SAVE_AND_CONTINUE.id
            "FinishClipTaskerActivity" -> TaskerControlAction.FINISH_CLIP.id
            "DiscardClipTaskerActivity" -> TaskerControlAction.DISCARD_CLIP.id
            "ResetLoopTaskerActivity" -> TaskerControlAction.RESET_LOOP.id
            "StopRecordingTaskerActivity" -> TaskerControlAction.STOP_RECORDING.id
            "GetStatusTaskerActivity" -> TaskerControlAction.GET_STATUS.id
            else -> null
        }
    }

    fun isSupportedReceiverIntentAction(intentAction: String?): Boolean =
        intentAction == ACTION_FIRE_SETTING || actionIdFromIntentAction(intentAction) != null

    fun relevantVariablesFor(action: TaskerControlAction?): Array<String> {
        val vars = mutableListOf(
            "$VAR_STATUS\nStatus\nOutcome code such as recording_started, loop_saved, buffer_reset, or stopped.",
            "$VAR_IS_RECORDING\nIs Recording\ntrue if LoopRec is actively recording after this action, false otherwise.",
            "$VAR_IS_EXTENDED\nIs Extended Capture\ntrue if a Save & Continue extended clip is active."
        )
        if (action == null || action == TaskerControlAction.GET_STATUS) {
            vars += "$VAR_BUFFERED_MS\nBuffered (ms)\nMilliseconds of audio currently in the loop buffer (0 when idle)."
        }
        if (action == TaskerControlAction.GET_STATUS) {
            return vars.toTypedArray()
        }
        val includeClipVars = action == null ||
            action == TaskerControlAction.SAVE_LOOP ||
            action == TaskerControlAction.FINISH_CLIP ||
            action == TaskerControlAction.STOP_RECORDING
        if (includeClipVars) {
            vars += "$VAR_CLIP_ID\nClip ID\nUnique ID of the saved clip when this action saves audio."
            vars += "$VAR_CLIP_NAME\nClip Name\nDisplay title of the saved clip."
            vars += "$VAR_CLIP_PATH\nClip Path\nAbsolute file path to the saved .m4a file."
            vars += "$VAR_CLIP_DURATION_MS\nClip Duration (ms)\nDuration of the saved clip in milliseconds."
        }
        return vars.toTypedArray()
    }

    fun buildConfigResultIntent(
        actionValue: String,
        blurb: String,
        customTitle: String = "",
        replaceActionVariable: Boolean = false
    ): Intent {
        val trimmedTitle = customTitle.trim()
        val replaceKeys = mutableListOf<String>()
        if (replaceActionVariable) replaceKeys += KEY_ACTION
        if (trimmedTitle.isNotEmpty()) replaceKeys += KEY_CUSTOM_TITLE

        val pluginBundle = Bundle().apply {
            putInt(KEY_PROTOCOL_VERSION, PROTOCOL_VERSION)
            putString(KEY_ACTION, actionValue.trim())
            if (trimmedTitle.isNotEmpty()) {
                putString(KEY_CUSTOM_TITLE, trimmedTitle)
            }
            if (replaceKeys.isNotEmpty()) {
                putString(EXTRA_VARIABLE_REPLACE_KEYS, replaceKeys.joinToString(" "))
            }
        }

        val parsedAction = if (replaceActionVariable) null else TaskerControlAction.fromIdOrAlias(actionValue)
        return Intent().apply {
            putExtra(EXTRA_BUNDLE, pluginBundle)
            putExtra(EXTRA_STRING_BLURB, blurb)
            putExtra(EXTRA_REQUESTED_TIMEOUT, DEFAULT_TIMEOUT_MS)
            putExtra(EXTRA_RELEVANT_VARIABLES, relevantVariablesFor(parsedAction))
        }
    }

    internal fun resolveActionConfig(
        bundleAction: String?,
        extraKeyAction: String?,
        extraShortAction: String?,
        intentAction: String?,
        editActivityClassName: String? = null,
        bundleTitle: String? = null,
        extraKeyTitle: String? = null,
        extraShortTitle: String? = null
    ): Pair<String?, String?> {
        val rawAction = bundleAction?.takeIf { it.isNotBlank() }
            ?: extraKeyAction?.takeIf { it.isNotBlank() }
            ?: extraShortAction?.takeIf { it.isNotBlank() }
            ?: actionIdFromIntentAction(intentAction)
            ?: actionIdFromEditActivityClassName(editActivityClassName)
        val customTitle = bundleTitle?.takeIf { it.isNotBlank() }
            ?: extraKeyTitle?.takeIf { it.isNotBlank() }
            ?: extraShortTitle?.takeIf { it.isNotBlank() }
        return rawAction to customTitle
    }

    /**
     * Reads action and optional custom title from Tasker's nested [EXTRA_BUNDLE],
     * falling back to flat intent extras, direct zero-extra action names
     * (`com.basilyok.looprec.action.*` / `com.basilyok.looprec.shortcut.*`), or [EXTRA_ACTIVITY].
     */
    fun extractActionConfig(intent: Intent?): Pair<String?, String?> {
        if (intent == null) return null to null
        val nested = intent.getBundleExtra(EXTRA_BUNDLE)
        return resolveActionConfig(
            bundleAction = nested?.getString(KEY_ACTION),
            extraKeyAction = intent.getStringExtra(KEY_ACTION),
            extraShortAction = intent.getStringExtra("action"),
            intentAction = intent.action,
            editActivityClassName = intent.getStringExtra(EXTRA_ACTIVITY),
            bundleTitle = nested?.getString(KEY_CUSTOM_TITLE),
            extraKeyTitle = intent.getStringExtra(KEY_CUSTOM_TITLE),
            extraShortTitle = intent.getStringExtra("title")
        )
    }

    fun buildResultMap(result: TaskerCommandResult): Map<String, String> {
        val map = linkedMapOf(
            VAR_STATUS to result.status,
            VAR_IS_RECORDING to result.isRecording.toString(),
            VAR_IS_EXTENDED to result.isExtendedCapture.toString()
        )
        result.bufferedDurationMs?.let { map[VAR_BUFFERED_MS] = it.toString() }
        result.clip?.let { clip ->
            map[VAR_CLIP_ID] = clip.id
            map[VAR_CLIP_NAME] = clip.displayName
            map[VAR_CLIP_PATH] = clip.filePath
            map[VAR_CLIP_DURATION_MS] = clip.durationMs.toString()
        }
        if (!result.success) {
            map[VAR_ERR_MSG] = result.errorMessage ?: "LoopRec action failed (${result.status})."
        }
        return map
    }

    fun buildVariablesBundle(result: TaskerCommandResult): Bundle {
        return Bundle().apply {
            buildResultMap(result).forEach { (key, value) ->
                putString(key, value)
            }
        }
    }

    fun hasCompletionIntent(intent: Intent?): Boolean =
        !intent?.getStringExtra(EXTRA_PLUGIN_COMPLETION_INTENT).isNullOrBlank()

    fun signalFinish(
        context: Context,
        originalFireIntent: Intent,
        resultCode: Int,
        vars: Bundle
    ): Boolean {
        val completionIntentUri = originalFireIntent.getStringExtra(EXTRA_PLUGIN_COMPLETION_INTENT)
            ?.takeIf { it.isNotBlank() } ?: return false

        return runCatching {
            val completionIntent = Intent.parseUri(completionIntentUri, Intent.URI_INTENT_SCHEME)
            completionIntent.putExtra(EXTRA_RESULT_CODE, resultCode)
            completionIntent.putExtra(EXTRA_VARIABLES_BUNDLE, vars)

            val callServicePkg = completionIntent.getStringExtra(EXTRA_CALL_SERVICE_PACKAGE)
            val callServiceClass = completionIntent.getStringExtra(EXTRA_CALL_SERVICE)
            val foreground = if (completionIntent.hasExtra(EXTRA_CALL_SERVICE_FOREGROUND)) {
                completionIntent.getBooleanExtra(EXTRA_CALL_SERVICE_FOREGROUND, false)
            } else {
                null
            }

            if (!callServicePkg.isNullOrBlank() && !callServiceClass.isNullOrBlank() && foreground != null) {
                completionIntent.component = ComponentName(callServicePkg, callServiceClass)
                if (foreground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(completionIntent)
                } else {
                    context.startService(completionIntent)
                }
            } else {
                context.sendBroadcast(completionIntent)
            }
            true
        }.getOrElse { err ->
            Log.w(TAG, "Failed to send Tasker completion signal", err)
            false
        }
    }
}
