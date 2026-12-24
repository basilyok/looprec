package com.basilyok.looprec.sync

import com.basilyok.looprec.data.CryptoBox
import com.basilyok.looprec.data.SavedClipsRepository
import com.basilyok.looprec.data.SecureCredentialsStore
import com.basilyok.looprec.model.ClipSyncBundle
import com.basilyok.looprec.model.ClipTranscript
import com.basilyok.looprec.model.SpeakerMetadata
import com.basilyok.looprec.model.SyncState
import com.basilyok.looprec.model.TranscriptExportFormat
import com.basilyok.looprec.model.TranscriptSegment
import com.basilyok.looprec.model.TranscriptWord
import com.basilyok.looprec.model.TranscriptionProvider
import com.basilyok.looprec.util.TranscriptFormatter
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class SyncMergeAndFormattingTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = createTempDirectory("looprec_sync_test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `secure credentials store encrypts round-trip and masks previews`() {
        val file = File(tempDir, "creds.enc")
        val testBox = object : CryptoBox {
            override fun encrypt(plaintext: ByteArray) =
                ByteArray(plaintext.size) { (plaintext[it].toInt() xor 0x33).toByte() }
            override fun decrypt(ciphertext: ByteArray) =
                ByteArray(ciphertext.size) { (ciphertext[it].toInt() xor 0x33).toByte() }
        }

        val store1 = SecureCredentialsStore(file, testBox)
        store1.setApiKey(TranscriptionProvider.DEEPGRAM, "dg_1234567890abcd")
        assertFalse(file.readBytes().decodeToString().contains("dg_1234567890abcd"))
        assertEquals("dg_••••abcd", store1.credentialsFlow.value.deepgramPreview)

        val store2 = SecureCredentialsStore(file, testBox)
        assertEquals("dg_1234567890abcd", store2.getApiKey(TranscriptionProvider.DEEPGRAM))
    }

    @Test
    fun `transcript formatter outputs markdown, plain text, SRT, and stable folder slug`() = runTest {
        val repo = SavedClipsRepository(
            context = null,
            clipsDir = File(tempDir, "saved_loops"),
            enableMediaRetrieverFallback = false
        )
        val audio = File(tempDir, "saved_loops/loop_123.m4a").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3, 4))
        }
        repo.registerSavedClip("loop_123", audio, 1_700_000_000_000L, 12_000L, 4L, 24_000, 1, 64_000)
        repo.applyTranscriptionResult(
            "loop_123",
            ClipTranscript(
                provider = "deepgram",
                detectedLanguage = "en",
                aiTitle = "Quarterly Budget Review",
                summaryBullets = listOf("Cut cloud waste", "Hire 1 Android dev"),
                speakers = mapOf("spk_1" to SpeakerMetadata("spk_1", "Alex")),
                segments = listOf(
                    TranscriptSegment(
                        id = "seg_1",
                        speakerId = "spk_1",
                        startMs = 1_500L,
                        endMs = 4_200L,
                        text = "Let's finalize the budget.",
                        words = listOf(TranscriptWord("Let's", 1_500L, 1_800L))
                    )
                )
            )
        )

        val clip = repo.getClipById("loop_123")!!
        assertEquals("Quarterly Budget Review", clip.displayName)

        val md = TranscriptFormatter.format(clip, TranscriptExportFormat.MARKDOWN)
        assertTrue(md.contains("# Quarterly Budget Review"))
        assertTrue(md.contains("- Cut cloud waste"))
        assertTrue(md.contains("**[00:01] Alex:** Let's finalize the budget."))

        val srt = TranscriptFormatter.format(clip, TranscriptExportFormat.SRT)
        assertTrue(srt.contains("00:00:01,500 --> 00:00:04,200"))
        assertTrue(srt.contains("Alex: Let's finalize the budget."))

        val slug = TranscriptFormatter.folderSlugForClip(clip)
        assertTrue(slug.endsWith("__loop_123"))
        assertEquals("loop_123", TranscriptFormatter.extractClipIdFromFolderName(slug))
    }

    @Test
    fun `AI title never overwrites a manually edited title`() = runTest {
        val repo = SavedClipsRepository(null, File(tempDir, "saved_loops"), enableMediaRetrieverFallback = false)
        val audio = File(tempDir, "saved_loops/loop_m.m4a").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(5, 6, 7))
        }
        repo.registerSavedClip("loop_m", audio, 1000L, 5000L, 3L, 24_000, 1, 64_000)
        repo.renameClip("loop_m", "My Custom Meeting")
        repo.applyTranscriptionResult(
            "loop_m",
            ClipTranscript(provider = "gemini", aiTitle = "Ignored AI Title")
        )
        assertEquals("My Custom Meeting", repo.getClipById("loop_m")?.displayName)
    }

    @Test
    fun `repository supports LWW merge, remote-only search with timestamp, and tombstones`() = runTest {
        val repo = SavedClipsRepository(null, File(tempDir, "saved_loops"), enableMediaRetrieverFallback = false)
        val remoteBundle = ClipSyncBundle(
            id = "loop_remote",
            displayName = "Coffee Chat",
            createdAtEpochMs = 5_000L,
            updatedAtEpochMs = 6_000L,
            durationMs = 45_000L,
            sizeBytes = 123_456L,
            sampleRateHz = 24_000,
            channelCount = 1,
            bitRateBps = 64_000,
            transcript = ClipTranscript(
                provider = "assemblyai",
                speakers = mapOf("spk_1" to SpeakerMetadata("spk_1", "Maya")),
                segments = listOf(
                    TranscriptSegment("s1", "spk_1", 18_000L, 22_000L, "We should launch in Tokyo next spring.")
                )
            )
        )
        val localNewer = repo.upsertRemoteBundle(remoteBundle) {
            it.copy(driveFolderId = "drv_folder", driveAudioFileId = "drv_audio")
        }
        assertFalse(localNewer)

        val clip = repo.getClipById("loop_remote")
        assertNotNull(clip)
        assertEquals(SyncState.REMOTE_ONLY, clip!!.syncState)
        assertTrue(clip.isRemoteOnly)

        // Full-text search matches transcript text and returns timestamp
        val hits = repo.searchClips("tokyo")
        assertEquals(1, hits.size)
        assertEquals(18_000L, hits[0].matchedTimestampMs)

        // Edit speaker and verify tombstone hides clip from active list
        repo.renameSpeakerInClip("loop_remote", "spk_1", "Maya Lin")
        assertEquals("Maya Lin", repo.getClipById("loop_remote")?.speakerNames?.first())

        repo.markClipDeletedEverywhere("loop_remote", nowEpochMs = 9_999L)
        assertNull(repo.getClipById("loop_remote"))
        assertEquals(1, repo.getAllBundlesIncludingTombstones().count { it.deletedAtEpochMs == 9_999L })
    }
}
