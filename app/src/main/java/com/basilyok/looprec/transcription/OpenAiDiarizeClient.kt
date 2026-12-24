package com.basilyok.looprec.transcription

import com.basilyok.looprec.audio.M4aAudioChunker
import com.basilyok.looprec.model.ClipTranscript
import com.basilyok.looprec.model.SpeakerMetadata
import com.basilyok.looprec.model.TranscriptSegment
import com.basilyok.looprec.model.TranscriptionProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import kotlin.math.roundToLong

class OpenAiDiarizeClient(
    private val chunkTempDir: File,
    private val httpClient: OkHttpClient = TranscriptionHttp.sharedClient,
    private val baseUrl: String = DEFAULT_BASE_URL
) : TranscriptionClient {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun transcribe(
        audioFile: File,
        durationMs: Long,
        apiKey: String,
        languageCode: String
    ): ClipTranscript = withContext(Dispatchers.IO) {
        val chunks = M4aAudioChunker.splitIfNeeded(
            sourceFile = audioFile,
            totalDurationMs = durationMs,
            maxChunkDurationMs = MAX_CHUNK_DURATION_MS,
            maxChunkBytes = MAX_CHUNK_BYTES,
            tempDir = chunkTempDir
        )
        try {
            val rawToNorm = mutableMapOf<String, String>()
            val speakers = linkedMapOf<String, SpeakerMetadata>()
            val allSegments = mutableListOf<TranscriptSegment>()
            var detectedLang: String? = null

            for (chunk in chunks) {
                val formBuilder = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart(
                        "file",
                        chunk.file.name,
                        chunk.file.asRequestBody("audio/mp4".toMediaType())
                    )
                    .addFormDataPart("model", "gpt-4o-transcribe-diarize")
                    .addFormDataPart("response_format", "diarized_json")
                    .addFormDataPart("chunking_strategy", "auto")

                if (languageCode.isNotBlank()) {
                    formBuilder.addFormDataPart("language", languageCode.trim().substringBefore('-'))
                }

                val request = Request.Builder()
                    .url("${baseUrl.trimEnd('/')}/v1/audio/transcriptions")
                    .header("Authorization", "Bearer ${apiKey.trim()}")
                    .post(formBuilder.build())
                    .build()

                val bodyText = httpClient.newCall(request).execute().use { resp ->
                    TranscriptionHttp.requireSuccessfulBody(resp, "OpenAI")
                }

                val (chunkLang, chunkSegments) = parseChunkResponse(
                    bodyText = bodyText,
                    offsetMs = chunk.offsetMs,
                    startIndex = allSegments.size,
                    rawToNorm = rawToNorm,
                    speakers = speakers
                )
                if (detectedLang == null && !chunkLang.isNullOrBlank()) {
                    detectedLang = chunkLang
                }
                allSegments.addAll(chunkSegments)
            }

            val now = System.currentTimeMillis()
            ClipTranscript(
                provider = TranscriptionProvider.OPENAI.id,
                detectedLanguage = detectedLang,
                segments = allSegments,
                speakers = speakers,
                generatedAtEpochMs = now,
                updatedAtEpochMs = now
            )
        } finally {
            M4aAudioChunker.cleanup(chunks)
        }
    }

    internal fun parseChunkResponse(
        bodyText: String,
        offsetMs: Long,
        startIndex: Int = 0,
        rawToNorm: MutableMap<String, String> = mutableMapOf(),
        speakers: MutableMap<String, SpeakerMetadata> = linkedMapOf()
    ): Pair<String?, List<TranscriptSegment>> {
        val root = json.parseToJsonElement(bodyText).jsonObject
        val detectedLang = root["language"]?.jsonPrimitive?.content
        val segments = mutableListOf<TranscriptSegment>()

        val segArr = root["segments"]?.jsonArray
        if (!segArr.isNullOrEmpty()) {
            segArr.forEachIndexed { idx, elem ->
                val obj = elem.jsonObject
                val text = obj["text"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (text.isEmpty()) return@forEachIndexed
                val rawSpk = obj["speaker"]?.jsonPrimitive?.content ?: "A"
                val spkId = TranscriptionHttp.normalizeSpeakerId(rawSpk, rawToNorm, speakers)
                val startMs = offsetMs + ((obj["start"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * 1000.0).roundToLong()
                val endMs = offsetMs + ((obj["end"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * 1000.0).roundToLong()
                segments.add(
                    TranscriptSegment(
                        id = "seg_${startIndex + idx + 1}",
                        speakerId = spkId,
                        startMs = startMs,
                        endMs = maxOf(endMs, startMs),
                        text = text
                        // OpenAI diarized_json does not return word timestamps; UI falls back to turn-level highlight
                    )
                )
            }
        } else {
            val fullText = root["text"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (fullText.isNotEmpty()) {
                val spkId = TranscriptionHttp.normalizeSpeakerId("A", rawToNorm, speakers)
                segments.add(
                    TranscriptSegment(
                        id = "seg_${startIndex + 1}",
                        speakerId = spkId,
                        startMs = offsetMs,
                        endMs = offsetMs,
                        text = fullText
                    )
                )
            }
        }

        return detectedLang to segments
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.openai.com"
        private const val MAX_CHUNK_BYTES = 18L * 1024L * 1024L
        private const val MAX_CHUNK_DURATION_MS = 20L * 60L * 1_000L
    }
}
