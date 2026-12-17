package com.basilyok.looprec.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.basilyok.looprec.model.SavedClip
import com.basilyok.looprec.util.FormattingUtils

@Composable
fun SavedClipsScreen(
    clips: List<SavedClip>,
    playbackState: ClipPlaybackController.PlaybackState,
    onTogglePlay: (SavedClip) -> Unit,
    onSeek: (Float) -> Unit,
    onShare: (SavedClip) -> Unit,
    onSaveToDevice: (SavedClip) -> Unit,
    onRename: (SavedClip, String) -> Unit,
    onDelete: (SavedClip) -> Unit,
    modifier: Modifier = Modifier
) {
    var clipPendingRename by remember { mutableStateOf<SavedClip?>(null) }
    var renameText by remember { mutableStateOf("") }
    var clipPendingDelete by remember { mutableStateOf<SavedClip?>(null) }

    if (clips.isEmpty()) {
        Box(
            modifier = modifier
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
                    text = "Tap \"Save Last …\" while loop recording (or from the notification shade) to export the rolling audio buffer here as an M4A clip.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )
            }
        }
    } else {
        val totalBytes = remember(clips) { clips.sumOf { it.sizeBytes } }

        LazyColumn(
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${clips.size} saved ${if (clips.size == 1) "loop" else "loops"}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Total: ${FormattingUtils.formatByteSize(totalBytes)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            items(items = clips, key = { it.id }) { clip ->
                val isCurrentClip = playbackState.activeClipId == clip.id
                val isPlaying = isCurrentClip && playbackState.isPlaying

                SavedClipCard(
                    clip = clip,
                    isActive = isCurrentClip,
                    isPlaying = isPlaying,
                    positionMs = if (isCurrentClip) playbackState.positionMs else 0L,
                    durationMs = if (isCurrentClip && playbackState.durationMs > 0L) {
                        playbackState.durationMs
                    } else {
                        clip.durationMs
                    },
                    progress = if (isCurrentClip) playbackState.progress else 0f,
                    onTogglePlay = { onTogglePlay(clip) },
                    onSeek = onSeek,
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

    val renameTarget = clipPendingRename
    if (renameTarget != null) {
        AlertDialog(
            onDismissRequest = { clipPendingRename = null },
            title = { Text("Rename Saved Loop") },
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
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { clipPendingRename = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    val deleteTarget = clipPendingDelete
    if (deleteTarget != null) {
        AlertDialog(
            onDismissRequest = { clipPendingDelete = null },
            title = { Text("Delete Saved Loop?") },
            text = {
                Text("Permanently remove \"${deleteTarget.displayName}\" from saved recordings?")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDelete(deleteTarget)
                        clipPendingDelete = null
                    }
                ) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { clipPendingDelete = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun SavedClipCard(
    clip: SavedClip,
    isActive: Boolean,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    progress: Float,
    onTogglePlay: () -> Unit,
    onSeek: (Float) -> Unit,
    onShare: () -> Unit,
    onSaveToDevice: () -> Unit,
    onRequestRename: () -> Unit,
    onRequestDelete: () -> Unit
) {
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
        modifier = Modifier.fillMaxWidth()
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
                    Icon(
                        imageVector = if (isPlaying) Icons.Outlined.Pause else Icons.Outlined.PlayArrow,
                        contentDescription = if (isPlaying) "Pause" else "Play"
                    )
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

            if (isActive) {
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

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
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
