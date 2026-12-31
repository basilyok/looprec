package com.basilyok.looprec.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.basilyok.looprec.BuildConfig
import com.basilyok.looprec.update.AppUpdateInfo
import com.basilyok.looprec.update.UpdateUiState
import com.basilyok.looprec.util.FormattingUtils
import java.io.File
import kotlin.math.roundToInt

@Composable
fun AppUpdateDialogHost(
    updateState: UpdateUiState,
    isRecording: Boolean,
    canInstallPackages: Boolean,
    onDownloadAndUpdate: (AppUpdateInfo) -> Unit,
    onCancelDownload: () -> Unit,
    onInstallReadyApk: (File) -> Unit,
    onRequestUnknownSourcesPermission: () -> Unit,
    onDismissForSession: () -> Unit,
    onSkipVersion: (String) -> Unit
) {
    when (updateState) {
        is UpdateUiState.Available -> {
            if (!updateState.showPromptDialog) return
            val info = updateState.info
            AlertDialog(
                onDismissRequest = onDismissForSession,
                title = {
                    Text(
                        text = "Update Available (${info.tagName})",
                        fontWeight = FontWeight.SemiBold
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = buildString {
                                append("Installed: v${BuildConfig.VERSION_NAME} → New: ${info.tagName}")
                                if (info.apkSizeBytes > 0L) {
                                    append(" (${FormattingUtils.formatByteSize(info.apkSizeBytes)})")
                                }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        if (info.releaseNotes.isNotBlank()) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 200.dp)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .verticalScroll(rememberScrollState())
                                        .padding(12.dp)
                                ) {
                                    Text(
                                        text = info.releaseNotes,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        }

                        if (isRecording) {
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "LoopRec is currently recording. Installing an update restarts the app — save your buffered loop first if needed.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = { onDownloadAndUpdate(info) }) {
                        Text("Download & Update")
                    }
                },
                dismissButton = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { onSkipVersion(info.tagName) }) {
                            Text("Skip Version")
                        }
                        TextButton(onClick = onDismissForSession) {
                            Text("Later")
                        }
                    }
                }
            )
        }

        is UpdateUiState.Downloading -> {
            val info = updateState.info
            val fraction = updateState.progressFraction
            AlertDialog(
                onDismissRequest = { /* Keep progress dialog visible unless explicitly cancelled */ },
                title = {
                    Text(
                        text = "Downloading ${info.tagName}…",
                        fontWeight = FontWeight.SemiBold
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (fraction != null) {
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp),
                                strokeCap = StrokeCap.Round
                            )
                            val pct = (fraction * 100f).roundToInt()
                            Text(
                                text = "${FormattingUtils.formatByteSize(updateState.downloadedBytes)} / " +
                                    "${FormattingUtils.formatByteSize(updateState.totalBytes)} ($pct%)",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp),
                                strokeCap = StrokeCap.Round
                            )
                            Text(
                                text = "${FormattingUtils.formatByteSize(updateState.downloadedBytes)} downloaded…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (!info.expectedSha256Hex.isNullOrBlank()) {
                            Text(
                                text = "Verifying SHA-256 package signature automatically…",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = onCancelDownload) {
                        Text("Cancel")
                    }
                }
            )
        }

        is UpdateUiState.ReadyToInstall -> {
            if (!updateState.awaitingInstallPermission) return
            val info = updateState.info
            AlertDialog(
                onDismissRequest = onDismissForSession,
                title = {
                    Text(
                        text = if (canInstallPackages) {
                            "Ready to Install ${info.tagName}"
                        } else {
                            "Allow Update Installation"
                        },
                        fontWeight = FontWeight.SemiBold
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = if (canInstallPackages) {
                                "${info.apkAssetName} is downloaded and verified. Tap Install Update to launch Android's package updater."
                            } else {
                                "${info.apkAssetName} is downloaded and verified. Android requires a one-time \"Install unknown apps\" permission for LoopRec to update itself — enable it on the next screen and the installer will open automatically."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (isRecording) {
                            Spacer(modifier = Modifier.height(2.dp))
                            Card(
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "LoopRec is currently recording — save your buffered loop before installing if needed.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(10.dp)
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = {
                            if (canInstallPackages) {
                                onInstallReadyApk(updateState.apkFile)
                            } else {
                                onRequestUnknownSourcesPermission()
                            }
                        }
                    ) {
                        Text(if (canInstallPackages) "Install Update" else "Allow & Install")
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismissForSession) {
                        Text("Later")
                    }
                }
            )
        }

        is UpdateUiState.Error -> {
            val info = updateState.info ?: return
            AlertDialog(
                onDismissRequest = onDismissForSession,
                title = {
                    Text(
                        text = "Update Download Failed",
                        fontWeight = FontWeight.SemiBold
                    )
                },
                text = {
                    Text(
                        text = updateState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                confirmButton = {
                    Button(onClick = { onDownloadAndUpdate(info) }) {
                        Text("Retry")
                    }
                },
                dismissButton = {
                    TextButton(onClick = onDismissForSession) {
                        Text("Close")
                    }
                }
            )
        }

        else -> Unit
    }
}
