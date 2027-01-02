package com.basilyok.looprec.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.SettingsApplications
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.SystemUpdateAlt
import androidx.compose.material.icons.outlined.Transcribe
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.basilyok.looprec.BuildConfig
import com.basilyok.looprec.data.CredentialsSummary
import com.basilyok.looprec.model.AudioQualityPreset
import com.basilyok.looprec.model.KnownSpeakerProfile
import com.basilyok.looprec.model.LoopSettings
import com.basilyok.looprec.model.SummaryProvider
import com.basilyok.looprec.model.TranscriptionProvider
import com.basilyok.looprec.sync.SyncUiStatus
import com.basilyok.looprec.update.AppUpdateInfo
import com.basilyok.looprec.update.UpdateUiState
import com.basilyok.looprec.util.FormattingUtils
import com.basilyok.looprec.util.TranscriptFormatter
import com.basilyok.looprec.voiceprint.VoiceprintModelManager
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: LoopSettings,
    isRecording: Boolean,
    credentialsSummary: CredentialsSummary,
    voiceprintModelState: VoiceprintModelManager.ModelState,
    knownSpeakers: List<KnownSpeakerProfile>,
    syncStatus: SyncUiStatus,
    onLoopDurationChanged: (Int) -> Unit,
    onQualityPresetChanged: (AudioQualityPreset) -> Unit,
    onEcoCoalescedChanged: (Boolean) -> Unit,
    onShowLevelMeterChanged: (Boolean) -> Unit,
    onAutoStopLowBatteryChanged: (Boolean) -> Unit,
    onAutoSaveLowBatteryChanged: (Boolean) -> Unit,
    onOledPureBlackChanged: (Boolean) -> Unit,
    onTranscriptionEnabledChanged: (Boolean) -> Unit,
    onAutoTranscribeChanged: (Boolean) -> Unit,
    onTranscriptionProviderChanged: (TranscriptionProvider) -> Unit,
    onSaveApiKey: (TranscriptionProvider, String) -> Unit,
    onLanguageCodeChanged: (String) -> Unit,
    onAiSummaryEnabledChanged: (Boolean) -> Unit,
    onSummaryProviderChanged: (SummaryProvider) -> Unit,
    onVoiceprintsEnabledChanged: (Boolean) -> Unit,
    onDownloadVoiceModel: () -> Unit,
    onDeleteVoiceModel: () -> Unit,
    onRenameKnownSpeaker: (String, String) -> Unit,
    onDeleteKnownSpeaker: (String) -> Unit,
    onTranscribeAllPending: () -> Unit,
    onWifiOnlyChanged: (Boolean) -> Unit,
    onRequireChargingChanged: (Boolean) -> Unit,
    onConnectGoogleDrive: () -> Unit,
    onDisconnectGoogleDrive: () -> Unit,
    onGoogleDriveSyncToggle: (Boolean) -> Unit,
    driveSetupPromptReason: String?,
    onDismissDriveSetupPrompt: () -> Unit,
    onSaveCustomOAuth: (clientId: String, clientSecret: String) -> Unit,
    onConnectWithCustomOAuth: (clientId: String, clientSecret: String) -> Unit,
    onPickSafFolder: () -> Unit,
    onClearSafFolder: () -> Unit,
    onSafSyncToggle: (Boolean) -> Unit,
    onSyncNow: () -> Unit,
    onFreeUpBackedUpAudio: () -> Unit,
    hasOverlayPermission: Boolean,
    isIgnoringBatteryOptimizations: Boolean,
    onOpenOverlayPermissionSettings: () -> Unit,
    onOpenSystemAppBatterySettings: () -> Unit,
    updateState: UpdateUiState,
    onAutoCheckUpdatesChanged: (Boolean) -> Unit,
    onCheckForUpdatesNow: () -> Unit,
    onOpenAvailableUpdate: (AppUpdateInfo) -> Unit,
    onInstallReadyUpdate: (UpdateUiState.ReadyToInstall) -> Unit,
    onNotify: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val currentSeconds = settings.clampedLoopSeconds
    var sliderSeconds by remember { mutableFloatStateOf(currentSeconds.toFloat()) }

    LaunchedEffect(currentSeconds) {
        sliderSeconds = currentSeconds.toFloat()
    }

    val previewSeconds = ((sliderSeconds / 30f).roundToInt() * 30)
        .coerceIn(LoopSettings.MIN_LOOP_SECONDS, LoopSettings.MAX_LOOP_SECONDS)
    val estimatedBytes = settings.qualityPreset.estimatedLoopBytes(previewSeconds)

    var apiKeyDialogProvider by remember { mutableStateOf<TranscriptionProvider?>(null) }
    var showCompareProvidersDialog by remember { mutableStateOf(false) }
    var showKnownSpeakersDialog by remember { mutableStateOf(false) }
    var showDriveSetupDialog by remember { mutableStateOf(false) }
    var oauthClientDraft by remember(settings.customGoogleOAuthClientId) {
        mutableStateOf(settings.customGoogleOAuthClientId)
    }
    var oauthSecretDraft by remember { mutableStateOf("") }

    LaunchedEffect(driveSetupPromptReason) {
        if (driveSetupPromptReason != null) {
            showDriveSetupDialog = true
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Loop Length Section
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Loop Length",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = FormattingUtils.formatLoopWindowShort(previewSeconds),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Only the most recent ${FormattingUtils.formatLoopWindowShort(previewSeconds)} is kept (~${
                        FormattingUtils.formatByteSize(estimatedBytes)
                    } rolling buffer). Older audio is automatically evicted.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(12.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LoopSettings.PRESET_DURATIONS_SECONDS.forEach { presetSec ->
                        FilterChip(
                            selected = currentSeconds == presetSec,
                            onClick = {
                                sliderSeconds = presetSec.toFloat()
                                onLoopDurationChanged(presetSec)
                            },
                            label = { Text(FormattingUtils.formatLoopWindowShort(presetSec)) }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Slider(
                    value = sliderSeconds,
                    onValueChange = { raw -> sliderSeconds = raw },
                    onValueChangeFinished = {
                        val snapped = ((sliderSeconds / 30f).roundToInt() * 30)
                            .coerceIn(LoopSettings.MIN_LOOP_SECONDS, LoopSettings.MAX_LOOP_SECONDS)
                        sliderSeconds = snapped.toFloat()
                        onLoopDurationChanged(snapped)
                    },
                    valueRange = LoopSettings.MIN_LOOP_SECONDS.toFloat()..LoopSettings.MAX_LOOP_SECONDS.toFloat()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = {
                            val next = (currentSeconds - 30).coerceAtLeast(LoopSettings.MIN_LOOP_SECONDS)
                            sliderSeconds = next.toFloat()
                            onLoopDurationChanged(next)
                        },
                        enabled = currentSeconds > LoopSettings.MIN_LOOP_SECONDS
                    ) {
                        Icon(imageVector = Icons.Outlined.Remove, contentDescription = "Decrease 30s")
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("30s")
                    }

                    Text(
                        text = "30s – 60m",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    OutlinedButton(
                        onClick = {
                            val next = (currentSeconds + 30).coerceAtMost(LoopSettings.MAX_LOOP_SECONDS)
                            sliderSeconds = next.toFloat()
                            onLoopDurationChanged(next)
                        },
                        enabled = currentSeconds < LoopSettings.MAX_LOOP_SECONDS
                    ) {
                        Icon(imageVector = Icons.Outlined.Add, contentDescription = "Increase 30s")
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("30s")
                    }
                }

                if (isRecording) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Loop length updates apply immediately without interrupting active recording.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        // 2. Audio Quality Section
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Audio Quality",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Encoded directly by hardware AAC-LC MediaCodec. Lower sample rates reduce audio HAL and storage wakeups.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(12.dp))

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    AudioQualityPreset.entries.forEach { preset ->
                        QualityPresetItem(
                            preset = preset,
                            selected = settings.qualityPreset == preset,
                            onClick = { onQualityPresetChanged(preset) }
                        )
                    }
                }
            }
        }

        // 3. Transcription & Speaker Labeling Section
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Outlined.Transcribe,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Transcription & Speakers",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Bring your own API key (encrypted locally with Android Keystore). Runs post-save via WorkManager — zero impact on 24/7 loop battery life.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(12.dp))

                SettingSwitchRow(
                    title = "Enable Cloud Transcription",
                    subtitle = "Transcribe saved clips with speaker diarization and word timestamps.",
                    checked = settings.transcriptionEnabled,
                    onCheckedChange = onTranscriptionEnabledChanged
                )

                if (settings.transcriptionEnabled) {
                    Spacer(modifier = Modifier.height(8.dp))
                    SettingSwitchRow(
                        title = "Auto-Transcribe After Saving",
                        subtitle = "Automatically queue newly saved clips in the background.",
                        checked = settings.autoTranscribeOnSave,
                        onCheckedChange = onAutoTranscribeChanged
                    )

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Active Provider",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        TextButton(onClick = { showCompareProvidersDialog = true }) {
                            Text("Compare All")
                        }
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    TranscriptionProvider.entries.forEach { provider ->
                        val hasKey = credentialsSummary.hasKey(provider)
                        val preview = credentialsSummary.preview(provider)
                        val selected = settings.transcriptionProvider == provider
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
                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.22f)
                            } else {
                                MaterialTheme.colorScheme.surface
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clickable { onTranscriptionProviderChanged(provider) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                RadioButton(
                                    selected = selected,
                                    onClick = { onTranscriptionProviderChanged(provider) },
                                    modifier = Modifier.padding(top = 2.dp)
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = provider.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(50),
                                            color = MaterialTheme.colorScheme.primaryContainer
                                        ) {
                                            Text(
                                                text = provider.bestForTag,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                            )
                                        }
                                        Surface(
                                            shape = RoundedCornerShape(50),
                                            color = MaterialTheme.colorScheme.secondaryContainer
                                        ) {
                                            Text(
                                                text = provider.approxCostPerHour,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = "${provider.modelLabel} · ${provider.freeTierSummary}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        RatingDotsRow("Accuracy", provider.accuracyRating)
                                        RatingDotsRow("Speakers", provider.diarizationRating)
                                    }
                                    Text(
                                        text = "${provider.highlightModeLabel} · ${provider.summaryIncludedLabel} · ${provider.longClipLabel}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        text = if (hasKey) "Key saved ($preview)" else "No API key configured",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (hasKey) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.error
                                        }
                                    )
                                }
                                IconButton(onClick = { apiKeyDialogProvider = provider }) {
                                    Icon(Icons.Outlined.Key, contentDescription = "Configure API key")
                                }
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                    Text(
                        text = "Language",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        LoopSettings.COMMON_LANGUAGE_OPTIONS.forEach { (code, label) ->
                            FilterChip(
                                selected = settings.transcriptionLanguageCode == code,
                                onClick = { onLanguageCodeChanged(code) },
                                label = { Text(label) }
                            )
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                    SettingSwitchRow(
                        title = "AI Title & Bullet Summary",
                        subtitle = "Replaces default \"Loop …\" titles (never overwrites manually edited titles).",
                        checked = settings.aiSummaryEnabled,
                        onCheckedChange = onAiSummaryEnabledChanged
                    )
                    if (settings.aiSummaryEnabled) {
                        Spacer(modifier = Modifier.height(6.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            SummaryProvider.entries.forEach { sp ->
                                FilterChip(
                                    selected = settings.summaryProvider == sp,
                                    onClick = { onSummaryProviderChanged(sp) },
                                    label = { Text(sp.name.lowercase().replaceFirstChar { it.uppercase() }) }
                                )
                            }
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                    // On-device cross-clip speaker recognition
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.RecordVoiceOver,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Cross-Clip Voice Recognition",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    SettingSwitchRow(
                        title = "Auto-Recognize Returning Speakers",
                        subtitle = "Matches voices locally with CAM++ ONNX (${VoiceprintModelManager.MODEL_SIZE_LABEL}). Works with all cloud providers.",
                        checked = settings.speakerVoiceprintsEnabled,
                        onCheckedChange = onVoiceprintsEnabledChanged
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    when (voiceprintModelState) {
                        is VoiceprintModelManager.ModelState.NotDownloaded -> {
                            OutlinedButton(
                                onClick = onDownloadVoiceModel,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Download Voice Model (${VoiceprintModelManager.MODEL_SIZE_LABEL})")
                            }
                        }
                        is VoiceprintModelManager.ModelState.Downloading -> {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = "Downloading voice model… ${(voiceprintModelState.progress * 100).roundToInt()}%",
                                    style = MaterialTheme.typography.labelSmall
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                LinearProgressIndicator(
                                    progress = { voiceprintModelState.progress },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                        is VoiceprintModelManager.ModelState.Ready -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { showKnownSpeakersDialog = true },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Known Speakers (${knownSpeakers.size})")
                                }
                                TextButton(onClick = onDeleteVoiceModel) {
                                    Text("Remove Model")
                                }
                            }
                        }
                        is VoiceprintModelManager.ModelState.Error -> {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = voiceprintModelState.message,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                                OutlinedButton(
                                    onClick = onDownloadVoiceModel,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Retry Download")
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onTranscribeAllPending,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Transcribe Untranscribed Clips")
                    }
                }
            }
        }

        // 4. Cloud Backup & Two-Way Sync Section
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.CloudUpload,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Cloud Backup & Sync",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    IconButton(onClick = { showDriveSetupDialog = true }) {
                        Icon(Icons.AutoMirrored.Outlined.HelpOutline, contentDescription = "Drive OAuth Setup Guide")
                    }
                }
                Text(
                    text = "Two-way event-driven sync (zero periodic polling). Both destinations share the visible LoopRec/<clip>/ folder format.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Google Drive target
                Text(
                    text = "Google Drive",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(4.dp))
                if (settings.googleDriveSyncEnabled || settings.googleDriveAccountEmail.isNotBlank()) {
                    SettingSwitchRow(
                        title = settings.googleDriveAccountEmail.ifBlank { "Google Drive connected" },
                        subtitle = "Syncs using non-sensitive drive.file scope (LoopRec folder only).",
                        checked = settings.googleDriveSyncEnabled,
                        onCheckedChange = onGoogleDriveSyncToggle
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onConnectGoogleDrive) { Text("Reconnect") }
                        TextButton(onClick = onDisconnectGoogleDrive) { Text("Disconnect") }
                    }
                } else {
                    Button(
                        onClick = onConnectGoogleDrive,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Connect Google Drive")
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (settings.customGoogleOAuthClientId.isNotBlank()) {
                                "Using Browser OAuth (Desktop client)"
                            } else {
                                "Needs 1-time Google Cloud setup"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { showDriveSetupDialog = true }) {
                            Text("Setup Guide")
                        }
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                // SAF / Local folder target
                Text(
                    text = "Local / External Sync Folder (SAF)",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Works with Syncthing, FolderSync, Nextcloud, or SD card storage — no Google Cloud setup needed.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                if (settings.safTreeUri.isNotBlank()) {
                    SettingSwitchRow(
                        title = settings.safFolderDisplayName.ifBlank { "Selected backup folder" },
                        subtitle = "Creates LoopRec/ subfolder with audio.m4a, transcript.md, and metadata.",
                        checked = settings.safSyncEnabled,
                        onCheckedChange = onSafSyncToggle
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onPickSafFolder) { Text("Change Folder") }
                        TextButton(onClick = onClearSafFolder) { Text("Remove") }
                    }
                } else {
                    OutlinedButton(
                        onClick = onPickSafFolder,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Outlined.FolderOpen, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Choose Sync Folder")
                    }
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                SettingSwitchRow(
                    title = "Wi-Fi Only for Cloud Jobs",
                    subtitle = "Prevents cellular data use for transcription, model downloads, and Drive sync.",
                    checked = settings.wifiOnlyCloudJobs,
                    onCheckedChange = onWifiOnlyChanged
                )
                Spacer(modifier = Modifier.height(6.dp))
                SettingSwitchRow(
                    title = "Require Charging for Cloud Jobs",
                    subtitle = "Queues background transcription & backup until the phone is plugged in.",
                    checked = settings.requireChargingForCloudJobs,
                    onCheckedChange = onRequireChargingChanged
                )

                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = onSyncNow,
                        enabled = !syncStatus.isSyncing && (settings.googleDriveSyncEnabled || settings.safSyncEnabled),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (syncStatus.isSyncing) "Syncing…" else "Sync Now")
                    }
                    OutlinedButton(
                        onClick = onFreeUpBackedUpAudio,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Free Up Audio")
                    }
                }
            }
        }

        // 5. Battery & Power Optimization Section
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Outlined.BatterySaver,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Battery Optimization",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                SettingSwitchRow(
                    title = "Coalesced Eco Audio Reads (500ms)",
                    subtitle = "Batches microphone reads into 500ms blocks (~2 CPU wakeups/sec) when screen is off or meter is hidden.",
                    checked = settings.ecoCoalescedReads,
                    onCheckedChange = onEcoCoalescedChanged
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                SettingSwitchRow(
                    title = "Live Input Level Meter",
                    subtitle = "Off by default to eliminate PCM amplitude scanning and screen redraws. Automatically pauses when backgrounded.",
                    checked = settings.showLiveLevelMeter,
                    onCheckedChange = onShowLevelMeterChanged
                )

                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                SettingSwitchRow(
                    title = "Auto-Stop on Low Battery",
                    subtitle = "Stops the foreground microphone service when Android signals low battery.",
                    checked = settings.autoStopOnLowBattery,
                    onCheckedChange = onAutoStopLowBatteryChanged
                )

                if (settings.autoStopOnLowBattery) {
                    Spacer(modifier = Modifier.height(8.dp))
                    SettingSwitchRow(
                        title = "Auto-Save Loop Before Low-Battery Stop",
                        subtitle = "Exports your current rolling buffer before shutting down on low battery.",
                        checked = settings.autoSaveOnLowBatteryStop,
                        onCheckedChange = onAutoSaveLowBatteryChanged
                    )
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                SettingSwitchRow(
                    title = "OLED Pure Black Dark Mode",
                    subtitle = "Uses true #000000 surfaces in dark theme to turn off OLED pixels while viewing the app.",
                    checked = settings.oledPureBlackDark,
                    onCheckedChange = onOledPureBlackChanged
                )

                Spacer(modifier = Modifier.height(14.dp))

                OutlinedButton(
                    onClick = onOpenSystemAppBatterySettings,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Outlined.SettingsApplications,
                        contentDescription = null
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("System App Battery Settings")
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "If your phone manufacturer aggressively kills background services, set LoopRec to \"Unrestricted\" in system battery settings. Network access is only used for opt-in post-save transcription and cloud backup.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Card 7: Tasker & Automation
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Outlined.Bolt,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Tasker & Automation",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                Text(
                    text = "• Plugin Mode (Plugin → LoopRec): pick an action, then tap the Configuration ✏️ pencil icon once — it auto-fills immediately using current app settings (no form to fill out; use LoopRec Control for custom titles/%variables).\n\n" +
                        "• Shortcut Mode (App → Shortcut): tap the magnifying glass 🔍 on the right of the Shortcut field (next to the 🏷️ variable tag icon) and pick any LoopRec action in 1 tap.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(8.dp))

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        "Start Loop Recording",
                        "Save Buffered",
                        "Save Buffered & Keep Recording",
                        "Finish & Save Clip",
                        "Discard Clip",
                        "Reset Loop",
                        "Stop Recording",
                        "LoopRec Control (Custom)"
                    ).forEach { label ->
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Background Mic Start (Display over other apps)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Required on Android 14+ so Tasker can start recording while LoopRec is closed.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (hasOverlayPermission) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.errorContainer
                        }
                    ) {
                        Text(
                            text = if (hasOverlayPermission) "Allowed" else "Off",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (hasOverlayPermission) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onErrorContainer
                            },
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                if (!hasOverlayPermission) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onOpenOverlayPermissionSettings,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Allow Display Over Other Apps")
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Unrestricted Battery",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = "Prevents Doze from delaying or killing Tasker-triggered recording.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (isIgnoringBatteryOptimizations) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.secondaryContainer
                        }
                    ) {
                        Text(
                            text = if (isIgnoringBatteryOptimizations) "Unrestricted" else "Optimized",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isIgnoringBatteryOptimizations) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            },
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = "Output Variables Returned to Tasker",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "%looprec_status · %looprec_is_recording · %looprec_is_extended · %looprec_buffered_ms · %looprec_clip_id · %looprec_clip_name · %looprec_clip_path · %looprec_clip_duration_ms",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "Checking if LoopRec is recording",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "%looprec_* variables are local: they only exist in the same task, right after a LoopRec Plugin action (Shortcuts return none).\n" +
                        "• In a task: run Plugin → LoopRec → Get Status, then If %looprec_is_recording ~ true.\n" +
                        "• Anywhere: make a profile State → Plugin → LoopRec Is Recording (Invert = not recording) with Enter task Variable Set %LoopRecRecording To 1 and Exit task Variable Clear %LoopRecRecording.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Card 8: App Updates (GitHub Releases)
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Outlined.SystemUpdateAlt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "App Updates",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = "v${BuildConfig.VERSION_NAME}",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                SettingSwitchRow(
                    title = "Check for Updates When Opened",
                    subtitle = "Automatically checks GitHub Releases on launch and prompts to download & update (zero background polling while closed).",
                    checked = settings.autoCheckUpdatesOnLaunch,
                    onCheckedChange = onAutoCheckUpdatesChanged
                )

                Spacer(modifier = Modifier.height(12.dp))

                when (updateState) {
                    is UpdateUiState.Available -> {
                        val info = updateState.info
                        Button(
                            onClick = { onOpenAvailableUpdate(info) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Download & Update to ${info.tagName}")
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                    is UpdateUiState.ReadyToInstall -> {
                        Button(
                            onClick = { onInstallReadyUpdate(updateState) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Install Downloaded Update (${updateState.info.tagName})")
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                    }
                    else -> Unit
                }

                val isChecking = updateState is UpdateUiState.Checking
                val isDownloading = updateState is UpdateUiState.Downloading
                OutlinedButton(
                    onClick = onCheckForUpdatesNow,
                    enabled = !isChecking && !isDownloading,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        when {
                            isChecking -> "Checking GitHub Releases…"
                            isDownloading -> "Downloading Update…"
                            else -> "Check for Updates Now"
                        }
                    )
                }
            }
        }
    }

    // API key input dialog
    val targetProvider = apiKeyDialogProvider
    if (targetProvider != null) {
        var keyDraft by remember(targetProvider) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { apiKeyDialogProvider = null },
            title = { Text("${targetProvider.title} API Key") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (credentialsSummary.hasKey(targetProvider)) {
                            "Currently saved: ${credentialsSummary.preview(targetProvider)}. Enter a new key to replace it or clear it below."
                        } else {
                            "Stored encrypted locally via Android Keystore. Never uploaded to cloud backups."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = keyDraft,
                        onValueChange = { keyDraft = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text("Paste API Key") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSaveApiKey(targetProvider, keyDraft)
                        apiKeyDialogProvider = null
                    },
                    enabled = keyDraft.isNotBlank()
                ) { Text("Save Key") }
            },
            dismissButton = {
                Row {
                    if (credentialsSummary.hasKey(targetProvider)) {
                        TextButton(
                            onClick = {
                                onSaveApiKey(targetProvider, "")
                                apiKeyDialogProvider = null
                            }
                        ) { Text("Clear", color = MaterialTheme.colorScheme.error) }
                    }
                    TextButton(onClick = { apiKeyDialogProvider = null }) { Text("Cancel") }
                }
            }
        )
    }

    // Known speakers manager dialog
    if (showKnownSpeakersDialog) {
        var renamingProfile by remember { mutableStateOf<KnownSpeakerProfile?>(null) }
        var renameDraft by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showKnownSpeakersDialog = false },
            title = { Text("Known Speakers") },
            text = {
                if (knownSpeakers.isEmpty()) {
                    Text(
                        text = "No voiceprints enrolled yet. Rename a speaker inside any transcript and check \"Remember voice\".",
                        style = MaterialTheme.typography.bodySmall
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        knownSpeakers.forEach { profile ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(profile.name, fontWeight = FontWeight.Medium)
                                    Text(
                                        "${profile.sampleCount} ${if (profile.sampleCount == 1) "sample" else "samples"}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                TextButton(onClick = {
                                    renamingProfile = profile
                                    renameDraft = profile.name
                                }) { Text("Rename") }
                                IconButton(onClick = { onDeleteKnownSpeaker(profile.id) }) {
                                    Icon(
                                        Icons.Outlined.Delete,
                                        contentDescription = "Delete voiceprint",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showKnownSpeakersDialog = false }) { Text("Done") }
            }
        )

        val rp = renamingProfile
        if (rp != null) {
            AlertDialog(
                onDismissRequest = { renamingProfile = null },
                title = { Text("Rename Known Speaker") },
                text = {
                    OutlinedTextField(
                        value = renameDraft,
                        onValueChange = { renameDraft = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            onRenameKnownSpeaker(rp.id, renameDraft)
                            renamingProfile = null
                        },
                        enabled = renameDraft.isNotBlank()
                    ) { Text("Save") }
                },
                dismissButton = {
                    TextButton(onClick = { renamingProfile = null }) { Text("Cancel") }
                }
            )
        }
    }

    // Compare all transcription providers dialog
    if (showCompareProvidersDialog) {
        AlertDialog(
            onDismissRequest = { showCompareProvidersDialog = false },
            title = { Text("Compare Transcribers") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TranscriptionProvider.entries.forEach { provider ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(
                                width = if (settings.transcriptionProvider == provider) 1.5.dp else 1.dp,
                                color = if (settings.transcriptionProvider == provider) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.outlineVariant
                                }
                            ),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "${provider.title} (${provider.modelLabel})",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = provider.approxCostPerHour,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                Text(
                                    text = "${provider.bestForTag} · ${provider.approxCostPerMin} · ${provider.freeTierSummary}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    RatingDotsRow("Accuracy", provider.accuracyRating)
                                    RatingDotsRow("Speakers", provider.diarizationRating)
                                }
                                Text(
                                    text = "• Playback: ${provider.highlightModeLabel}\n" +
                                        "• Long clips: ${provider.longClipLabel}\n" +
                                        "• AI Summary: ${provider.summaryIncludedLabel}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                    Text(
                        text = "Approx. pay-as-you-go rates as of late 2026 (including speaker diarization where billed separately). Actual bills vary by language, add-ons, and provider updates.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showCompareProvidersDialog = false }) { Text("Close") }
            }
        )
    }

    // Google Drive OAuth setup guide: Option 1 (Desktop PKCE Browser, no SHA-1) + Option 2 (Android SHA-1)
    if (showDriveSetupDialog) {
        val sha1 = remember { TranscriptFormatter.getAppSigningSha1(context) ?: "Unavailable" }
        val closeSetupDialog = {
            showDriveSetupDialog = false
            onDismissDriveSetupPrompt()
        }
        AlertDialog(
            onDismissRequest = closeSetupDialog,
            title = { Text("Google Drive Setup Guide") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (!driveSetupPromptReason.isNullOrBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = driveSetupPromptReason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }

                    Text(
                        text = "Option 1 (Recommended — No SHA-1 Needed): Desktop App OAuth",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "1. In Google Cloud Console, enable the Google Drive API and configure the OAuth consent screen (External, Testing → add your email) with scope drive.file.\n" +
                            "2. Under Credentials → Create OAuth client ID, pick Desktop app.\n" +
                            "3. Paste the Client ID & Client Secret below (stored encrypted locally via Android Keystore) and sign in via your browser:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = oauthClientDraft,
                        onValueChange = { oauthClientDraft = it },
                        singleLine = true,
                        label = { Text("Desktop OAuth Client ID") },
                        placeholder = { Text("xxxx.apps.googleusercontent.com") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = oauthSecretDraft,
                        onValueChange = { oauthSecretDraft = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = {
                            Text(
                                if (credentialsSummary.hasCustomOAuthClientSecret) {
                                    "Client Secret (saved: ${credentialsSummary.customOAuthSecretPreview})"
                                } else {
                                    "Desktop OAuth Client Secret"
                                }
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = {
                            onConnectWithCustomOAuth(oauthClientDraft, oauthSecretDraft)
                            oauthSecretDraft = ""
                            showDriveSetupDialog = false
                        },
                        enabled = oauthClientDraft.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Save & Sign In via Browser")
                    }

                    HorizontalDivider()

                    Text(
                        text = "Option 2 (Native Play Services): Android OAuth Client",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Create an Android OAuth 2.0 Client ID using these exact values. Changes can take a few minutes to propagate; if Play Services still reports UNREGISTERED_ON_API_CONSOLE, use Option 1 above.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "Package: ${context.packageName}",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = {
                                        clipboard.setText(AnnotatedString(context.packageName))
                                        onNotify("Package name copied.")
                                    },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy package", modifier = Modifier.size(16.dp))
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "SHA-1: $sha1",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(
                                    onClick = {
                                        clipboard.setText(AnnotatedString(sha1))
                                        onNotify("SHA-1 copied to clipboard.")
                                    },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy SHA-1", modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSaveCustomOAuth(oauthClientDraft, oauthSecretDraft)
                        oauthSecretDraft = ""
                        closeSetupDialog()
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                Row {
                    if (settings.customGoogleOAuthClientId.isNotBlank() || credentialsSummary.hasCustomOAuthClientSecret) {
                        TextButton(
                            onClick = {
                                oauthClientDraft = ""
                                oauthSecretDraft = ""
                                onSaveCustomOAuth("", "")
                            }
                        ) { Text("Clear", color = MaterialTheme.colorScheme.error) }
                    }
                    TextButton(onClick = closeSetupDialog) { Text("Close") }
                }
            }
        )
    }
}

@Composable
private fun QualityPresetItem(
    preset: AudioQualityPreset,
    selected: Boolean,
    onClick: () -> Unit
) {
    val mbPerMin = String.format(Locale.US, "%.2f MB/min", preset.estimatedMegabytesPerMinute)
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
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RadioButton(selected = selected, onClick = onClick)
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = preset.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Text(
                            text = preset.batteryImpactLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "${preset.specsLabel} · ~$mbPerMin",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = preset.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}

@Composable
private fun RatingDotsRow(
    label: String,
    rating: Int,
    maxRating: Int = 5
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.width(2.dp))
        for (i in 0 until maxRating) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(
                        if (i < rating) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant
                        }
                    )
            )
        }
        Spacer(modifier = Modifier.width(2.dp))
        Text(
            text = "$rating/$maxRating",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

