package com.basilyok.looprec.audio

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import kotlin.io.path.createTempDirectory

class EncodedSlabRingBufferTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = createTempDirectory("looprec_slab_test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `keeps only frames within rolling loop duration across multiple disk slabs`() {
        // Small 120-byte slab capacity forces frequent disk slab flushes & evictions
        val buffer = EncodedSlabRingBuffer(
            slabDirectory = tempDir,
            initialMaxDurationUs = 3_000_000L, // 3 seconds window
            slabCapacityBytes = 120,
            maxFramesPerSlab = 8
        )
        buffer.setNominalFrameDurationUs(500_000L) // 0.5s per frame

        // Append 20 frames spanning 0.0s .. 9.5s (10 seconds total)
        for (i in 0 until 20) {
            val payload = ByteArray(40) { (i + it).toByte() }
            buffer.appendFrame(
                bytes = payload,
                ptsUs = i * 500_000L,
                flags = 1
            )
        }

        val snapshot = buffer.snapshotWindow()
        // Latest frame is at 9.5s (+0.5s nominal duration = 10.0s end),
        // so a 3.0s window keeps frames starting at 7.0s: 7.0, 7.5, 8.0, 8.5, 9.0, 9.5 (6 frames)
        assertEquals(6, snapshot.size)
        assertEquals(7_000_000L, snapshot.first().ptsUs)
        assertEquals(9_500_000L, snapshot.last().ptsUs)

        for ((offset, frame) in snapshot.withIndex()) {
            val originalIdx = 14 + offset
            val expected = ByteArray(40) { (originalIdx + it).toByte() }
            assertArrayEquals(expected, frame.data)
        }

        // Verify expired slab files were deleted from disk so flash storage never leaks
        val remainingSlabFiles = tempDir.listFiles()
            ?.filter { it.name.endsWith(".bin") }
            .orEmpty()
        assertTrue(
            "Old slabs should be evicted from disk, remaining=${remainingSlabFiles.size}",
            remainingSlabFiles.size <= 3
        )

        val stats = buffer.stats()
        assertEquals(3_000L, stats.bufferedDurationMs)
        assertEquals(1.0f, stats.fillFraction, 0.01f)
    }

    @Test
    fun `dynamically shrinking loop duration immediately evicts older audio`() {
        val buffer = EncodedSlabRingBuffer(
            slabDirectory = tempDir,
            initialMaxDurationUs = 10_000_000L, // 10s initial window
            slabCapacityBytes = 96
        )
        buffer.setNominalFrameDurationUs(1_000_000L) // 1s per frame

        for (sec in 0 until 10) {
            buffer.appendFrame(
                bytes = ByteArray(32) { sec.toByte() },
                ptsUs = sec * 1_000_000L
            )
        }
        assertEquals(10, buffer.snapshotWindow().size)

        // User reduces loop length in Settings from 10s to 4s while recording
        buffer.setMaxDurationUs(4_000_000L)

        val shrunkSnapshot = buffer.snapshotWindow()
        assertEquals(4, shrunkSnapshot.size)
        assertEquals(6_000_000L, shrunkSnapshot.first().ptsUs)
        assertEquals(9_000_000L, shrunkSnapshot.last().ptsUs)
        assertEquals(4_000L, buffer.stats().bufferedDurationMs)
    }

    @Test
    fun `ByteBuffer append preserves caller buffer position and limit`() {
        val buffer = EncodedSlabRingBuffer(
            slabDirectory = tempDir,
            initialMaxDurationUs = 5_000_000L,
            slabCapacityBytes = 256
        )
        val raw = byteArrayOf(9, 9, 10, 20, 30, 40, 9, 9)
        val byteBuf = ByteBuffer.wrap(raw)
        byteBuf.position(1)
        byteBuf.limit(7)

        buffer.appendFrame(
            sourceBuffer = byteBuf,
            offset = 2,
            size = 4,
            ptsUs = 100_000L,
            flags = 1
        )

        assertEquals(1, byteBuf.position())
        assertEquals(7, byteBuf.limit())

        val frames = buffer.snapshotWindow()
        assertEquals(1, frames.size)
        assertArrayEquals(byteArrayOf(10, 20, 30, 40), frames[0].data)
    }

    @Test
    fun `clear removes all disk slabs and resets stats`() {
        val buffer = EncodedSlabRingBuffer(
            slabDirectory = tempDir,
            initialMaxDurationUs = 5_000_000L,
            slabCapacityBytes = 64
        )
        repeat(8) { idx ->
            buffer.appendFrame(
                bytes = ByteArray(32) { idx.toByte() },
                ptsUs = idx * 250_000L
            )
        }
        assertTrue(buffer.snapshotWindow().isNotEmpty())

        buffer.clear()

        assertTrue(buffer.snapshotWindow().isEmpty())
        assertEquals(0L, buffer.stats().bufferedDurationUs)
        assertEquals(0L, buffer.stats().bufferedBytes)
        val leftover = tempDir.listFiles()?.filter { it.name.endsWith(".bin") }.orEmpty()
        assertTrue(leftover.isEmpty())
    }

    @Test
    fun `pinned capture retains pre-roll plus live audio until released`() {
        val buffer = EncodedSlabRingBuffer(
            slabDirectory = tempDir,
            initialMaxDurationUs = 3_000_000L,
            slabCapacityBytes = 120,
            maxFramesPerSlab = 8
        )
        buffer.setNominalFrameDurationUs(500_000L)

        // 0.0s .. 4.5s
        for (i in 0 until 10) {
            buffer.appendFrame(bytes = ByteArray(40) { (i + it).toByte() }, ptsUs = i * 500_000L, flags = 1)
        }

        val preRollUs = buffer.beginPinnedCapture()
        assertEquals(3_000_000L, preRollUs)
        assertTrue(buffer.isPinActive())

        // Continue recording 5.0s .. 9.5s
        for (i in 10 until 20) {
            buffer.appendFrame(bytes = ByteArray(40) { (i + it).toByte() }, ptsUs = i * 500_000L, flags = 1)
        }

        val pinned = buffer.snapshotPinned()
        assertEquals(16, pinned.size)
        assertEquals(2_000_000L, pinned.first().ptsUs)
        assertEquals(9_500_000L, pinned.last().ptsUs)
        for ((offset, frame) in pinned.withIndex()) {
            val originalIdx = 4 + offset
            assertArrayEquals(ByteArray(40) { (originalIdx + it).toByte() }, frame.data)
        }

        // Streaming path matches the snapshot
        var streamed = 0
        assertEquals(16, buffer.streamPinned { _, _, _, _ -> streamed++ })
        assertEquals(16, streamed)

        // Rolling window is unaffected by the pin
        assertEquals(6, buffer.snapshotWindow().size)
        val stats = buffer.stats()
        assertTrue(stats.isPinned)
        assertEquals(8_000L, stats.pinnedDurationMs)
        assertEquals(3_000L, stats.bufferedDurationMs)

        val slabsWhilePinned = tempDir.listFiles()?.count { it.name.endsWith(".bin") } ?: 0
        buffer.releasePin()
        val slabsAfterRelease = tempDir.listFiles()?.count { it.name.endsWith(".bin") } ?: 0
        assertTrue(slabsAfterRelease < slabsWhilePinned)
        assertTrue(!buffer.isPinActive())
        assertTrue(buffer.snapshotPinned().isEmpty())
        assertEquals(6, buffer.snapshotWindow().size)
    }

    @Test
    fun `pin on empty buffer starts at first appended frame`() {
        val buffer = EncodedSlabRingBuffer(
            slabDirectory = tempDir,
            initialMaxDurationUs = 2_000_000L,
            slabCapacityBytes = 96
        )
        buffer.setNominalFrameDurationUs(500_000L)
        assertEquals(0L, buffer.beginPinnedCapture())
        for (i in 0 until 12) {
            buffer.appendFrame(bytes = ByteArray(32) { i.toByte() }, ptsUs = i * 500_000L)
        }
        val pinned = buffer.snapshotPinned()
        assertEquals(12, pinned.size)
        assertEquals(0L, pinned.first().ptsUs)
        assertEquals(4, buffer.snapshotWindow().size)
    }
}
