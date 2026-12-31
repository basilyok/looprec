package com.basilyok.looprec.tasker

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.basilyok.looprec.ui.theme.LoopRecTheme

/**
 * Configurable Locale/Tasker plugin action (`LoopRec Control`).
 * Allows picking any LoopRec control action, passing a dynamic Tasker `%variable`,
 * and optionally setting a custom clip title for Save Loop / Finish Extended Clip.
 */
class TaskerControlConfigActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val existingBundle = intent?.getBundleExtra(TaskerProtocol.EXTRA_BUNDLE)
        val existingActionRaw = existingBundle?.getString(TaskerProtocol.KEY_ACTION).orEmpty()
        val existingTitle = existingBundle?.getString(TaskerProtocol.KEY_CUSTOM_TITLE).orEmpty()
        val replaceKeys = existingBundle?.getString(TaskerProtocol.EXTRA_VARIABLE_REPLACE_KEYS).orEmpty()

        val startsInVariableMode = replaceKeys.split(' ').any { it == TaskerProtocol.KEY_ACTION } ||
            existingActionRaw.startsWith("%")
        val initialAction = TaskerControlAction.fromIdOrAlias(existingActionRaw)
            ?: TaskerControlAction.SAVE_LOOP
        val initialVariable = if (startsInVariableMode) existingActionRaw else ""

        setContent {
            LoopRecTheme(oledPureBlack = false) {
                TaskerControlConfigScreen(
                    initialAction = initialAction,
                    initialUseVariable = startsInVariableMode,
                    initialVariableText = initialVariable,
                    initialCustomTitle = existingTitle,
                    onCancel = {
                        setResult(Activity.RESULT_CANCELED)
                        finish()
                    },
                    onSave = { actionValue, blurb, customTitle, replaceActionVar ->
                        val resultIntent = TaskerProtocol.buildConfigResultIntent(
                            actionValue = actionValue,
                            blurb = blurb,
                            customTitle = customTitle,
                            replaceActionVariable = replaceActionVar
                        )
                        setResult(Activity.RESULT_OK, resultIntent)
                        finish()
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TaskerControlConfigScreen(
    initialAction: TaskerControlAction,
    initialUseVariable: Boolean,
    initialVariableText: String,
    initialCustomTitle: String,
    onCancel: () -> Unit,
    onSave: (actionValue: String, blurb: String, customTitle: String, replaceActionVar: Boolean) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var selectedAction by remember { mutableStateOf(initialAction) }
    var useVariable by remember { mutableStateOf(initialUseVariable) }
    var variableText by remember { mutableStateOf(initialVariableText) }
    var customTitle by remember { mutableStateOf(initialCustomTitle) }
    var canDrawOverlays by remember { mutableStateOf(Settings.canDrawOverlays(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canDrawOverlays = Settings.canDrawOverlays(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val showCustomTitle = useVariable || selectedAction.supportsCustomTitle
    val showOverlayTip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
        !canDrawOverlays &&
        (useVariable || selectedAction == TaskerControlAction.START_RECORDING)
    val canSave = !useVariable || variableText.isNotBlank()

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = "LoopRec Control",
                        fontWeight = FontWeight.SemiBold
                    )
                },
                navigationIcon = {
                    TextButton(onClick = onCancel) {
                        Text("Cancel")
                    }
                },
                actions = {
                    TextButton(
                        enabled = canSave,
                        onClick = {
                            val actionValue = if (useVariable) variableText.trim() else selectedAction.id
                            val titleToSave = if (showCustomTitle) customTitle.trim() else ""
                            val blurb = when {
                                useVariable && titleToSave.isNotEmpty() -> "Action: $actionValue (\"$titleToSave\")"
                                useVariable -> "Action: $actionValue"
                                titleToSave.isNotEmpty() -> "${selectedAction.blurb} (\"$titleToSave\")"
                                else -> selectedAction.blurb
                            }
                            onSave(actionValue, blurb, titleToSave, useVariable)
                        }
                    ) {
                        Text("Save", fontWeight = FontWeight.SemiBold)
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                color = MaterialTheme.colorScheme.surface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { useVariable = !useVariable }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Use Tasker Variable",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Pass a dynamic command name (e.g. %looprec_action).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Switch(checked = useVariable, onCheckedChange = { useVariable = it })
                }
            }

            if (useVariable) {
                OutlinedTextField(
                    value = variableText,
                    onValueChange = { variableText = it },
                    singleLine = true,
                    label = { Text("Action Variable or ID") },
                    placeholder = { Text("%looprec_action") },
                    supportingText = {
                        Text("Valid values: start, save, save_continue, finish, discard, reset, stop")
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            } else {
                Text(
                    text = "Select Action",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TaskerControlAction.entries.forEach { action ->
                        val selected = selectedAction == action
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(
                                width = if (selected) 1.5.dp else 1.dp,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                }
                            ),
                            color = if (selected) {
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedAction = action }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(
                                    selected = selected,
                                    onClick = { selectedAction = action }
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = action.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = action.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (showCustomTitle) {
                OutlinedTextField(
                    value = customTitle,
                    onValueChange = { customTitle = it },
                    singleLine = true,
                    label = { Text("Custom Clip Title") },
                    placeholder = { Text("Optional — supports Tasker %variables") },
                    supportingText = {
                        Text("When set, AI summarization will not overwrite this title.")
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (showOverlayTip) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = "Background Microphone Start (Android 14+)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(
                            text = "Android blocks starting the microphone from the background unless LoopRec has \"Display over other apps\" permission.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Allow Display Over Other Apps")
                        }
                    }
                }
            }

            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "Output Variables Returned to Tasker",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "%looprec_status · %looprec_is_recording · %looprec_is_extended\n" +
                            "%looprec_clip_id · %looprec_clip_name · %looprec_clip_path · %looprec_clip_duration_ms",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Button(
                enabled = canSave,
                onClick = {
                    val actionValue = if (useVariable) variableText.trim() else selectedAction.id
                    val titleToSave = if (showCustomTitle) customTitle.trim() else ""
                    val blurb = when {
                        useVariable && titleToSave.isNotEmpty() -> "Action: $actionValue (\"$titleToSave\")"
                        useVariable -> "Action: $actionValue"
                        titleToSave.isNotEmpty() -> "${selectedAction.blurb} (\"$titleToSave\")"
                        else -> selectedAction.blurb
                    }
                    onSave(actionValue, blurb, titleToSave, useVariable)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(25.dp)
            ) {
                Text("Save Action", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/**
 * Base class for zero-input Tasker actions:
 * - When opened via Locale/Tasker `EDIT_SETTING` (`Plugin -> LoopRec`), immediately returns
 *   `RESULT_OK` using current app settings with zero form/UI and zero window transition flash.
 * - When launched directly (e.g. Tasker `App -> Launch App -> long-press LoopRec`), executes
 *   the action immediately using current app settings and closes silently.
 */
abstract class QuickTaskerActionConfigActivity(
    private val action: TaskerControlAction
) : ComponentActivity() {

    private var directDispatched = false

    private val isPluginConfigRequest: Boolean
        get() = intent?.action == TaskerProtocol.ACTION_EDIT_SETTING || callingActivity != null

    override fun onCreate(savedInstanceState: Bundle?) {
        TaskerDirectActionActivity.disableActivityTransitions(this)
        super.onCreate(savedInstanceState)

        if (isPluginConfigRequest) {
            val resultIntent = TaskerProtocol.buildConfigResultIntent(
                actionValue = action.id,
                blurb = action.blurb
            )
            setResult(Activity.RESULT_OK, resultIntent)
            TaskerDirectActionActivity.finishActivitySilently(this)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        }
    }

    override fun onResume() {
        super.onResume()
        if (isPluginConfigRequest || directDispatched) return
        directDispatched = true

        TaskerDirectActionActivity.executeFromForegroundActivity(
            activity = this,
            action = action,
            onFinish = { TaskerDirectActionActivity.finishActivitySilently(this) }
        )
    }
}

class StartRecordingTaskerActivity : QuickTaskerActionConfigActivity(TaskerControlAction.START_RECORDING)
class SaveLoopTaskerActivity : QuickTaskerActionConfigActivity(TaskerControlAction.SAVE_LOOP)
class SaveAndContinueTaskerActivity : QuickTaskerActionConfigActivity(TaskerControlAction.SAVE_AND_CONTINUE)
class FinishClipTaskerActivity : QuickTaskerActionConfigActivity(TaskerControlAction.FINISH_CLIP)
class DiscardClipTaskerActivity : QuickTaskerActionConfigActivity(TaskerControlAction.DISCARD_CLIP)
class ResetLoopTaskerActivity : QuickTaskerActionConfigActivity(TaskerControlAction.RESET_LOOP)
class StopRecordingTaskerActivity : QuickTaskerActionConfigActivity(TaskerControlAction.STOP_RECORDING)
