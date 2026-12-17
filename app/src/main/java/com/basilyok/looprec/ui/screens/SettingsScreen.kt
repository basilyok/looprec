package com.basilyok.looprec.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.SettingsApplications
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.basilyok.looprec.model.AudioQualityPreset
import com.basilyok.looprec.model.LoopSettings
import com.basilyok.looprec.util.FormattingUtils
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: LoopSettings,
    isRecording: Boolean,
    onLoopDurationChanged: (Int) -> Unit,
    onQualityPresetChanged: (AudioQualityPreset) -> Unit,
    onEcoCoalescedChanged: (Boolean) -> Unit,
    onShowLevelMeterChanged: (Boolean) -> Unit,
    onAutoStopLowBatteryChanged: (Boolean) -> Unit,
    onAutoSaveLowBatteryChanged: (Boolean) -> Unit,
    onOledPureBlackChanged: (Boolean) -> Unit,
    onOpenSystemAppBatterySettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val currentSeconds = settings.clampedLoopSeconds
    var sliderSeconds by remember { mutableFloatStateOf(currentSeconds.toFloat()) }

    LaunchedEffect(currentSeconds) {
        sliderSeconds = currentSeconds.toFloat()
    }

    val previewSeconds = ((sliderSeconds / 30f).roundToInt() * 30)
        .coerceIn(LoopSettings.MIN_LOOP_SECONDS, LoopSettings.MAX_LOOP_SECONDS)
    val estimatedBytes = settings.qualityPreset.estimatedLoopBytes(previewSeconds)

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // 1. Loop Length Section
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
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
                    onValueChange = { raw ->
                        sliderSeconds = raw
                    },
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
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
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

        // 3. Battery & Power Optimization Section
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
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
                    text = "If your phone manufacturer aggressively kills background services, set LoopRec to \"Unrestricted\" in system battery settings. LoopRec requests zero network permissions.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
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
