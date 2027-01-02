package com.basilyok.looprec.tasker

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.basilyok.looprec.LoopRecApplication
import com.basilyok.looprec.MainActivity
import com.basilyok.looprec.R
import com.basilyok.looprec.model.LoopSettings
import com.basilyok.looprec.service.LoopRecordingService
import com.basilyok.looprec.ui.theme.LoopRecTheme
import com.basilyok.looprec.util.FormattingUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Headless, zero-animation activity invoked by Tasker `App -> Shortcut`, home-screen shortcuts,
 * or direct intents to trigger any LoopRec control action immediately using current app settings
 * with zero plugin configuration data required.
 */
class TaskerDirectActionActivity : ComponentActivity() {

    private var dispatched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        disableActivityTransitions(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        }
    }

    override fun onResume() {
        super.onResume()
        if (dispatched) return
        dispatched = true

        val (rawAction, customTitle) = TaskerProtocol.extractActionConfig(intent)
        val action = TaskerControlAction.fromIdOrAlias(rawAction)
        if (action == null) {
            finishActivitySilently(this)
            return
        }

        executeFromForegroundActivity(
            activity = this,
            action = action,
            customTitle = customTitle,
            onFinish = { finishActivitySilently(this) }
        )
    }

    companion object {
        private val directActionScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        fun disableActivityTransitions(activity: Activity) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
                activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
            } else {
                @Suppress("DEPRECATION")
                activity.overridePendingTransition(0, 0)
            }
        }

        fun finishActivitySilently(activity: Activity) {
            activity.finish()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                activity.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
            } else {
                @Suppress("DEPRECATION")
                activity.overridePendingTransition(0, 0)
            }
        }

        fun executeFromForegroundActivity(
            activity: ComponentActivity,
            action: TaskerControlAction,
            customTitle: String? = null,
            onFinish: () -> Unit
        ) {
            val appContext = activity.applicationContext

            if (action == TaskerControlAction.START_RECORDING) {
                if (LoopRecordingService.isRunningNow()) {
                    onFinish()
                    return
                }

                val hasMicPermission = ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED

                if (!hasMicPermission) {
                    Toast.makeText(
                        appContext,
                        "Open LoopRec once to grant microphone access.",
                        Toast.LENGTH_SHORT
                    ).show()
                    runCatching {
                        appContext.startActivity(
                            Intent(appContext, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                        )
                    }
                    onFinish()
                    return
                }

                val (requestId, _) = TaskerCommandBus.register()
                val startErr = runCatching {
                    LoopRecordingService.startRecordingForTasker(activity, requestId)
                }.exceptionOrNull()

                if (startErr != null) {
                    TaskerCommandBus.remove(requestId)
                    Toast.makeText(
                        appContext,
                        startErr.message ?: "Unable to start LoopRec recording.",
                        Toast.LENGTH_SHORT
                    ).show()
                    onFinish()
                    return
                }

                activity.lifecycleScope.launch {
                    try {
                        val result = withTimeoutOrNull(4_000L) {
                            TaskerCommandBus.awaitIfPending(requestId)
                        }
                        if (result != null && !result.success && !result.errorMessage.isNullOrBlank()) {
                            Toast.makeText(appContext, result.errorMessage, Toast.LENGTH_SHORT).show()
                        }
                    } finally {
                        TaskerCommandBus.remove(requestId)
                        onFinish()
                    }
                }
                return
            }

            // Non-start actions execute asynchronously on an app-level coroutine scope
            // so the transparent activity closes immediately with zero UI interruption.
            directActionScope.launch {
                val result = TaskerActionDispatcher.execute(
                    context = appContext,
                    rawAction = action.id,
                    customTitle = customTitle
                )
                if (!result.success && !result.errorMessage.isNullOrBlank()) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(appContext, result.errorMessage, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            onFinish()
        }

        @Suppress("DEPRECATION")
        fun buildShortcutResultIntent(context: Context, action: TaskerControlAction): Intent {
            val launchIntent = Intent(context, TaskerDirectActionActivity::class.java).apply {
                this.action = TaskerProtocol.shortcutIntentAction(action)
                putExtra(TaskerProtocol.KEY_ACTION, action.id)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            return Intent().apply {
                putExtra(Intent.EXTRA_SHORTCUT_INTENT, launchIntent)
                putExtra(Intent.EXTRA_SHORTCUT_NAME, action.title)
                putExtra(
                    Intent.EXTRA_SHORTCUT_ICON_RESOURCE,
                    Intent.ShortcutIconResource.fromContext(context, R.mipmap.ic_launcher)
                )
            }
        }
    }
}

/**
 * Zero-UI 1-tap `CREATE_SHORTCUT` activities so tapping the magnifying glass (`🔍`) in Tasker's
 * `App -> Shortcut` lists each LoopRec action directly (`LoopRec: Start Loop Recording`, etc.)
 * and populates the Shortcut field immediately in a single tap.
 * Must remain a plain `Activity` without `noHistory` or `taskAffinity` in the manifest so
 * `startActivityForResult` delivers `RESULT_OK`.
 */
abstract class QuickLoopRecShortcutActivity(
    private val action: TaskerControlAction
) : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_OK, TaskerDirectActionActivity.buildShortcutResultIntent(this, action))
        finish()
    }
}

class StartRecordingShortcutActivity : QuickLoopRecShortcutActivity(TaskerControlAction.START_RECORDING)
class SaveLoopShortcutActivity : QuickLoopRecShortcutActivity(TaskerControlAction.SAVE_LOOP)
class SaveAndContinueShortcutActivity : QuickLoopRecShortcutActivity(TaskerControlAction.SAVE_AND_CONTINUE)
class FinishClipShortcutActivity : QuickLoopRecShortcutActivity(TaskerControlAction.FINISH_CLIP)
class DiscardClipShortcutActivity : QuickLoopRecShortcutActivity(TaskerControlAction.DISCARD_CLIP)
class ResetLoopShortcutActivity : QuickLoopRecShortcutActivity(TaskerControlAction.RESET_LOOP)
class StopRecordingShortcutActivity : QuickLoopRecShortcutActivity(TaskerControlAction.STOP_RECORDING)

/**
 * Interactive `CREATE_SHORTCUT` action menu (`LoopRec: Choose Action…`) for home-screen widget
 * pickers, MacroDroid (`Launch Shortcut`), Automate, and Tasker (`App -> Shortcut -> 🔍`).
 * Requires zero plugin configuration data and always uses current app settings.
 */
class CreateLoopRecShortcutActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as LoopRecApplication

        setContent {
            val settings by app.settingsRepository.settingsFlow.collectAsState(initial = LoopSettings())
            LoopRecTheme(oledPureBlack = settings.oledPureBlackDark) {
                CreateLoopRecShortcutScreen(
                    settings = settings,
                    onCancel = {
                        setResult(Activity.RESULT_CANCELED)
                        finish()
                    },
                    onSelectAction = { action ->
                        val result = TaskerDirectActionActivity.buildShortcutResultIntent(this, action)
                        setResult(Activity.RESULT_OK, result)
                        finish()
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreateLoopRecShortcutScreen(
    settings: LoopSettings,
    onCancel: () -> Unit,
    onSelectAction: (TaskerControlAction) -> Unit
) {
    val loopShort = FormattingUtils.formatLoopWindowShort(settings.clampedLoopSeconds)

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = "LoopRec Simple Action",
                        fontWeight = FontWeight.SemiBold
                    )
                },
                navigationIcon = {
                    TextButton(onClick = onCancel) {
                        Text("Cancel")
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
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Bolt,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Tap an action to add (no extra config needed)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Text(
                            text = "Automatically uses your current app settings (currently $loopShort loop · ${settings.qualityPreset.title}).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }
            }

            TaskerControlAction.controlActions.forEach { action ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectAction(action) }
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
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
