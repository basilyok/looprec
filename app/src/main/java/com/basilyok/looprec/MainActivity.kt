package com.basilyok.looprec

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.basilyok.looprec.model.SavedClip
import com.basilyok.looprec.service.RecorderRuntimeState
import com.basilyok.looprec.ui.MainViewModel
import com.basilyok.looprec.ui.screens.RecorderScreen
import com.basilyok.looprec.ui.screens.SavedClipsScreen
import com.basilyok.looprec.ui.screens.SettingsScreen
import com.basilyok.looprec.ui.theme.LoopRecTheme
import com.basilyok.looprec.util.FormattingUtils

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()

            LoopRecTheme(oledPureBlack = settings.oledPureBlackDark) {
                LoopRecApp(viewModel = viewModel)
            }
        }
    }
}

private enum class AppTab(val label: String) {
    RECORDER("Recorder"),
    SAVED("Saved Loops"),
    SETTINGS("Settings")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LoopRecApp(viewModel: MainViewModel) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val snapshot by viewModel.recorderSnapshot.collectAsStateWithLifecycle()
    val savedClips by viewModel.savedClips.collectAsStateWithLifecycle()
    val playbackState by viewModel.playbackState.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(AppTab.RECORDER) }
    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    var clipPendingDocumentExport by remember { mutableStateOf<SavedClip?>(null) }

    val snackbarHostState = remember { SnackbarHostState() }

    // Inform the foreground service when UI enters/leaves screen so background ticks drop to 0 Hz
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    RecorderRuntimeState.setUiVisible(true)
                    hasMicPermission = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                }
                Lifecycle.Event.ON_STOP -> {
                    RecorderRuntimeState.setUiVisible(false)
                    viewModel.stopPlayback()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            RecorderRuntimeState.setUiVisible(false)
        }
    }

    val permissionsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val micGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        hasMicPermission = micGranted
        if (micGranted) {
            viewModel.startLoopRecording()
        } else {
            RecorderRuntimeState.emitEvent(
                RecorderRuntimeState.Event.Message("Microphone permission is needed to start loop recording.")
            )
        }
    }

    val exportDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("audio/mp4")
    ) { destinationUri ->
        val clip = clipPendingDocumentExport
        clipPendingDocumentExport = null
        if (destinationUri != null && clip != null) {
            viewModel.exportClipToUri(clip, destinationUri)
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                is RecorderRuntimeState.Event.ClipSaved -> {
                    val dur = FormattingUtils.formatClockDuration(event.clip.durationMs)
                    val res = snackbarHostState.showSnackbar(
                        message = "Saved loop ($dur)",
                        actionLabel = "Open",
                        duration = SnackbarDuration.Short
                    )
                    if (res == SnackbarResult.ActionPerformed) {
                        currentTab = AppTab.SAVED
                    }
                }
                is RecorderRuntimeState.Event.Message -> {
                    snackbarHostState.showSnackbar(
                        message = event.text,
                        duration = SnackbarDuration.Short
                    )
                }
            }
        }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = when (currentTab) {
                            AppTab.RECORDER -> "LoopRec"
                            AppTab.SAVED -> "Saved Loops"
                            AppTab.SETTINGS -> "Settings"
                        },
                        fontWeight = FontWeight.SemiBold
                    )
                }
            )
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = currentTab == AppTab.RECORDER,
                    onClick = { currentTab = AppTab.RECORDER },
                    icon = {
                        Icon(
                            imageVector = if (currentTab == AppTab.RECORDER) {
                                Icons.Filled.Mic
                            } else {
                                Icons.Outlined.Mic
                            },
                            contentDescription = AppTab.RECORDER.label
                        )
                    },
                    label = { Text(AppTab.RECORDER.label) }
                )

                NavigationBarItem(
                    selected = currentTab == AppTab.SAVED,
                    onClick = { currentTab = AppTab.SAVED },
                    icon = {
                        BadgedBox(
                            badge = {
                                if (savedClips.isNotEmpty()) {
                                    Badge { Text(savedClips.size.toString()) }
                                }
                            }
                        ) {
                            Icon(
                                imageVector = if (currentTab == AppTab.SAVED) {
                                    Icons.Filled.AudioFile
                                } else {
                                    Icons.Outlined.AudioFile
                                },
                                contentDescription = AppTab.SAVED.label
                            )
                        }
                    },
                    label = { Text(AppTab.SAVED.label) }
                )

                NavigationBarItem(
                    selected = currentTab == AppTab.SETTINGS,
                    onClick = { currentTab = AppTab.SETTINGS },
                    icon = {
                        Icon(
                            imageVector = if (currentTab == AppTab.SETTINGS) {
                                Icons.Filled.Settings
                            } else {
                                Icons.Outlined.Settings
                            },
                            contentDescription = AppTab.SETTINGS.label
                        )
                    },
                    label = { Text(AppTab.SETTINGS.label) }
                )
            }
        }
    ) { innerPadding ->
        when (currentTab) {
            AppTab.RECORDER -> {
                RecorderScreen(
                    snapshot = snapshot,
                    settings = settings,
                    hasMicPermission = hasMicPermission,
                    onRequestPermissionsAndStart = {
                        val perms = buildList {
                            add(Manifest.permission.RECORD_AUDIO)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                add(Manifest.permission.POST_NOTIFICATIONS)
                            }
                        }.toTypedArray()
                        permissionsLauncher.launch(perms)
                    },
                    onStartRecording = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                            ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.POST_NOTIFICATIONS
                            ) != PackageManager.PERMISSION_GRANTED
                        ) {
                            permissionsLauncher.launch(
                                arrayOf(
                                    Manifest.permission.RECORD_AUDIO,
                                    Manifest.permission.POST_NOTIFICATIONS
                                )
                            )
                        } else {
                            viewModel.startLoopRecording()
                        }
                    },
                    onStopRecording = viewModel::stopLoopRecording,
                    onSaveLoop = viewModel::saveCurrentLoop,
                    onSaveAndContinue = viewModel::saveAndKeepRecording,
                    onFinishClip = viewModel::finishExtendedClip,
                    onDiscardClip = viewModel::discardExtendedClip,
                    onClearBuffer = viewModel::clearLoopBuffer,
                    onOpenSettings = { currentTab = AppTab.SETTINGS },
                    onDismissError = viewModel::dismissError,
                    modifier = Modifier.padding(innerPadding)
                )
            }

            AppTab.SAVED -> {
                SavedClipsScreen(
                    clips = savedClips,
                    playbackState = playbackState,
                    onTogglePlay = viewModel::togglePlayClip,
                    onSeek = viewModel::seekPlayback,
                    onShare = { clip ->
                        runCatching {
                            context.startActivity(viewModel.buildShareIntent(clip))
                        }
                    },
                    onSaveToDevice = { clip ->
                        clipPendingDocumentExport = clip
                        val safeName = clip.displayName
                            .replace(Regex("[^A-Za-z0-9._ -]"), "_")
                            .trim()
                            .ifEmpty { clip.id }
                        exportDocumentLauncher.launch("$safeName.m4a")
                    },
                    onRename = viewModel::renameClip,
                    onDelete = viewModel::deleteClip,
                    modifier = Modifier.padding(innerPadding)
                )
            }

            AppTab.SETTINGS -> {
                SettingsScreen(
                    settings = settings,
                    isRecording = snapshot.isRecording,
                    onLoopDurationChanged = viewModel::setLoopDurationSeconds,
                    onQualityPresetChanged = viewModel::setQualityPreset,
                    onEcoCoalescedChanged = viewModel::setEcoCoalescedReads,
                    onShowLevelMeterChanged = viewModel::setShowLiveLevelMeter,
                    onAutoStopLowBatteryChanged = viewModel::setAutoStopOnLowBattery,
                    onAutoSaveLowBatteryChanged = viewModel::setAutoSaveOnLowBatteryStop,
                    onOledPureBlackChanged = viewModel::setOledPureBlackDark,
                    onOpenSystemAppBatterySettings = {
                        val detailsIntent = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null)
                        )
                        runCatching { context.startActivity(detailsIntent) }
                    },
                    modifier = Modifier.padding(innerPadding)
                )
            }
        }
    }
}
