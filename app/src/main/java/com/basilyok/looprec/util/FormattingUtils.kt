package com.basilyok.looprec.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object FormattingUtils {

    /**
     * Formats a duration in milliseconds as MM:SS or H:MM:SS.
     */
    fun formatClockDuration(durationMs: Long): String {
        val totalSeconds = (durationMs.coerceAtLeast(0L) / 1_000L)
        return formatClockSeconds(totalSeconds)
    }

    fun formatClockSeconds(totalSeconds: Long): String {
        val clamped = totalSeconds.coerceAtLeast(0L)
        val hours = clamped / 3_600L
        val minutes = (clamped % 3_600L) / 60L
        val seconds = clamped % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    /**
     * Formats a loop length setting in human-friendly compact form (e.g., "30s", "5m", "1m 30s", "60m").
     */
    fun formatLoopWindowShort(seconds: Int): String {
        val s = seconds.coerceAtLeast(0)
        return when {
            s < 60 -> "${s}s"
            s % 60 == 0 -> "${s / 60}m"
            else -> "${s / 60}m ${s % 60}s"
        }
    }

    /**
     * Formats byte counts into KB or MB.
     */
    fun formatByteSize(bytes: Long): String {
        val clamped = bytes.coerceAtLeast(0L)
        return when {
            clamped < 1_024L -> "$clamped B"
            clamped < 1_024L * 1_024L -> String.format(Locale.US, "%.0f KB", clamped / 1_024.0)
            else -> String.format(Locale.US, "%.2f MB", clamped / (1_024.0 * 1_024.0))
        }
    }

    fun formatTimestamp(epochMs: Long): String {
        val formatter = SimpleDateFormat("MMM d, yyyy · HH:mm:ss", Locale.getDefault())
        return formatter.format(Date(epochMs))
    }

    fun buildDefaultClipTitle(epochMs: Long, durationMs: Long, prefix: String = "Loop"): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(epochMs))
        val dur = formatClockDuration(durationMs)
        return "$prefix $stamp ($dur)"
    }
}
