package com.basilyok.looprec.util

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.basilyok.looprec.model.SavedClip
import com.basilyok.looprec.model.TranscriptExportFormat
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object TranscriptFormatter {

    fun format(clip: SavedClip, format: TranscriptExportFormat): String = when (format) {
        TranscriptExportFormat.MARKDOWN -> toMarkdown(clip)
        TranscriptExportFormat.TEXT -> toPlainText(clip)
        TranscriptExportFormat.SRT -> toSrt(clip)
    }

    fun toMarkdown(clip: SavedClip): String {
        val transcript = clip.transcript
        val sb = StringBuilder()
        sb.appendLine("# ${clip.displayName}")
        sb.appendLine()
        val channelLabel = if (clip.channelCount == 2) "Stereo" else "Mono"
        sb.append("- **Recorded:** ").appendLine(FormattingUtils.formatTimestamp(clip.createdAtEpochMs))
        sb.append("- **Duration:** ").appendLine(FormattingUtils.formatClockDuration(clip.durationMs))
        sb.append("- **Audio:** ").append(clip.sampleRateHz / 1_000.0).append(" kHz ")
            .append(channelLabel).append(" · ").append(clip.bitRateBps / 1_000).appendLine(" kbps AAC")
        if (transcript != null) {
            sb.append("- **Provider:** ").append(transcript.provider)
            if (!transcript.detectedLanguage.isNullOrBlank()) {
                sb.append(" (").append(transcript.detectedLanguage).append(')')
            }
            sb.appendLine()
        }
        if (clip.speakerNames.isNotEmpty()) {
            sb.append("- **Speakers:** ").appendLine(clip.speakerNames.joinToString(", "))
        }
        sb.appendLine()

        if (transcript != null && transcript.summaryBullets.isNotEmpty()) {
            sb.appendLine("## Summary")
            sb.appendLine()
            transcript.summaryBullets.forEach { bullet ->
                sb.append("- ").appendLine(bullet.trim())
            }
            sb.appendLine()
        }

        sb.appendLine("## Transcript")
        sb.appendLine()
        if (transcript == null || transcript.segments.isEmpty()) {
            sb.appendLine("_No transcript available yet._")
        } else {
            transcript.segments.forEach { seg ->
                val ts = FormattingUtils.formatClockDuration(seg.startMs)
                val speaker = transcript.speakerDisplayName(seg.speakerId)
                sb.append("**[$ts] $speaker:** ").appendLine(seg.text.trim())
                sb.appendLine()
            }
        }
        return sb.toString().trimEnd() + "\n"
    }

    fun toPlainText(clip: SavedClip): String {
        val transcript = clip.transcript
        val sb = StringBuilder()
        sb.appendLine(clip.displayName)
        sb.appendLine(
            "${FormattingUtils.formatTimestamp(clip.createdAtEpochMs)} · ${
                FormattingUtils.formatClockDuration(clip.durationMs)
            }"
        )
        sb.appendLine()

        if (transcript != null && transcript.summaryBullets.isNotEmpty()) {
            sb.appendLine("Summary:")
            transcript.summaryBullets.forEach { bullet ->
                sb.appendLine("• ${bullet.trim()}")
            }
            sb.appendLine()
        }

        if (transcript == null || transcript.segments.isEmpty()) {
            sb.appendLine("No transcript available yet.")
        } else {
            transcript.segments.forEach { seg ->
                val ts = FormattingUtils.formatClockDuration(seg.startMs)
                val speaker = transcript.speakerDisplayName(seg.speakerId)
                sb.appendLine("[$ts] $speaker: ${seg.text.trim()}")
                sb.appendLine()
            }
        }
        return sb.toString().trimEnd() + "\n"
    }

    fun toSrt(clip: SavedClip): String {
        val transcript = clip.transcript ?: return ""
        if (transcript.segments.isEmpty()) return ""
        val sb = StringBuilder()
        transcript.segments.forEachIndexed { index, seg ->
            val start = formatSrtTime(seg.startMs)
            val safeEndMs = maxOf(seg.endMs, seg.startMs + 500L)
            val end = formatSrtTime(safeEndMs)
            val speaker = transcript.speakerDisplayName(seg.speakerId)
            sb.appendLine(index + 1)
            sb.appendLine("$start --> $end")
            sb.appendLine("$speaker: ${seg.text.trim()}")
            sb.appendLine()
        }
        return sb.toString().trimEnd() + "\n"
    }

    fun formatSrtTime(durationMs: Long): String {
        val clamped = durationMs.coerceAtLeast(0L)
        val hours = clamped / 3_600_000L
        val minutes = (clamped % 3_600_000L) / 60_000L
        val seconds = (clamped % 60_000L) / 1_000L
        val millis = clamped % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, seconds, millis)
    }

    /**
     * Generates a readable, deterministic folder name for both Google Drive and SAF sync:
     * `yyyy-MM-dd_HH-mm_<sanitized_title>__<clipId>`.
     * Always ends with `__<clipId>` so folders remain uniquely matched even after clip renames.
     */
    fun folderSlugForClip(clip: SavedClip): String {
        val datePrefix = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US)
            .format(Date(clip.createdAtEpochMs))
        val rawTitle = clip.displayName
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .replace(Regex("_+"), "_")
            .trim('_', '.')
            .ifEmpty { "clip" }
        val suffix = "__${clip.id}"
        val maxPrefixAndTitle = (88 - suffix.length).coerceAtLeast(20)
        val combinedPrefix = "${datePrefix}_$rawTitle".take(maxPrefixAndTitle).trimEnd('_', '.')
        return "$combinedPrefix$suffix"
    }

    fun extractClipIdFromFolderName(folderName: String): String? {
        val marker = "__"
        val idx = folderName.lastIndexOf(marker)
        if (idx < 0 || idx + marker.length >= folderName.length) return null
        return folderName.substring(idx + marker.length).takeIf { it.isNotBlank() }
    }

    fun sanitizeExportFileName(displayName: String, fallbackId: String): String {
        return displayName
            .replace(Regex("[^A-Za-z0-9._ -]"), "_")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(72)
            .ifEmpty { fallbackId }
    }

    fun sha256File(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun getAppSigningSha1(context: Context): String? = runCatching {
        val pm = context.packageManager
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(
                context.packageName,
                PackageManager.GET_SIGNING_CERTIFICATES
            )
            val signingInfo = info.signingInfo ?: return null
            if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
        } else {
            @Suppress("DEPRECATION")
            val info = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES)
            @Suppress("DEPRECATION")
            info.signatures
        }
        val certBytes = signatures?.firstOrNull()?.toByteArray() ?: return null
        val sha1 = MessageDigest.getInstance("SHA-1").digest(certBytes)
        sha1.joinToString(":") { "%02X".format(it) }
    }.getOrNull()
}
