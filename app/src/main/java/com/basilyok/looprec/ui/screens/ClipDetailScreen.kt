package com.basilyok.looprec.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.ClickableText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Forward10
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Replay10
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Transcribe
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.basilyok.looprec.audio.ClipPlaybackController
import com.basilyok.looprec.model.KnownSpeakerProfile
import com.basilyok.looprec.model.SavedClip
import com.basilyok.looprec.model.SpeakerMetadata
import com.basilyok.looprec.model.TranscriptExportFormat
import com.basilyok.looprec.model.TranscriptSegment
import com.basilyok.looprec.model.TranscriptionStatus
import com.basilyok.looprec.util.FormattingUtils
import com.basilyok.looprec.util.TranscriptFormatter

private val SpeakerPalette = listOf(
    Color(0xFF10B981), // Emerald
    Color(0xFF38BDF8), // Sky
    Color(0xFFF59E0B), // Amber
    Color(0xFFA78BFA), // Violet
    Color(0xFFFB7185), // Rose
    Color(0xFF2DD4BF), // Teal
    Color(0xFF60A5FA), // Blue
    Color(0xFFF472B6)  // Pink
)

private fun colorForSpeaker(speakerId: String, orderedIds: List<String>): Color {
    val idx = orderedIds.indexOf(speakerId).takeIf { it >= 0 } ?: speakerId.hashCode()
    return SpeakerPalette[(idx and 0x7FFFFFFF) % SpeakerPalette.size]
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ClipDetailScreen(
    clip: SavedClip,
    playbackState: ClipPlaybackController.PlaybackState,
    knownSpeakers: List<KnownSpeakerProfile>,
    recentSpeakerNames: List<String>,
    voiceprintModelReady: Boolean,
    hasActiveApiKey: Boolean,
    isDownloadingAudio: Boolean,
    initialSeekMs: Long?,
    onBack: () -> Unit,
    onTogglePlay: (Long?) -> Unit,
    onSeekMs: (Long) -> Unit,
    onSeekDeltaMs: (Long) -> Unit,
    onSeekFraction: (Float) -> Unit,
    onChangeSpeed: (Float) -> Unit,
    onDownloadAudio: () -> Unit,
    onRemoveLocalAudio: () -> Unit,
    onRenameClip: (String) -> Unit,
    onDeleteLocalOnly: () -> Unit,
    onDeleteEverywhere: () -> Unit,
    onTranscribeNow: () -> Unit,
    onOpenSettings: () -> Unit,
    onShareAudio: () -> Unit,
    onShareTranscript: (TranscriptExportFormat) -> Unit,
    onExportTranscript: (TranscriptExportFormat) -> Unit,
    onRenameSpeaker: (speakerId: String, newName: String, enrollVoiceprint: Boolean) -> Unit,
    onReassignSegmentSpeaker: (segmentId: String, targetSpeakerId: String, newSpeakerName: String?) -> Unit,
    onEditSegmentText: (segmentId: String, newText: String) -> Unit,
    onAcceptSuggestion: (speakerId: String) -> Unit,
    onDismissSuggestion: (speakerId: String) -> Unit,
    onNotify: (String) -> Unit
) {
    val clipboardManager = LocalClipboardManager.current
    val isCurrentClip = playbackState.activeClipId == clip.id
    val isPlaying = isCurrentClip && playbackState.isPlaying
    val currentPosMs = if (isCurrentClip) playbackState.positionMs else (initialSeekMs ?: 0L)
    val totalDurMs = if (isCurrentClip && playbackState.durationMs > 0L) {
        playbackState.durationMs
    } else {
        clip.durationMs
    }
    val progress = if (totalDurMs > 0L) {
        (currentPosMs.toFloat() / totalDurMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    var showRenameClipDialog by remember { mutableStateOf(false) }
    var clipTitleDraft by remember(clip.displayName) { mutableStateOf(clip.displayName) }
    var showShareMenu by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var summaryExpanded by remember { mutableStateOf(true) }
    var selectedSpeakerFilter by remember { mutableStateOf<String?>(null) }

    var speakerDialogTarget by remember { mutableStateOf<Pair<SpeakerMetadata, TranscriptSegment?>?>(null) }
    var segmentTextEditTarget by remember { mutableStateOf<TranscriptSegment?>(null) }

    val transcript = clip.transcript
    val orderedSpeakerIds = remember(transcript) {
        transcript?.speakers?.keys?.toList().orEmpty().ifEmpty {
            transcript?.segments?.map { it.speakerId }?.distinct().orEmpty()
        }
    }
    val displayedSegments = remember(transcript, selectedSpeakerFilter) {
        val all = transcript?.segments.orEmpty()
        if (selectedSpeakerFilter == null) all else all.filter { it.speakerId == selectedSpeakerFilter }
    }

    val activeSegmentIndex = remember(displayedSegments, currentPosMs, isCurrentClip) {
        if (!isCurrentClip) -1
        else displayedSegments.indexOfFirst { seg ->
            currentPosMs in seg.startMs..maxOf(seg.endMs, seg.startMs + 250L)
        }
    }

    val listState = rememberLazyListState()
    LaunchedEffect(activeSegmentIndex, isPlaying) {
        if (isPlaying && activeSegmentIndex >= 0 && !listState.isScrollInProgress) {
            listState.animateScrollToItem((activeSegmentIndex + 1).coerceAtLeast(0))
        }
    }

    LaunchedEffect(initialSeekMs) {
        if (initialSeekMs != null && initialSeekMs > 0L && isCurrentClip) {
            onSeekMs(initialSeekMs)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                title = {
                    Column(
                        modifier = Modifier.clickable {
                            clipTitleDraft = clip.displayName
                            showRenameClipDialog = true
                        }
                    ) {
                        Text(
                            text = clip.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${FormattingUtils.formatTimestamp(clip.createdAtEpochMs)} · ${
                                FormattingUtils.formatClockDuration(totalDurMs)
                            }",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                },
                actions = {
                    Box {
                        IconButton(onClick = { showShareMenu = true }) {
                            Icon(imageVector = Icons.Outlined.Share, contentDescription = "Share or Export")
                        }
                        DropdownMenu(expanded = showShareMenu, onDismissRequest = { showShareMenu = false }) {
                            if (clip.hasLocalAudio) {
                                DropdownMenuItem(
                                    text = { Text("Share Audio (.m4a)") },
                                    onClick = {
                                        showShareMenu = false
                                        onShareAudio()
                                    }
                                )
                            }
                            if (transcript != null && transcript.segments.isNotEmpty()) {
                                HorizontalDivider()
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) },
                                    text = { Text("Copy Transcript") },
                                    onClick = {
                                        showShareMenu = false
                                        clipboardManager.setText(
                                            AnnotatedString(TranscriptFormatter.toPlainText(clip))
                                        )
                                        onNotify("Transcript copied to clipboard.")
                                    }
                                )
                                TranscriptExportFormat.entries.forEach { fmt ->
                                    DropdownMenuItem(
                                        text = { Text("Share ${fmt.label}") },
                                        onClick = {
                                            showShareMenu = false
                                            onShareTranscript(fmt)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Save ${fmt.label} to Files") },
                                        onClick = {
                                            showShareMenu = false
                                            onExportTranscript(fmt)
                                        }
                                    )
                                }
                            }
                        }
                    }

                    Box {
                        IconButton(onClick = { showMoreMenu = true }) {
                            Icon(imageVector = Icons.Outlined.MoreVert, contentDescription = "More options")
                        }
                        DropdownMenu(expanded = showMoreMenu, onDismissRequest = { showMoreMenu = false }) {
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Outlined.Edit, null) },
                                text = { Text("Rename Clip") },
                                onClick = {
                                    showMoreMenu = false
                                    clipTitleDraft = clip.displayName
                                    showRenameClipDialog = true
                                }
                            )
                            DropdownMenuItem(
                                leadingIcon = { Icon(Icons.Outlined.Refresh, null) },
                                text = {
                                    Text(if (transcript == null) "Transcribe" else "Re-transcribe")
                                },
                                onClick = {
                                    showMoreMenu = false
                                    onTranscribeNow()
                                }
                            )
                            if (clip.hasLocalAudio && clip.isCloudBackedUp) {
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Outlined.CloudOff, null) },
                                    text = { Text("Remove download (keep in cloud)") },
                                    onClick = {
                                        showMoreMenu = false
                                        onRemoveLocalAudio()
                                    }
                                )
                            } else if (clip.isRemoteOnly) {
                                DropdownMenuItem(
                                    leadingIcon = { Icon(Icons.Outlined.CloudDownload, null) },
                                    text = { Text("Download audio") },
                                    onClick = {
                                        showMoreMenu = false
                                        onDownloadAudio()
                                    }
                                )
                            }
                            HorizontalDivider()
                            DropdownMenuItem(
                                leadingIcon = {
                                    Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error)
                                },
                                text = { Text("Delete Clip", color = MaterialTheme.colorScheme.error) },
                                onClick = {
                                    showMoreMenu = false
                                    showDeleteDialog = true
                                }
                            )
                        }
                    }
                }
            )
        },
        bottomBar = {
            Surface(
                tonalElevation = 3.dp,
                shadowElevation = 6.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp)
                ) {
                    Slider(
                        value = progress,
                        onValueChange = { frac ->
                            if (clip.hasLocalAudio) onSeekFraction(frac)
                        },
                        enabled = clip.hasLocalAudio,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = FormattingUtils.formatClockDuration(currentPosMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = FormattingUtils.formatClockDuration(totalDurMs),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Speed cycle pill
                        val speedLabel = if (playbackState.playbackSpeed % 1f == 0f) {
                            "${playbackState.playbackSpeed.toInt()}x"
                        } else {
                            "${playbackState.playbackSpeed}x"
                        }
                        TextButton(
                            onClick = {
                                val options = ClipPlaybackController.SPEED_OPTIONS
                                val currIdx = options.indexOfFirst { it == playbackState.playbackSpeed }
                                val next = options[(currIdx + 1) % options.size]
                                onChangeSpeed(next)
                            }
                        ) {
                            Text(speedLabel, fontWeight = FontWeight.Bold)
                        }

                        IconButton(
                            onClick = { onSeekDeltaMs(-10_000L) },
                            enabled = clip.hasLocalAudio
                        ) {
                            Icon(Icons.Outlined.Replay10, contentDescription = "Back 10 seconds")
                        }

                        FilledIconButton(
                            onClick = {
                                if (clip.hasLocalAudio) {
                                    onTogglePlay(initialSeekMs)
                                } else {
                                    onDownloadAudio()
                                }
                            },
                            modifier = Modifier.size(54.dp)
                        ) {
                            when {
                                isDownloadingAudio -> CircularProgressIndicator(
                                    modifier = Modifier.size(22.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                !clip.hasLocalAudio -> Icon(
                                    Icons.Outlined.CloudDownload,
                                    contentDescription = "Download to play"
                                )
                                isPlaying -> Icon(Icons.Outlined.Pause, contentDescription = "Pause")
                                else -> Icon(Icons.Outlined.PlayArrow, contentDescription = "Play")
                            }
                        }

                        IconButton(
                            onClick = { onSeekDeltaMs(10_000L) },
                            enabled = clip.hasLocalAudio
                        ) {
                            Icon(Icons.Outlined.Forward10, contentDescription = "Forward 10 seconds")
                        }

                        // Cloud status indicator
                        val syncTint = if (clip.isCloudBackedUp) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Icon(
                            imageVector = if (clip.isCloudBackedUp) {
                                Icons.Outlined.CloudDone
                            } else {
                                Icons.Outlined.CloudOff
                            },
                            contentDescription = clip.syncState.name,
                            tint = syncTint,
                            modifier = Modifier
                                .padding(horizontal = 12.dp)
                                .size(20.dp)
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Header card: summary, speakers, and suggestions
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Remote-only banner
                    if (clip.isRemoteOnly) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.secondaryContainer
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Audio stored in cloud. Tap Play or Download to listen offline.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    onClick = onDownloadAudio,
                                    enabled = !isDownloadingAudio
                                ) {
                                    Text(if (isDownloadingAudio) "Downloading…" else "Download")
                                }
                            }
                        }
                    }

                    // Collapsible AI Summary card
                    if (transcript != null && transcript.summaryBullets.isNotEmpty()) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { summaryExpanded = !summaryExpanded },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Outlined.AutoAwesome,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "AI Summary",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    Icon(
                                        imageVector = if (summaryExpanded) {
                                            Icons.Outlined.ExpandLess
                                        } else {
                                            Icons.Outlined.ExpandMore
                                        },
                                        contentDescription = "Toggle summary"
                                    )
                                }
                                AnimatedVisibility(visible = summaryExpanded) {
                                    Column(
                                        modifier = Modifier.padding(top = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        transcript.summaryBullets.forEach { bullet ->
                                            Text(
                                                text = "• ${bullet.trim()}",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Borderline voiceprint suggestions ("Is Speaker 2 Alex?")
                    val suggestions = transcript?.speakers?.values
                        ?.filter { it.suggestion != null }
                        .orEmpty()
                    suggestions.forEach { meta ->
                        val sugg = meta.suggestion ?: return@forEach
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.6f)
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.RecordVoiceOver,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Is ${meta.displayName} ${sugg.suggestedName}?",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                                IconButton(onClick = { onAcceptSuggestion(meta.speakerId) }) {
                                    Icon(
                                        Icons.Outlined.Check,
                                        contentDescription = "Confirm speaker",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                IconButton(onClick = { onDismissSuggestion(meta.speakerId) }) {
                                    Icon(Icons.Outlined.Close, contentDescription = "Dismiss")
                                }
                            }
                        }
                    }

                    // Speaker filter & rename chips
                    if (transcript != null && orderedSpeakerIds.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            FilterChip(
                                selected = selectedSpeakerFilter == null,
                                onClick = { selectedSpeakerFilter = null },
                                label = { Text("All (${transcript.segments.size})") }
                            )
                            orderedSpeakerIds.forEach { spkId ->
                                val meta = transcript.speakers[spkId]
                                    ?: SpeakerMetadata(spkId, transcript.speakerDisplayName(spkId))
                                val dotColor = colorForSpeaker(spkId, orderedSpeakerIds)
                                FilterChip(
                                    selected = selectedSpeakerFilter == spkId,
                                    onClick = {
                                        selectedSpeakerFilter = if (selectedSpeakerFilter == spkId) null else spkId
                                    },
                                    leadingIcon = {
                                        Box(
                                            modifier = Modifier
                                                .size(10.dp)
                                                .clip(CircleShape)
                                                .background(dotColor)
                                        )
                                    },
                                    label = { Text(meta.displayName) }
                                )
                            }
                        }
                    }
                }
            }

            // Transcript state handling
            when {
                clip.transcriptionStatus == TranscriptionStatus.IN_PROGRESS ||
                    clip.transcriptionStatus == TranscriptionStatus.PENDING -> {
                    item {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(32.dp))
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = if (clip.transcriptionStatus == TranscriptionStatus.PENDING) {
                                        "Queued for transcription…"
                                    } else {
                                        "Transcribing & labeling speakers…"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Runs safely in the background via WorkManager without affecting loop recording.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }
                transcript == null || transcript.segments.isEmpty() -> {
                    item {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Transcribe,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(40.dp)
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = if (clip.transcriptionStatus == TranscriptionStatus.FAILED) {
                                        "Transcription Failed"
                                    } else {
                                        "No Transcript Yet"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = clip.transcriptionError
                                        ?: if (hasActiveApiKey) {
                                            "Generate an accurate transcript with speaker labels and an AI summary."
                                        } else {
                                            "Add a Deepgram, AssemblyAI, OpenAI, or Gemini API key in Settings to transcribe recordings."
                                        },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                                Spacer(modifier = Modifier.height(14.dp))
                                if (hasActiveApiKey) {
                                    Button(onClick = onTranscribeNow) {
                                        Text(
                                            if (clip.transcriptionStatus == TranscriptionStatus.FAILED) {
                                                "Retry Transcription"
                                            } else {
                                                "Transcribe Now"
                                            }
                                        )
                                    }
                                } else {
                                    Button(onClick = onOpenSettings) {
                                        Text("Configure API Key")
                                    }
                                }
                            }
                        }
                    }
                }
                else -> {
                    itemsIndexed(
                        items = displayedSegments,
                        key = { _, seg -> seg.id }
                    ) { idx, seg ->
                        val isActiveTurn = idx == activeSegmentIndex
                        val spkMeta = transcript.speakers[seg.speakerId]
                            ?: SpeakerMetadata(seg.speakerId, transcript.speakerDisplayName(seg.speakerId))
                        val spkColor = colorForSpeaker(seg.speakerId, orderedSpeakerIds)

                        TranscriptTurnCard(
                            segment = seg,
                            speakerMeta = spkMeta,
                            speakerColor = spkColor,
                            isActiveTurn = isActiveTurn,
                            positionMs = currentPosMs,
                            isPlaybackActive = isCurrentClip,
                            onTapSpeaker = { speakerDialogTarget = spkMeta to seg },
                            onTapTimestamp = {
                                if (clip.hasLocalAudio) onSeekMs(seg.startMs) else onDownloadAudio()
                            },
                            onTapWord = { wordStartMs ->
                                if (clip.hasLocalAudio) onSeekMs(wordStartMs) else onDownloadAudio()
                            },
                            onEditText = { segmentTextEditTarget = seg }
                        )
                    }
                }
            }
        }
    }

    // Rename clip dialog
    if (showRenameClipDialog) {
        AlertDialog(
            onDismissRequest = { showRenameClipDialog = false },
            title = { Text("Rename Recording") },
            text = {
                OutlinedTextField(
                    value = clipTitleDraft,
                    onValueChange = { clipTitleDraft = it },
                    singleLine = true,
                    label = { Text("Title") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRenameClip(clipTitleDraft)
                        showRenameClipDialog = false
                    },
                    enabled = clipTitleDraft.isNotBlank()
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameClipDialog = false }) { Text("Cancel") }
            }
        )
    }

    // Speaker rename + remember voiceprint + reassign single turn dialog
    val spkTarget = speakerDialogTarget
    if (spkTarget != null && transcript != null) {
        SpeakerActionDialog(
            speakerMeta = spkTarget.first,
            segment = spkTarget.second,
            allSpeakers = transcript.speakers.values.toList(),
            knownSpeakers = knownSpeakers,
            recentNames = recentSpeakerNames,
            voiceprintModelReady = voiceprintModelReady && clip.hasLocalAudio,
            onDismiss = { speakerDialogTarget = null },
            onRenameAll = { newName, rememberVoice ->
                onRenameSpeaker(spkTarget.first.speakerId, newName, rememberVoice)
                speakerDialogTarget = null
            },
            onReassignTurn = { targetSpkId, newName ->
                val seg = spkTarget.second ?: return@SpeakerActionDialog
                onReassignSegmentSpeaker(seg.id, targetSpkId, newName)
                speakerDialogTarget = null
            }
        )
    }

    // Inline segment text typo editor
    val editSeg = segmentTextEditTarget
    if (editSeg != null) {
        var textDraft by remember(editSeg.id) { mutableStateOf(editSeg.text) }
        AlertDialog(
            onDismissRequest = { segmentTextEditTarget = null },
            title = { Text("Edit Transcript Line") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = textDraft,
                        onValueChange = { textDraft = it },
                        minLines = 3,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "Edited lines use turn-level playback highlight.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onEditSegmentText(editSeg.id, textDraft)
                        segmentTextEditTarget = null
                    },
                    enabled = textDraft.isNotBlank()
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { segmentTextEditTarget = null }) { Text("Cancel") }
            }
        )
    }

    // Ask-on-delete dialog
    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("Delete Recording?") },
            text = {
                Text(
                    if (clip.isCloudBackedUp) {
                        "Choose whether to remove \"${clip.displayName}\" only from this phone (keeping the cloud backup safe) or delete it everywhere (moves Drive folder to Trash)."
                    } else {
                        "Permanently delete \"${clip.displayName}\" from this device?"
                    }
                )
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    if (clip.isCloudBackedUp && clip.hasLocalAudio) {
                        TextButton(
                            onClick = {
                                showDeleteDialog = false
                                onDeleteLocalOnly()
                            }
                        ) { Text("This device only") }
                    }
                    TextButton(
                        onClick = {
                            showDeleteDialog = false
                            if (clip.isCloudBackedUp) onDeleteEverywhere() else onDeleteLocalOnly()
                            onBack()
                        }
                    ) {
                        Text(
                            if (clip.isCloudBackedUp) "Delete everywhere" else "Delete",
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Suppress("DEPRECATION")
@Composable
private fun TranscriptTurnCard(
    segment: TranscriptSegment,
    speakerMeta: SpeakerMetadata,
    speakerColor: Color,
    isActiveTurn: Boolean,
    positionMs: Long,
    isPlaybackActive: Boolean,
    onTapSpeaker: () -> Unit,
    onTapTimestamp: () -> Unit,
    onTapWord: (Long) -> Unit,
    onEditText: () -> Unit
) {
    val highlightBg = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
    val activeWordColor = MaterialTheme.colorScheme.onPrimary
    val activeWordBg = MaterialTheme.colorScheme.primary
    val baseTextColor = MaterialTheme.colorScheme.onSurface

    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isActiveTurn) highlightBg else MaterialTheme.colorScheme.surface
        ),
        border = if (isActiveTurn) BorderStroke(1.dp, speakerColor.copy(alpha = 0.65f)) else null,
        elevation = CardDefaults.cardElevation(defaultElevation = if (isActiveTurn) 2.dp else 0.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = speakerColor.copy(alpha = 0.16f),
                        modifier = Modifier.clickable(onClick = onTapSpeaker)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(speakerColor)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = speakerMeta.displayName,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = speakerColor
                            )
                            if (speakerMeta.isAutoMatched) {
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(
                                    imageVector = Icons.Outlined.RecordVoiceOver,
                                    contentDescription = "Voiceprint matched",
                                    tint = speakerColor,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = FormattingUtils.formatClockDuration(segment.startMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clickable(onClick = onTapTimestamp)
                    )
                }

                IconButton(
                    onClick = onEditText,
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = "Edit text",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            if (segment.words.isNotEmpty()) {
                val annotated = remember(segment.words, positionMs, isPlaybackActive, isActiveTurn) {
                    buildAnnotatedString {
                        segment.words.forEachIndexed { idx, w ->
                            val start = length
                            append(w.text)
                            val end = length
                            val isCurrentWord = isPlaybackActive &&
                                positionMs >= w.startMs &&
                                positionMs < maxOf(w.endMs, w.startMs + 120L)
                            if (isCurrentWord) {
                                addStyle(
                                    SpanStyle(
                                        background = activeWordBg,
                                        color = activeWordColor,
                                        fontWeight = FontWeight.SemiBold
                                    ),
                                    start,
                                    end
                                )
                            } else {
                                addStyle(SpanStyle(color = baseTextColor), start, end)
                            }
                            addStringAnnotation(tag = "WORD_MS", annotation = w.startMs.toString(), start, end)
                            if (idx < segment.words.lastIndex) append(" ")
                        }
                    }
                }
                ClickableText(
                    text = annotated,
                    style = MaterialTheme.typography.bodyMedium,
                    onClick = { offset ->
                        val ann = annotated.getStringAnnotations("WORD_MS", offset, offset).firstOrNull()
                        val targetMs = ann?.item?.toLongOrNull() ?: segment.startMs
                        onTapWord(targetMs)
                    }
                )
            } else {
                Text(
                    text = segment.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = baseTextColor,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onTapTimestamp)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeakerActionDialog(
    speakerMeta: SpeakerMetadata,
    segment: TranscriptSegment?,
    allSpeakers: List<SpeakerMetadata>,
    knownSpeakers: List<KnownSpeakerProfile>,
    recentNames: List<String>,
    voiceprintModelReady: Boolean,
    onDismiss: () -> Unit,
    onRenameAll: (newName: String, rememberVoice: Boolean) -> Unit,
    onReassignTurn: (targetSpeakerId: String, newSpeakerName: String?) -> Unit
) {
    var nameDraft by remember(speakerMeta.speakerId) { mutableStateOf(speakerMeta.displayName) }
    var rememberVoice by remember { mutableStateOf(voiceprintModelReady) }
    val suggestions = remember(knownSpeakers, recentNames) {
        (knownSpeakers.map { it.name } + recentNames)
            .distinctBy { it.lowercase() }
            .take(8)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Speaker: ${speakerMeta.displayName}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Rename across entire clip",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                OutlinedTextField(
                    value = nameDraft,
                    onValueChange = { nameDraft = it },
                    singleLine = true,
                    label = { Text("Speaker name") },
                    modifier = Modifier.fillMaxWidth()
                )
                if (suggestions.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        suggestions.forEach { suggestion ->
                            FilterChip(
                                selected = nameDraft.equals(suggestion, ignoreCase = true),
                                onClick = { nameDraft = suggestion },
                                label = { Text(suggestion) }
                            )
                        }
                    }
                }
                if (voiceprintModelReady) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { rememberVoice = !rememberVoice }
                    ) {
                        Checkbox(checked = rememberVoice, onCheckedChange = { rememberVoice = it })
                        Text(
                            text = "Remember ${nameDraft.ifBlank { "this speaker" }}'s voice for future clips",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                if (segment != null) {
                    HorizontalDivider()
                    Text(
                        text = "Or reassign only this turn",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        allSpeakers
                            .filterNot { it.speakerId == speakerMeta.speakerId }
                            .forEach { other ->
                                OutlinedButton(
                                    onClick = { onReassignTurn(other.speakerId, null) },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                ) {
                                    Text(other.displayName, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        OutlinedButton(
                            onClick = {
                                val nextNum = allSpeakers.size + 1
                                onReassignTurn("spk_custom_${System.currentTimeMillis() % 10000}", "Speaker $nextNum")
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text("+ New Speaker", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onRenameAll(nameDraft, rememberVoice && voiceprintModelReady) },
                enabled = nameDraft.isNotBlank()
            ) {
                Text("Rename All")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
