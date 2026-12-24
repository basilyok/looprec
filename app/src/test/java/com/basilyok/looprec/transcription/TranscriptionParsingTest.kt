package com.basilyok.looprec.transcription

import com.basilyok.looprec.data.CryptoBox
import com.basilyok.looprec.data.SecureCredentialsStore
import com.basilyok.looprec.model.SummaryProvider
import com.basilyok.looprec.model.TranscriptionProvider
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class TranscriptionParsingTest {

    private lateinit var server: MockWebServer
    private lateinit var tempDir: File
    private lateinit var audioFile: File
    private val client = OkHttpClient()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = createTempDirectory("looprec_tx_test").toFile()
        audioFile = File(tempDir, "sample.m4a").apply { writeBytes(byteArrayOf(0, 1, 2, 3)) }
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun `deepgram client sends nova-3 diarization params and parses utterances and words`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "results": {
                    "channels": [{ "detected_language": "en" }],
                    "utterances": [
                      {
                        "speaker": 0,
                        "start": 0.5,
                        "end": 2.1,
                        "transcript": "Hello there.",
                        "words": [
                          {"word": "hello", "punctuated_word": "Hello", "start": 0.5, "end": 1.0, "confidence": 0.99},
                          {"word": "there", "punctuated_word": "there.", "start": 1.1, "end": 2.1, "confidence": 0.97}
                        ]
                      },
                      {
                        "speaker": 1,
                        "start": 2.5,
                        "end": 3.8,
                        "transcript": "Hi Alex!",
                        "words": [
                          {"word": "hi", "punctuated_word": "Hi", "start": 2.5, "end": 2.9, "confidence": 0.98},
                          {"word": "alex", "punctuated_word": "Alex!", "start": 3.0, "end": 3.8, "confidence": 0.95}
                        ]
                      }
                    ]
                  }
                }
                """.trimIndent()
            )
        )

        val dg = DeepgramClient(httpClient = client, baseUrl = server.url("/").toString())
        val tx = dg.transcribe(audioFile, durationMs = 4_000L, apiKey = "dg-secret", languageCode = "")

        val recorded = server.takeRequest()
        assertTrue(recorded.path!!.contains("model=nova-3"))
        assertTrue(recorded.path!!.contains("diarize=true"))
        assertTrue(recorded.path!!.contains("language=multi"))
        assertEquals("Token dg-secret", recorded.getHeader("Authorization"))

        assertEquals("en", tx.detectedLanguage)
        assertEquals(2, tx.segments.size)
        assertEquals(2, tx.speakers.size)
        assertEquals("Speaker 1", tx.speakers["spk_1"]?.displayName)
        assertEquals("Speaker 2", tx.speakers["spk_2"]?.displayName)
        assertEquals(500L, tx.segments[0].startMs)
        assertEquals(2_100L, tx.segments[0].endMs)
        assertEquals(2, tx.segments[0].words.size)
        assertEquals("Hello", tx.segments[0].words[0].text)
    }

    @Test
    fun `assemblyai client uploads submits polls and parses utterances`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"upload_url":"https://cdn.example/audio.m4a"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"job-123","status":"queued"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"job-123","status":"processing"}"""))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "id": "job-123",
                  "status": "completed",
                  "language_code": "es",
                  "utterances": [
                    {
                      "speaker": "A",
                      "start": 100,
                      "end": 1800,
                      "text": "Hola mundo",
                      "words": [
                        {"text":"Hola","start":100,"end":800,"confidence":0.95},
                        {"text":"mundo","start":900,"end":1800,"confidence":0.96}
                      ]
                    }
                  ]
                }
                """.trimIndent()
            )
        )

        val aai = AssemblyAiClient(
            httpClient = client,
            baseUrl = server.url("/").toString(),
            pollIntervalMs = 1L
        )
        val tx = aai.transcribe(audioFile, durationMs = 2_000L, apiKey = "aai-key", languageCode = "")

        assertEquals("assemblyai", tx.provider)
        assertEquals("es", tx.detectedLanguage)
        assertEquals(1, tx.segments.size)
        assertEquals(100L, tx.segments[0].startMs)
        assertEquals(1800L, tx.segments[0].endMs)
        assertEquals(2, tx.segments[0].words.size)
        assertEquals("aai-key", server.takeRequest().getHeader("Authorization"))
    }

    @Test
    fun `openai diarized_json parser offsets chunk timestamps cleanly`() {
        val openai = OpenAiDiarizeClient(chunkTempDir = tempDir, httpClient = client)
        val (lang, segs) = openai.parseChunkResponse(
            bodyText = """
                {
                  "language": "english",
                  "segments": [
                    {"speaker": "A", "start": 1.25, "end": 4.5, "text": "Let's review the roadmap."},
                    {"speaker": "B", "start": 4.8, "end": 7.0, "text": "Sounds good."}
                  ]
                }
            """.trimIndent(),
            offsetMs = 60_000L
        )
        assertEquals("english", lang)
        assertEquals(2, segs.size)
        assertEquals(61_250L, segs[0].startMs)
        assertEquals(64_500L, segs[0].endMs)
        assertTrue(segs[0].words.isEmpty()) // Falls back to turn-level highlighting
    }

    @Test
    fun `gemini transcribe parser groups word annotations by speaker and offsets time`() {
        val gemini = GeminiTranscribeClient(chunkTempDir = tempDir, httpClient = client)
        val segs = gemini.parseGenerateContentResponse(
            bodyText = """
                {
                  "candidates": [{
                    "content": {
                      "parts": [
                        {
                          "audioTranscription": {
                            "speakerLabel": "spk_1",
                            "words": [
                              {"word": "First", "startOffset": "0.100s", "endOffset": "0.400s"},
                              {"word": "point", "startOffset": "0.450s", "endOffset": "0.800s"}
                            ]
                          }
                        },
                        {
                          "audioTranscription": {
                            "speakerLabel": "spk_2",
                            "words": [
                              {"word": "Agreed", "startOffset": "1.000s", "endOffset": "1.500s"}
                            ]
                          }
                        }
                      ]
                    }
                  }]
                }
            """.trimIndent(),
            offsetMs = 120_000L
        )
        assertEquals(2, segs.size)
        assertEquals("spk_1", segs[0].speakerId)
        assertEquals("First point", segs[0].text)
        assertEquals(120_100L, segs[0].startMs)
        assertEquals(120_800L, segs[0].endMs)
        assertEquals("spk_2", segs[1].speakerId)
        assertEquals(121_000L, segs[1].startMs)
    }

    @Test
    fun `summary generator uses AssemblyAI LLM Gateway and parses fenced JSON`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "choices": [{
                    "message": {
                      "content": "```json\n{\"title\":\"Product Roadmap Sync\",\"bullets\":[\"Ship v2.0\",\"Add Drive backup\"]}\n```"
                    }
                  }]
                }
                """.trimIndent()
            )
        )

        val xorBox = object : CryptoBox {
            override fun encrypt(plaintext: ByteArray) = ByteArray(plaintext.size) { (plaintext[it].toInt() xor 0x5A).toByte() }
            override fun decrypt(ciphertext: ByteArray) = ByteArray(ciphertext.size) { (ciphertext[it].toInt() xor 0x5A).toByte() }
        }
        val creds = SecureCredentialsStore(File(tempDir, "creds.enc"), xorBox)
        creds.setApiKey(TranscriptionProvider.ASSEMBLY_AI, "aai-test")

        val dg = DeepgramClient(httpClient = client, baseUrl = server.url("/").toString())
        val tx = dg.parseResponse(
            """
            {"results":{"utterances":[{"speaker":0,"start":0,"end":5,"transcript":"We need to ship LoopRec v2.0 and add Google Drive backup support this week."}]}}
            """.trimIndent()
        )
        val generator = SummaryGenerator(
            httpClient = client,
            assemblyGatewayBaseUrl = server.url("/").toString()
        )
        val summary = generator.generate(
            transcript = tx,
            activeProvider = TranscriptionProvider.ASSEMBLY_AI,
            summaryProvider = SummaryProvider.AUTO,
            credentialsStore = creds
        )
        val req = server.takeRequest()
        assertEquals("/v1/chat/completions", req.path)
        assertEquals("aai-test", req.getHeader("Authorization"))
        assertNotNull(summary)
        assertEquals("Product Roadmap Sync", summary?.title)
        assertEquals(listOf("Ship v2.0", "Add Drive backup"), summary?.bullets)
    }
}
