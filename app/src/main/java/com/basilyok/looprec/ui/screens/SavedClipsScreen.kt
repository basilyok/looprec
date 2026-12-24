package com.basilyok.looprec.ui.screens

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.basilyok.looprec.audio.ClipPlaybackController
import com.basilyok.looprec.model.ClipSearchHit
import com.basilyok.looprec.model.SavedClip
import com.basilyok.looprec.model.SyncState
import com.basilyok.looprec.model.TranscriptionStatus
import com.basilyok.looprec.sync.SyncUiStatus
import com.basilyok.looprec.util.FormattingUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SavedClipsScreen(
    searchHits: List<ClipSearchHit>,
    totalClipCount: Int,
    searchQuery: String,
    playbackState: ClipPlaybackController.PlaybackState,
    syncStatus: SyncUiStatus,
    syncEnabled: Boolean,
    downloadingClipIds: Set<String>,
    onSearchQueryChange: (String) -> Unit,
    onPullSync: () -> Unit,
    onReconnectDrive: () -> Unit,
    onOpenClip: (SavedClip, Long?) -> Unit,
    onTogglePlay: (SavedClip) -> Unit,
    onSeek: (Float) -> Unit,
    onDownloadAudio: (SavedClip) -> Unit,
    onRemoveLocalAudio: (SavedClip) -> Unit,
    onShare: (SavedClip) -> Unit,
    onSaveToDevice: (SavedClip) -> Unit,
    onRename: (SavedClip, String) -> Unit,
    onDeleteLocalOnly: (SavedClip) -> Unit,
    onDeleteEverywhere: (SavedClip) -> Unit,
    modifier: Modifier = Modifier
) {
    var clipPendingRename by remember { mutableStateOf<SavedClip?>(null) }
    var renameText by remember { mutableStateOf("") }
    var clipPendingDelete by remember { mutableStateOf<SavedClip?>(null) }

    Column(modifier = modifier.fillMaxSize()) {
        // Full-text search across titles, summaries, speaker names, and transcripts
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            placeholder = { Text("Search clips, transcripts, or speakers") },
            leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { onSearchQueryChange("") }) {
                        Icon(Icons.Outlined.Close, contentDescription = "Clear search")
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        )

        if (syncStatus.authExpired) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Google Drive access expired.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onReconnectDrive) {
                        Text("Reconnect")
                    }
                }
            }
        } else if (!syncStatus.lastError.isNullOrBlank() && syncEnabled) {
            Text(
                text = syncStatus.lastError,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp)
            )
        }

        PullToRefreshBox(
            isRefreshing = syncStatus.isSyncing,
            onRefresh = onPullSync,
            modifier = Modifier.fillMaxSize()
        ) {
            if (totalClipCount == 0) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Outlined.AudioFile,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                            modifier = Modifier.size(56.dp)
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = "No Saved Loops Yet",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Tap \"Save Last …\" while recording (or pull down to restore from Google Drive / backup folder).",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else if (searchHits.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No recordings match \"$searchQuery\".",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                val localBytes = remember(searchHits) {
                    searchHits.filter { it.clip.hasLocalAudio }.sumOf { it.clip.sizeBytes }
                }

                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${searchHits.size} ${if (searchHits.size == 1) "clip" else "clips"}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "On device: ${FormattingUtils.formatByteSize(localBytes)}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    items(items = searchHits, key = { it.clip.id }) { hit ->
                        val clip = hit.clip
                        val isCurrentClip = playbackState.activeClipId == clip.id
                        val isPlaying = isCurrentClip && playbackState.isPlaying

                        SavedClipCard(
                            hit = hit,
                            isActive = isCurrentClip,
                            isPlaying = isPlaying,
                            isDownloading = clip.id in downloadingClipIds,
                            positionMs = if (isCurrentClip) playbackState.positionMs else 0L,
                            durationMs = if (isCurrentClip && playbackState.durationMs > 0L) {
                                playbackState.durationMs
                            } else {
                                clip.durationMs
                            },
                            progress = if (isCurrentClip) playbackState.progress else 0f,
                            onOpenDetail = { onOpenClip(clip, hit.matchedTimestampMs) },
                            onTogglePlay = {
                                if (clip.hasLocalAudio) onTogglePlay(clip) else onDownloadAudio(clip)
                            },
                            onSeek = onSeek,
                            onRemoveLocalAudio = { onRemoveLocalAudio(clip) },
                            onShare = { onShare(clip) },
                            onSaveToDevice = { onSaveToDevice(clip) },
                            onRequestRename = {
                                clipPendingRename = clip
                                renameText = clip.displayName
                            },
                            onRequestDelete = {
                                clipPendingDelete = clip
                            }
                        )
                    }
                }
            }
        }
    }

    val renameTarget = clipPendingRename
    if (renameTarget != null) {
        AlertDialog(
            onDismissRequest = { clipPendingRename = null },
            title = { Text("Rename Recording") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    label = { Text("Title") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRename(renameTarget, renameText)
                        clipPendingRename = null
                    },
                    enabled = renameText.isNotBlank()
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { clipPendingRename = null }) { Text("Cancel") }
            }
        )
    }

    val deleteTarget = clipPendingDelete
    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { clipPendingDelete = null },
            title = { Text("Delete Recording?") },
            text = {
                Text(
                    if (deleteTarget.isCloudBackedUp) {
                        "Delete \"${deleteTarget.displayName}\" only from this device (cloud copy stays restorable) or delete everywhere (moves Drive folder to Trash)?"
                    } else {
                        "Permanently remove \"${deleteTarget.displayName}\" from saved recordings?"
                    }
                )
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End) {
                    if (deleteTarget.isCloudBackedUp && deleteTarget.hasLocalAudio) {
                        TextButton(
                            onClick = {
                                onDeleteLocalOnly(deleteTarget)
                                clipPendingDelete = null
                            }
                        ) {
                            Text("This device only")
                        }
                    }
                    TextButton(
                        onClick = {
                            if (deleteTarget.isCloudBackedUp) {
                                onDeleteEverywhere(deleteTarget)
                            } else {
                                onDeleteLocalOnly(deleteTarget)
                            }
                            clipPendingDelete = null
                        }
                    ) {
                        Text(
                            if (deleteTarget.isCloudBackedUp) "Delete everywhere" else "Delete",
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { clipPendingDelete = null }) { Text("Cancel") }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SavedClipCard(
    hit: ClipSearchHit,
    isActive: Boolean,
    isPlaying: Boolean,
    isDownloading: Boolean,
    positionMs: Long,
    durationMs: Long,
    progress: Float,
    onOpenDetail: () -> Unit,
    onTogglePlay: () -> Unit,
    onSeek: (Float) -> Unit,
    onRemoveLocalAudio: () -> Unit,
    onShare: () -> Unit,
    onSaveToDevice: () -> Unit,
    onRequestRename: () -> Unit,
    onRequestDelete: () -> Unit
) {
    val clip = hit.clip
    val channelLabel = if (clip.channelCount == 2) "Stereo" else "Mono"
    val khzLabel = if (clip.sampleRateHz % 1_000 == 0) {
        "${clip.sampleRateHz / 1_000} kHz"
    } else {
        "${clip.sampleRateHz / 1_000.0} kHz"
    }
    val kbpsLabel = "${clip.bitRateBps / 1_000} kbps"

    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isActive) {
                MaterialTheme.colorScheme.surfaceVariant
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDetail)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                FilledIconButton(
                    onClick = onTogglePlay,
                    modifier = Modifier.size(44.dp)
                ) {
                    when {
                        isDownloading -> CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        !clip.hasLocalAudio -> Icon(
                            imageVector = Icons.Outlined.CloudDownload,
                            contentDescription = "Download audio"
                        )
                        isPlaying -> Icon(
                            imageVector = Icons.Outlined.Pause,
                            contentDescription = "Pause"
                        )
                        else -> Icon(
                            imageVector = Icons.Outlined.PlayArrow,
                            contentDescription = "Play"
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = clip.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = FormattingUtils.formatTimestamp(clip.createdAtEpochMs),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "${FormattingUtils.formatClockDuration(durationMs)} · ${
                            FormattingUtils.formatByteSize(clip.sizeBytes)
                        } · $khzLabel $channelLabel $kbpsLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Status pills: sync state + speaker/transcript badge
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                when (clip.syncState) {
                    SyncState.SYNCED -> MiniBadge(Icons.Outlined.CloudDone, "Synced")
                    SyncState.REMOTE_ONLY -> MiniBadge(Icons.Outlined.Cloud, "Cloud")
                    SyncState.SYNCING -> MiniBadge(Icons.Outlined.CloudSync, "Syncing")
                    SyncState.ERROR -> MiniBadge(Icons.Outlined.ErrorOutline, "Sync err")
                    SyncState.LOCAL_ONLY -> MiniBadge(Icons.Outlined.CloudOff, "Local")
                }

                when (clip.transcriptionStatus) {
                    TranscriptionStatus.IN_PROGRESS, TranscriptionStatus.PENDING ->
                        MiniBadge(Icons.Outlined.RecordVoiceOver, "Transcribing…")
                    TranscriptionStatus.FAILED ->
                        MiniBadge(Icons.Outlined.ErrorOutline, "Transcript err")
                    TranscriptionStatus.COMPLETED -> {
                        val spkCount = clip.speakerNames.size
                        if (spkCount > 0) {
                            MiniBadge(
                                Icons.Outlined.RecordVoiceOver,
                                "$spkCount ${if (spkCount == 1) "speaker" else "speakers"}"
                            )
                        }
                    }
                    TranscriptionStatus.NONE -> Unit
                }
            }

            val snippet = hit.snippet ?: clip.transcript?.summaryBullets?.firstOrNull()
            if (!snippet.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                val prefix = hit.matchedTimestampMs?.let {
                    "[${FormattingUtils.formatClockDuration(it)}] "
                }.orEmpty()
                Text(
                    text = "$prefix$snippet",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (isActive && clip.hasLocalAudio) {
                Spacer(modifier = Modifier.height(8.dp))
                Slider(
                    value = progress,
                    onValueChange = onSeek,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = FormattingUtils.formatClockDuration(positionMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = FormattingUtils.formatClockDuration(durationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                if (clip.hasLocalAudio && clip.isCloudBackedUp) {
                    IconButton(onClick = onRemoveLocalAudio) {
                        Icon(
                            imageVector = Icons.Outlined.CloudOff,
                            contentDescription = "Remove download (keep in cloud)"
                        )
                    }
                }
                if (clip.hasLocalAudio) {
                    IconButton(onClick = onShare) {
                        Icon(
                            imageVector = Icons.Outlined.Share,
                            contentDescription = "Share clip"
                        )
                    }
                    IconButton(onClick = onSaveToDevice) {
                        Icon(
                            imageVector = Icons.Outlined.Download,
                            contentDescription = "Save to device files"
                        )
                    }
                }
                IconButton(onClick = onRequestRename) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = "Rename clip"
                    )
                }
                IconButton(onClick = onRequestDelete) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = "Delete clip",
                        tint = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniBadge(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(12.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
