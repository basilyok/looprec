package com.basilyok.looprec.ui.screens

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Loop
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.RadioButtonChecked
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.basilyok.looprec.model.LoopSettings
import com.basilyok.looprec.service.RecorderRuntimeState
import com.basilyok.looprec.util.FormattingUtils

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RecorderScreen(
    snapshot: RecorderRuntimeState.Snapshot,
    settings: LoopSettings,
    hasMicPermission: Boolean,
    onRequestPermissionsAndStart: () -> Unit,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit,
    onSaveLoop: () -> Unit,
    onSaveAndContinue: () -> Unit,
    onFinishClip: () -> Unit,
    onDiscardClip: () -> Unit,
    onClearBuffer: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier
) {
    val targetSeconds = settings.clampedLoopSeconds
    val targetWindowShort = FormattingUtils.formatLoopWindowShort(targetSeconds)
    val bufferedClock = FormattingUtils.formatClockDuration(snapshot.bufferedDurationMs)
    val targetClock = FormattingUtils.formatClockSeconds(targetSeconds.toLong())
    val isExtended = snapshot.isRecording && snapshot.isExtendedCapture
    val extendedClock = FormattingUtils.formatClockDuration(snapshot.extendedClipDurationMs)
    val preRollClock = FormattingUtils.formatClockDuration(snapshot.extendedPreRollMs)
    var showDiscardDialog by remember { mutableStateOf(false) }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text("Discard clip?") },
            text = { Text("The extended clip ($extendedClock) will not be saved. Loop recording continues.") },
            confirmButton = {
                TextButton(onClick = {
                    showDiscardDialog = false
                    onDiscardClip()
                }) { Text("Discard") }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }) { Text("Keep Recording") }
            }
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Power & offline privacy status badges
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatusBadge(
                icon = Icons.Outlined.BatterySaver,
                label = if (settings.ecoCoalescedReads) {
                    "Eco DSP · 500ms Coalesced"
                } else {
                    "Hardware AAC-LC"
                }
            )
            StatusBadge(
                icon = Icons.Outlined.Shield,
                label = if (settings.hasCloudFeaturesEnabled) {
                    "Local Loop · Cloud Sync"
                } else {
                    "100% Offline"
                }
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        if (snapshot.lastErrorMessage != null) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = snapshot.lastErrorMessage,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismissError) {
                        Text("Dismiss")
                    }
                }
            }
        }

        // Circular rolling buffer gauge (1 Hz static updates — zero continuous 60fps GPU drain)
        RollingLoopDial(
            isRecording = snapshot.isRecording,
            isLoopFull = snapshot.isLoopFull,
            fillFraction = if (snapshot.isRecording) snapshot.fillFraction else 0f,
            bufferedClock = bufferedClock,
            targetClock = targetClock,
            bufferedBytes = snapshot.bufferedBytes,
            isExtended = isExtended,
            extendedClock = extendedClock,
            preRollClock = preRollClock
        )

        Spacer(modifier = Modifier.height(16.dp))

        // Quick configuration chips (tap to customize in Settings)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AssistChip(
                onClick = onOpenSettings,
                label = { Text("Loop: $targetWindowShort") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Loop,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                }
            )
            AssistChip(
                onClick = onOpenSettings,
                label = { Text(settings.qualityPreset.specsLabel) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                }
            )
        }

        if (settings.showLiveLevelMeter && snapshot.isRecording) {
            Spacer(modifier = Modifier.height(14.dp))
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.GraphicEq,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Mic Level",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    LinearProgressIndicator(
                        progress = { snapshot.normalizedInputLevel },
                        modifier = Modifier
                            .weight(1f)
                            .height(6.dp),
                        strokeCap = StrokeCap.Round
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        if (!hasMicPermission && !snapshot.isRecording) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Microphone Access Required",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "LoopRec keeps only the last $targetWindowShort in a local circular buffer and automatically overwrites older audio.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer
                    )
                }
            }
        }

        // Primary controls
        if (!snapshot.isRecording) {
            Button(
                onClick = {
                    if (hasMicPermission) onStartRecording() else onRequestPermissionsAndStart()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp),
                shape = RoundedCornerShape(29.dp)
            ) {
                Icon(imageVector = Icons.Outlined.Mic, contentDescription = null)
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "Start Loop Recording",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
        } else {
            val canSave = !snapshot.isSaving && snapshot.bufferedDurationMs >= 800L
            val saveWindowText = if (snapshot.isLoopFull) {
                "Save Last $targetWindowShort"
            } else {
                "Save Buffered ($bufferedClock)"
            }

            if (isExtended) {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.tertiaryContainer
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.RadioButtonChecked,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = "Recording clip · $extendedClock",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                            Text(
                                text = "Started with the last $preRollClock. The rolling loop keeps running underneath.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                        }
                    }
                }

                Button(
                    onClick = onFinishClip,
                    enabled = !snapshot.isSaving,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp),
                    shape = RoundedCornerShape(29.dp)
                ) {
                    Icon(imageVector = Icons.Outlined.CheckCircle, contentDescription = null)
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = if (snapshot.isSaving) "Saving Clip…" else "Finish & Save Clip",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                OutlinedButton(
                    onClick = { showDiscardDialog = true },
                    enabled = !snapshot.isSaving,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Discard Clip")
                }
            } else {
                Button(
                    onClick = onSaveLoop,
                    enabled = canSave,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(58.dp),
                    shape = RoundedCornerShape(29.dp)
                ) {
                    Icon(imageVector = Icons.Outlined.BookmarkAdd, contentDescription = null)
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = if (snapshot.isSaving) "Saving Loop…" else saveWindowText,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))

                FilledTonalButton(
                    onClick = onSaveAndContinue,
                    enabled = canSave,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = RoundedCornerShape(26.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.RadioButtonChecked,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (snapshot.isLoopFull) {
                            "Save Last $targetWindowShort & Keep Recording"
                        } else {
                            "Save Buffered & Keep Recording"
                        },
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onClearBuffer,
                    enabled = !isExtended && !snapshot.isSaving && snapshot.bufferedDurationMs > 0L,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteSweep,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Reset Loop")
                }

                FilledTonalButton(
                    onClick = onStopRecording,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Stop,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (isExtended) "Stop & Save" else "Stop")
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        // Concise explanation card
        Text(
            text = if (isExtended) {
                "Your clip keeps growing with live audio until you tap Finish. Stopping the recorder also saves it."
            } else if (snapshot.isRecording) {
                "\"Save & Keep Recording\" saves the buffered audio plus everything that follows until you tap Finish. Saving exports an instant M4A copy without interrupting the active loop. You can also tap \"Save Loop\" directly from your lock-screen notification."
            } else {
                "Estimated rolling footprint: ${
                    FormattingUtils.formatByteSize(settings.qualityPreset.estimatedLoopBytes(targetSeconds))
                } for a $targetWindowShort loop."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 12.dp)
        )
    }
}

@Composable
private fun StatusBadge(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(15.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun RollingLoopDial(
    isRecording: Boolean,
    isLoopFull: Boolean,
    fillFraction: Float,
    bufferedClock: String,
    targetClock: String,
    bufferedBytes: Long,
    isExtended: Boolean = false,
    extendedClock: String = "",
    preRollClock: String = ""
) {
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val activeArcColor = MaterialTheme.colorScheme.primary
    val fullLoopAccent = MaterialTheme.colorScheme.tertiary

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(252.dp)
            .padding(8.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = 14.dp.toPx()
            val inset = strokePx / 2f
            val arcSize = Size(size.width - strokePx, size.height - strokePx)

            drawArc(
                color = trackColor,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = arcSize,
                style = Stroke(width = strokePx, cap = StrokeCap.Round)
            )

            if (isRecording && fillFraction > 0f) {
                drawArc(
                    color = if (isLoopFull) activeArcColor else activeArcColor.copy(alpha = 0.9f),
                    startAngle = -90f,
                    sweepAngle = (fillFraction * 360f).coerceIn(4f, 360f),
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round)
                )
            }

            if (isLoopFull) {
                // Subtle inner indicator ring showing continuous rolling overwrite mode
                val innerInset = inset + 12.dp.toPx()
                val innerSize = Size(
                    size.width - innerInset * 2f,
                    size.height - innerInset * 2f
                )
                drawArc(
                    color = fullLoopAccent.copy(alpha = 0.35f),
                    startAngle = -90f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(innerInset, innerInset),
                    size = innerSize,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = when {
                    isExtended -> "RECORDING CLIP"
                    !isRecording -> "READY"
                    isLoopFull -> "ROLLING LOOP"
                    else -> "FILLING BUFFER"
                },
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = when {
                    isExtended -> MaterialTheme.colorScheme.error
                    !isRecording -> MaterialTheme.colorScheme.onSurfaceVariant
                    isLoopFull -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.secondary
                }
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = if (isExtended) extendedClock else bufferedClock,
                style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = if (isExtended) "incl. $preRollClock pre-roll" else "of $targetClock window",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (isRecording) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = FormattingUtils.formatByteSize(bufferedBytes),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
