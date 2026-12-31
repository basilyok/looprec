package com.basilyok.looprec

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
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
import androidx.compose.runtime.rememberCoroutineScope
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
import com.basilyok.looprec.model.TranscriptExportFormat
import com.basilyok.looprec.service.RecorderRuntimeState
import com.basilyok.looprec.sync.DriveAuthOutcome
import com.basilyok.looprec.ui.MainViewModel
import com.basilyok.looprec.ui.components.AppUpdateDialogHost
import com.basilyok.looprec.ui.screens.ClipDetailScreen
import com.basilyok.looprec.ui.screens.RecorderScreen
import com.basilyok.looprec.ui.screens.SavedClipsScreen
import com.basilyok.looprec.ui.screens.SettingsScreen
import com.basilyok.looprec.ui.theme.LoopRecTheme
import com.basilyok.looprec.update.UpdateUiState
import com.basilyok.looprec.util.FormattingUtils
import com.basilyok.looprec.util.TranscriptFormatter
import com.basilyok.looprec.voiceprint.VoiceprintModelManager
import kotlinx.coroutines.launch
import java.io.File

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
    val scope = rememberCoroutineScope()

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val snapshot by viewModel.recorderSnapshot.collectAsStateWithLifecycle()
    val savedClips by viewModel.savedClips.collectAsStateWithLifecycle()
    val searchHits by viewModel.searchHits.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val playbackState by viewModel.playbackState.collectAsStateWithLifecycle()
    val credentialsSummary by viewModel.credentialsSummary.collectAsStateWithLifecycle()
    val knownSpeakers by viewModel.knownSpeakers.collectAsStateWithLifecycle()
    val voiceprintModelState by viewModel.voiceprintModelState.collectAsStateWithLifecycle()
    val syncStatus by viewModel.syncStatus.collectAsStateWithLifecycle()
    val downloadingClipIds by viewModel.downloadingClipIds.collectAsStateWithLifecycle()
    val driveSetupPromptReason by viewModel.driveSetupPromptReason.collectAsStateWithLifecycle()
    val updateState by viewModel.updateState.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(AppTab.RECORDER) }
    var selectedClipId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingInitialSeekMs by remember { mutableStateOf<Long?>(null) }

    var hasMicPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
        )
    }
    var hasOverlayPermission by remember {
        mutableStateOf(Settings.canDrawOverlays(context))
    }
    var isIgnoringBatteryOptimizations by remember {
        mutableStateOf(
            context.getSystemService(PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(context.packageName) == true
        )
    }
    var canInstallPackages by remember {
        mutableStateOf(viewModel.canRequestPackageInstalls())
    }
    var clipPendingDocumentExport by remember { mutableStateOf<SavedClip?>(null) }
    var transcriptPendingExport by remember { mutableStateOf<Pair<SavedClip, TranscriptExportFormat>?>(null) }

    val snackbarHostState = remember { SnackbarHostState() }

    val launchApkInstaller: (File) -> Unit = { apkFile ->
        runCatching {
            context.startActivity(viewModel.buildInstallApkIntent(apkFile))
        }.onFailure { err ->
            viewModel.emitMessage(err.message ?: "Unable to open Android package installer.")
        }
    }

    val unknownSourcesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        val allowed = viewModel.canRequestPackageInstalls()
        canInstallPackages = allowed
        val ready = viewModel.updateState.value as? UpdateUiState.ReadyToInstall
        if (allowed && ready != null) {
            launchApkInstaller(ready.apkFile)
        }
    }

    // Inform foreground service when UI enters/leaves screen & trigger debounced pull sync / update check on open
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    RecorderRuntimeState.setUiVisible(true)
                    hasMicPermission = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.RECORD_AUDIO
                    ) == PackageManager.PERMISSION_GRANTED
                    hasOverlayPermission = Settings.canDrawOverlays(context)
                    isIgnoringBatteryOptimizations = context.getSystemService(PowerManager::class.java)
                        ?.isIgnoringBatteryOptimizations(context.packageName) == true
                    canInstallPackages = viewModel.canRequestPackageInstalls()
                    viewModel.onAppForegrounded()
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
            viewModel.emitMessage("Microphone permission is needed to start loop recording.")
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

    val exportTranscriptLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("*/*")
    ) { destinationUri ->
        val pending = transcriptPendingExport
        transcriptPendingExport = null
        if (destinationUri != null && pending != null) {
            viewModel.exportTranscriptToUri(pending.first, pending.second, destinationUri)
        }
    }

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        if (treeUri != null) {
            viewModel.onSafFolderPicked(treeUri)
        }
    }

    val driveConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onGoogleDriveConsentResult(result.data)
    }

    val handleDriveOutcome: (DriveAuthOutcome) -> Unit = { outcome ->
        when (outcome) {
            is DriveAuthOutcome.Authorized -> viewModel.onDriveAuthorizedToken(outcome.accessToken)
            is DriveAuthOutcome.NeedsResolution -> {
                runCatching {
                    driveConsentLauncher.launch(
                        IntentSenderRequest.Builder(outcome.pendingIntent.intentSender).build()
                    )
                }.onFailure { err ->
                    viewModel.emitMessage(err.message ?: "Unable to launch Google consent prompt.")
                }
            }
            is DriveAuthOutcome.LaunchBrowserOAuth -> {
                runCatching { context.startActivity(outcome.browserIntent) }
                    .onFailure { viewModel.emitMessage("Could not open browser for Google sign-in.") }
            }
            is DriveAuthOutcome.SetupRequired -> {
                currentTab = AppTab.SETTINGS
                viewModel.showDriveSetupPrompt(outcome.reason)
            }
            is DriveAuthOutcome.Failed -> viewModel.emitMessage(outcome.message)
        }
    }

    val launchDriveConnect: () -> Unit = {
        scope.launch {
            handleDriveOutcome(viewModel.beginGoogleDriveConnect())
        }
    }

    LaunchedEffect(viewModel) {
        viewModel.autoInstallEvents.collect { apkFile ->
            canInstallPackages = viewModel.canRequestPackageInstalls()
            if (canInstallPackages) {
                launchApkInstaller(apkFile)
            }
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
                        selectedClipId = event.clip.id
                        pendingInitialSeekMs = null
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

    AppUpdateDialogHost(
        updateState = updateState,
        isRecording = snapshot.isRecording,
        canInstallPackages = canInstallPackages,
        onDownloadAndUpdate = viewModel::downloadAndInstallUpdate,
        onCancelDownload = viewModel::cancelUpdateDownload,
        onInstallReadyApk = launchApkInstaller,
        onRequestUnknownSourcesPermission = {
            runCatching {
                unknownSourcesLauncher.launch(viewModel.buildUnknownSourcesSettingsIntent())
            }.onFailure { err ->
                viewModel.emitMessage(err.message ?: "Unable to open Install Unknown Apps settings.")
            }
        },
        onDismissForSession = viewModel::dismissUpdatePromptForSession,
        onSkipVersion = viewModel::skipUpdateVersion
    )

    val selectedClip = selectedClipId?.let { id -> savedClips.firstOrNull { it.id == id } }
    if (selectedClip != null) {
        BackHandler {
            selectedClipId = null
            pendingInitialSeekMs = null
        }
        ClipDetailScreen(
            clip = selectedClip,
            playbackState = playbackState,
            knownSpeakers = knownSpeakers,
            recentSpeakerNames = settings.recentSpeakerNames,
            voiceprintModelReady = voiceprintModelState is VoiceprintModelManager.ModelState.Ready,
            hasActiveApiKey = credentialsSummary.hasKey(settings.transcriptionProvider),
            isDownloadingAudio = selectedClip.id in downloadingClipIds,
            initialSeekMs = pendingInitialSeekMs,
            onBack = {
                selectedClipId = null
                pendingInitialSeekMs = null
            },
            onTogglePlay = { seekMs ->
                viewModel.togglePlayClip(selectedClip, seekMs)
                pendingInitialSeekMs = null
            },
            onSeekMs = viewModel::seekPlaybackMs,
            onSeekDeltaMs = viewModel::seekPlaybackDeltaMs,
            onSeekFraction = viewModel::seekPlayback,
            onChangeSpeed = viewModel::setPlaybackSpeed,
            onDownloadAudio = { viewModel.downloadRemoteAudio(selectedClip) },
            onRemoveLocalAudio = { viewModel.removeLocalAudioOnly(selectedClip) },
            onRenameClip = { newName -> viewModel.renameClip(selectedClip, newName) },
            onDeleteLocalOnly = { viewModel.deleteClipLocalOnly(selectedClip) },
            onDeleteEverywhere = { viewModel.deleteClipEverywhere(selectedClip) },
            onTranscribeNow = { viewModel.transcribeClip(selectedClip) },
            onOpenSettings = {
                selectedClipId = null
                pendingInitialSeekMs = null
                currentTab = AppTab.SETTINGS
            },
            onShareAudio = {
                runCatching { context.startActivity(viewModel.buildShareIntent(selectedClip)) }
            },
            onShareTranscript = { fmt ->
                runCatching { context.startActivity(viewModel.buildTranscriptShareIntent(selectedClip, fmt)) }
            },
            onExportTranscript = { fmt ->
                transcriptPendingExport = selectedClip to fmt
                val safeName = TranscriptFormatter.sanitizeExportFileName(selectedClip.displayName, selectedClip.id)
                exportTranscriptLauncher.launch("$safeName.${fmt.extension}")
            },
            onRenameSpeaker = { spkId, newName, remember ->
                viewModel.renameSpeaker(selectedClip, spkId, newName, remember)
            },
            onReassignSegmentSpeaker = { segId, targetSpkId, newName ->
                viewModel.reassignSegmentSpeaker(selectedClip, segId, targetSpkId, newName)
            },
            onEditSegmentText = { segId, newText ->
                viewModel.editSegmentText(selectedClip, segId, newText)
            },
            onAcceptSuggestion = { spkId -> viewModel.acceptSpeakerSuggestion(selectedClip, spkId) },
            onDismissSuggestion = { spkId -> viewModel.dismissSpeakerSuggestion(selectedClip, spkId) },
            onNotify = viewModel::emitMessage
        )
        return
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
                            imageVector = if (currentTab == AppTab.RECORDER) Icons.Filled.Mic else Icons.Outlined.Mic,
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
                                imageVector = if (currentTab == AppTab.SAVED) Icons.Filled.AudioFile else Icons.Outlined.AudioFile,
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
                            imageVector = if (currentTab == AppTab.SETTINGS) Icons.Filled.Settings else Icons.Outlined.Settings,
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
                    searchHits = searchHits,
                    totalClipCount = savedClips.size,
                    searchQuery = searchQuery,
                    playbackState = playbackState,
                    syncStatus = syncStatus,
                    syncEnabled = settings.googleDriveSyncEnabled || settings.safSyncEnabled,
                    downloadingClipIds = downloadingClipIds,
                    onSearchQueryChange = viewModel::setSearchQuery,
                    onPullSync = viewModel::syncNow,
                    onReconnectDrive = launchDriveConnect,
                    onOpenClip = { clip, jumpMs ->
                        selectedClipId = clip.id
                        pendingInitialSeekMs = jumpMs
                    },
                    onTogglePlay = { clip -> viewModel.togglePlayClip(clip) },
                    onSeek = viewModel::seekPlayback,
                    onDownloadAudio = viewModel::downloadRemoteAudio,
                    onRemoveLocalAudio = viewModel::removeLocalAudioOnly,
                    onShare = { clip ->
                        runCatching { context.startActivity(viewModel.buildShareIntent(clip)) }
                    },
                    onSaveToDevice = { clip ->
                        clipPendingDocumentExport = clip
                        val safeName = TranscriptFormatter.sanitizeExportFileName(clip.displayName, clip.id)
                        exportDocumentLauncher.launch("$safeName.m4a")
                    },
                    onRename = viewModel::renameClip,
                    onDeleteLocalOnly = viewModel::deleteClipLocalOnly,
                    onDeleteEverywhere = viewModel::deleteClipEverywhere,
                    modifier = Modifier.padding(innerPadding)
                )
            }

            AppTab.SETTINGS -> {
                SettingsScreen(
                    settings = settings,
                    isRecording = snapshot.isRecording,
                    credentialsSummary = credentialsSummary,
                    voiceprintModelState = voiceprintModelState,
                    knownSpeakers = knownSpeakers,
                    syncStatus = syncStatus,
                    onLoopDurationChanged = viewModel::setLoopDurationSeconds,
                    onQualityPresetChanged = viewModel::setQualityPreset,
                    onEcoCoalescedChanged = viewModel::setEcoCoalescedReads,
                    onShowLevelMeterChanged = viewModel::setShowLiveLevelMeter,
                    onAutoStopLowBatteryChanged = viewModel::setAutoStopOnLowBattery,
                    onAutoSaveLowBatteryChanged = viewModel::setAutoSaveOnLowBatteryStop,
                    onOledPureBlackChanged = viewModel::setOledPureBlackDark,
                    onTranscriptionEnabledChanged = viewModel::setTranscriptionEnabled,
                    onAutoTranscribeChanged = viewModel::setAutoTranscribeOnSave,
                    onTranscriptionProviderChanged = viewModel::setTranscriptionProvider,
                    onSaveApiKey = viewModel::saveApiKey,
                    onLanguageCodeChanged = viewModel::setTranscriptionLanguageCode,
                    onAiSummaryEnabledChanged = viewModel::setAiSummaryEnabled,
                    onSummaryProviderChanged = viewModel::setSummaryProvider,
                    onVoiceprintsEnabledChanged = viewModel::setSpeakerVoiceprintsEnabled,
                    onDownloadVoiceModel = viewModel::downloadVoiceprintModel,
                    onDeleteVoiceModel = viewModel::deleteVoiceprintModel,
                    onRenameKnownSpeaker = viewModel::renameKnownSpeaker,
                    onDeleteKnownSpeaker = viewModel::deleteKnownSpeaker,
                    onTranscribeAllPending = viewModel::transcribeAllUntranscribed,
                    onWifiOnlyChanged = viewModel::setWifiOnlyCloudJobs,
                    onRequireChargingChanged = viewModel::setRequireChargingForCloudJobs,
                    onConnectGoogleDrive = launchDriveConnect,
                    onDisconnectGoogleDrive = viewModel::disconnectGoogleDrive,
                    onGoogleDriveSyncToggle = viewModel::setGoogleDriveSyncEnabled,
                    driveSetupPromptReason = driveSetupPromptReason,
                    onDismissDriveSetupPrompt = viewModel::dismissDriveSetupPrompt,
                    onSaveCustomOAuth = viewModel::saveCustomOAuthCredentials,
                    onConnectWithCustomOAuth = { clientId, clientSecret ->
                        scope.launch {
                            handleDriveOutcome(
                                viewModel.connectDriveWithCustomOAuth(clientId, clientSecret)
                            )
                        }
                    },
                    onPickSafFolder = { safFolderLauncher.launch(null) },
                    onClearSafFolder = viewModel::clearSafFolder,
                    onSafSyncToggle = viewModel::setSafSyncEnabled,
                    onSyncNow = viewModel::syncNow,
                    onFreeUpBackedUpAudio = viewModel::freeUpAllBackedUpAudio,
                    hasOverlayPermission = hasOverlayPermission,
                    isIgnoringBatteryOptimizations = isIgnoringBatteryOptimizations,
                    onOpenOverlayPermissionSettings = {
                        val overlayIntent = Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}")
                        )
                        runCatching { context.startActivity(overlayIntent) }
                    },
                    onOpenSystemAppBatterySettings = {
                        val detailsIntent = Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null)
                        )
                        runCatching { context.startActivity(detailsIntent) }
                    },
                    updateState = updateState,
                    onAutoCheckUpdatesChanged = viewModel::setAutoCheckUpdatesOnLaunch,
                    onCheckForUpdatesNow = viewModel::checkForUpdatesManually,
                    onOpenAvailableUpdate = { info ->
                        viewModel.reopenUpdatePrompt()
                        viewModel.downloadAndInstallUpdate(info)
                    },
                    onInstallReadyUpdate = { ready ->
                        if (viewModel.canRequestPackageInstalls()) {
                            launchApkInstaller(ready.apkFile)
                        } else {
                            runCatching {
                                unknownSourcesLauncher.launch(viewModel.buildUnknownSourcesSettingsIntent())
                            }.onFailure { err ->
                                viewModel.emitMessage(
                                    err.message ?: "Unable to open Install Unknown Apps settings."
                                )
                            }
                        }
                    },
                    onNotify = viewModel::emitMessage,
                    modifier = Modifier.padding(innerPadding)
                )
            }
        }
    }
}
