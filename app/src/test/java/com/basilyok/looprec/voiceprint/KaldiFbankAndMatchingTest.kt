package com.basilyok.looprec.voiceprint

import com.basilyok.looprec.data.KnownSpeakersRepository
import com.basilyok.looprec.model.KnownSpeakersStore
import com.basilyok.looprec.model.TranscriptSegment
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class KaldiFbankAndMatchingTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = createTempDirectory("looprec_vp_test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `kaldi fbank extracts finite 80-dim CMN-normalized frames`() {
        // 1 second of 440 Hz sine wave at 16 kHz
        val pcm = FloatArray(16_000) { i ->
            (0.5 * sin(2.0 * PI * 440.0 * i / 16_000.0)).toFloat()
        }
        val feats = KaldiFbankExtractor.extract(pcm)
        assertEquals(98, feats.size) // 1 + (16000 - 400) / 160
        assertEquals(80, feats[0].size)

        // All values finite and per-bin mean is ~0 after CMN
        for (m in 0 until 80) {
            var sum = 0.0
            for (f in feats.indices) {
                val v = feats[f][m]
                assertTrue("Feature must be finite", v.isFinite())
                sum += v
            }
            assertTrue("CMN mean should be near zero for bin $m", abs(sum / feats.size) < 1e-4)
        }
    }

    @Test
    fun `greedy 1-to-1 matching auto-labels confident match and suggests borderline match`() = runTest {
        val repo = KnownSpeakersRepository(File(tempDir, "known_speakers.json"))
        val alex = repo.enrollOrUpdateSpeaker("Alex", floatArrayOf(1f, 0f, 0f, 0f), nowEpochMs = 100L)
        repo.enrollOrUpdateSpeaker("Sam", floatArrayOf(0f, 1f, 0f, 0f), nowEpochMs = 100L)

        // spk_1 strongly matches Alex (~0.99); spk_2 borderline matches Sam (~0.55)
        val embeddings = mapOf(
            "spk_1" to floatArrayOf(0.99f, 0.1f, 0f, 0f),
            "spk_2" to floatArrayOf(0.05f, 0.55f, 0.83f, 0f)
        )
        val decisions = SpeakerVoiceprintEngine.computeGreedyMatches(
            speakerEmbeddings = embeddings,
            profiles = repo.getActiveProfiles(),
            knownRepo = repo
        )

        val d1 = decisions["spk_1"]
        val d2 = decisions["spk_2"]
        assertTrue("Expected auto-label for Alex, got $d1", d1 is SpeakerVoiceprintEngine.MatchDecision.AutoLabel)
        assertEquals(alex.id, (d1 as SpeakerVoiceprintEngine.MatchDecision.AutoLabel).profile.id)
        assertTrue("Expected suggestion for Sam, got $d2", d2 is SpeakerVoiceprintEngine.MatchDecision.Suggest)
        assertEquals("Sam", (d2 as SpeakerVoiceprintEngine.MatchDecision.Suggest).profile.name)
    }

    @Test
    fun `mergeRemoteStore uses per-profile LWW and respects tombstones`() = runTest {
        val repo = KnownSpeakersRepository(File(tempDir, "known_speakers.json"))
        val alice = repo.enrollOrUpdateSpeaker("Alice", floatArrayOf(1f, 0f), nowEpochMs = 100L)
        val bob = repo.enrollOrUpdateSpeaker("Bob", floatArrayOf(0f, 1f), nowEpochMs = 500L)

        val remote = KnownSpeakersStore(
            updatedAtEpochMs = 400L,
            speakers = listOf(
                // Newer tombstone for Alice
                alice.copy(embeddings = emptyList(), updatedAtEpochMs = 300L, deletedAtEpochMs = 300L),
                // Older version of Bob (should lose to local 500L)
                bob.copy(name = "Robert Old", updatedAtEpochMs = 200L)
            )
        )

        val localAhead = repo.mergeRemoteStore(remote)
        assertTrue(localAhead)
        val active = repo.getActiveProfiles()
        assertEquals(1, active.size)
        assertEquals("Bob", active[0].name)
    }

    @Test
    fun `selectRepresentativeWindows picks up to 3 longest segments capped at 4 seconds`() {
        val segs = listOf(
            TranscriptSegment("1", "spk_1", 0L, 500L, "Too short"),
            TranscriptSegment("2", "spk_1", 1_000L, 11_000L, "Ten seconds"),
            TranscriptSegment("3", "spk_1", 12_000L, 15_000L, "Three seconds"),
            TranscriptSegment("4", "spk_1", 16_000L, 21_000L, "Five seconds"),
            TranscriptSegment("5", "spk_1", 22_000L, 24_000L, "Two seconds")
        )
        val windows = SpeakerVoiceprintEngine.selectRepresentativeWindows(segs)
        assertEquals(3, windows.size)
        assertNotNull(windows.firstOrNull { (s, e) -> e - s == 4_000L })
        assertTrue(windows.all { (s, e) -> e - s <= 4_000L && e - s >= 1_200L })
    }
}
