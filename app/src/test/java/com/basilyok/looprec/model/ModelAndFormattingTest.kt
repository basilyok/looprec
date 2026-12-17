package com.basilyok.looprec.model

import com.basilyok.looprec.util.FormattingUtils
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelAndFormattingTest {

    @Test
    fun `LoopSettings clamps duration within 30s to 60m bounds`() {
        assertEquals(30, LoopSettings(loopDurationSeconds = 5).clampedLoopSeconds)
        assertEquals(300, LoopSettings(loopDurationSeconds = 300).clampedLoopSeconds)
        assertEquals(3_600, LoopSettings(loopDurationSeconds = 9_999).clampedLoopSeconds)
    }

    @Test
    fun `AudioQualityPreset estimates loop buffer sizes accurately`() {
        // 32 kbps = 4,000 bytes/sec -> 60s = 240,000 bytes
        assertEquals(240_000L, AudioQualityPreset.ECO_VOICE.estimatedLoopBytes(60))
        // 128 kbps = 16,000 bytes/sec -> 300s = 4,800,000 bytes
        assertEquals(4_800_000L, AudioQualityPreset.STUDIO_STEREO.estimatedLoopBytes(300))
    }

    @Test
    fun `FormattingUtils formats loop windows, clock durations, and byte sizes`() {
        assertEquals("30s", FormattingUtils.formatLoopWindowShort(30))
        assertEquals("5m", FormattingUtils.formatLoopWindowShort(300))
        assertEquals("2m 30s", FormattingUtils.formatLoopWindowShort(150))
        assertEquals("60m", FormattingUtils.formatLoopWindowShort(3_600))

        assertEquals("00:45", FormattingUtils.formatClockDuration(45_400L))
        assertEquals("05:00", FormattingUtils.formatClockDuration(300_000L))
        assertEquals("1:00:00", FormattingUtils.formatClockSeconds(3_600L))

        assertEquals("512 B", FormattingUtils.formatByteSize(512L))
        assertEquals("256 KB", FormattingUtils.formatByteSize(256L * 1_024L))
        assertEquals("1.50 MB", FormattingUtils.formatByteSize(1_572_864L))
    }
}
