package com.basilyok.looprec.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AacAndMuxerTimestampTest {

    @Test
    fun `createAacLcCsd0 produces exact ISO 14496-3 AudioSpecificConfig headers`() {
        // 16 kHz Mono AAC-LC -> objectType=2, freqIdx=8, chanCfg=1 -> 0x14, 0x08
        assertArrayEquals(
            byteArrayOf(0x14.toByte(), 0x08.toByte()),
            AacSpecificConfig.createAacLcCsd0(16_000, 1)
        )
        // 24 kHz Mono AAC-LC -> objectType=2, freqIdx=6, chanCfg=1 -> 0x13, 0x08
        assertArrayEquals(
            byteArrayOf(0x13.toByte(), 0x08.toByte()),
            AacSpecificConfig.createAacLcCsd0(24_000, 1)
        )
        // 44.1 kHz Mono AAC-LC -> objectType=2, freqIdx=4, chanCfg=1 -> 0x12, 0x08
        assertArrayEquals(
            byteArrayOf(0x12.toByte(), 0x08.toByte()),
            AacSpecificConfig.createAacLcCsd0(44_100, 1)
        )
        // 48 kHz Stereo AAC-LC -> objectType=2, freqIdx=3, chanCfg=2 -> 0x11, 0x90
        assertArrayEquals(
            byteArrayOf(0x11.toByte(), 0x90.toByte()),
            AacSpecificConfig.createAacLcCsd0(48_000, 2)
        )
    }

    @Test
    fun `computeRebasedPtsUs starts at zero and enforces strictly increasing timestamps`() {
        val frames = listOf(
            EncodedSlabRingBuffer.EncodedFrame(ptsUs = 120_000_000L, flags = 1, data = byteArrayOf(1)),
            EncodedSlabRingBuffer.EncodedFrame(ptsUs = 120_021_333L, flags = 1, data = byteArrayOf(2)),
            // Simulate duplicate timestamp quirk from a hardware encoder
            EncodedSlabRingBuffer.EncodedFrame(ptsUs = 120_021_333L, flags = 1, data = byteArrayOf(3)),
            EncodedSlabRingBuffer.EncodedFrame(ptsUs = 120_064_000L, flags = 1, data = byteArrayOf(4))
        )

        val rebased = M4aLoopExporter.computeRebasedPtsUs(frames)
        assertEquals(4, rebased.size)
        assertEquals(0L, rebased[0])
        assertEquals(21_333L, rebased[1])
        assertTrue(rebased[2] > rebased[1])
        assertEquals(64_000L, rebased[3])
    }
}
