package com.basilyok.looprec.transcription

import com.basilyok.looprec.audio.M4aAudioChunker
import com.basilyok.looprec.model.ClipTranscript
import com.basilyok.looprec.model.SpeakerMetadata
import com.basilyok.looprec.model.TranscriptSegment
import com.basilyok.looprec.model.TranscriptWord
import com.basilyok.looprec.model.TranscriptionProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import kotlin.math.roundToLong

/**
 * Google Gemini Transcribe (`gemini-transcribe-1`) client using the Files API + generateContent.
 * Automatically chunks recordings longer than 12 minutes to stay safely inside Gemini's
 * 15-minute per-request speaker diarization window.
 */
class GeminiTranscribeClient(
    private val chunkTempDir: File,
    private val httpClient: OkHttpClient = TranscriptionHttp.sharedClient,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val modelId: String = DEFAULT_MODEL_ID,
    private val pollIntervalMs: Long = 2_000L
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

            for (chunk in chunks) {
                val uploaded = uploadViaFilesApi(chunk.file, apiKey.trim())
                try {
                    waitUntilFileActive(uploaded.name, apiKey.trim())
                    val bodyText = callGenerateContent(uploaded.uri, apiKey.trim(), languageCode)
                    val chunkSegments = parseGenerateContentResponse(
                        bodyText = bodyText,
                        offsetMs = chunk.offsetMs,
                        startIndex = allSegments.size,
                        rawToNorm = rawToNorm,
                        speakers = speakers
                    )
                    allSegments.addAll(chunkSegments)
                } finally {
                    deleteRemoteFileQuietly(uploaded.name, apiKey.trim())
                }
            }

            val now = System.currentTimeMillis()
            ClipTranscript(
                provider = TranscriptionProvider.GEMINI.id,
                detectedLanguage = languageCode.ifBlank { null },
                segments = allSegments,
                speakers = speakers,
                generatedAtEpochMs = now,
                updatedAtEpochMs = now
            )
        } finally {
            M4aAudioChunker.cleanup(chunks)
        }
    }

    private data class UploadedFile(val name: String, val uri: String, val state: String?)

    private fun uploadViaFilesApi(audioFile: File, apiKey: String): UploadedFile {
        val cleanBase = baseUrl.trimEnd('/')
        val initBody = buildJsonObject {
            putJsonObject("file") {
                put("display_name", audioFile.name)
            }
        }
        val startReq = Request.Builder()
            .url("$cleanBase/upload/v1beta/files")
            .header("x-goog-api-key", apiKey)
            .header("X-Goog-Upload-Protocol", "resumable")
            .header("X-Goog-Upload-Command", "start")
            .header("X-Goog-Upload-Header-Content-Length", audioFile.length().toString())
            .header("X-Goog-Upload-Header-Content-Type", "audio/m4a")
            .header("Content-Type", "application/json")
            .post(initBody.toString().toRequestBody("application/json".toMediaType()))
            .build()

        val uploadUrl = httpClient.newCall(startReq).execute().use { resp ->
            val errBody = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("Gemini Files start error (HTTP ${resp.code}): ${errBody.take(240)}")
            }
            resp.header("X-Goog-Upload-URL")
                ?: resp.header("x-goog-upload-url")
                ?: throw IOException("Gemini Files API did not return X-Goog-Upload-URL.")
        }

        val finalizeReq = Request.Builder()
            .url(uploadUrl)
            .header("x-goog-api-key", apiKey)
            .header("X-Goog-Upload-Offset", "0")
            .header("X-Goog-Upload-Command", "upload, finalize")
            .header("Content-Type", "audio/m4a")
            .post(audioFile.asRequestBody("audio/m4a".toMediaType()))
            .build()

        val finishBody = httpClient.newCall(finalizeReq).execute().use { resp ->
            TranscriptionHttp.requireSuccessfulBody(resp, "Gemini Files upload")
        }
        val fileObj = json.parseToJsonElement(finishBody).jsonObject["file"]?.jsonObject
            ?: throw IOException("Gemini Files upload response missing file object.")
        val name = fileObj["name"]?.jsonPrimitive?.content
            ?: throw IOException("Gemini Files upload missing file name.")
        val uri = fileObj["uri"]?.jsonPrimitive?.content
            ?: throw IOException("Gemini Files upload missing file uri.")
        return UploadedFile(name = name, uri = uri, state = fileObj["state"]?.jsonPrimitive?.content)
    }

    private suspend fun waitUntilFileActive(fileName: String, apiKey: String) {
        val cleanBase = baseUrl.trimEnd('/')
        val normalizedName = fileName.trimStart('/')
        repeat(60) { attempt ->
            val req = Request.Builder()
                .url("$cleanBase/v1beta/$normalizedName")
                .header("x-goog-api-key", apiKey)
                .get()
                .build()
            val body = httpClient.newCall(req).execute().use { resp ->
                TranscriptionHttp.requireSuccessfulBody(resp, "Gemini Files status")
            }
            val state = json.parseToJsonElement(body).jsonObject["state"]?.jsonPrimitive?.content
            when (state) {
                "ACTIVE", null -> return
                "FAILED" -> throw IOException("Gemini audio processing failed for $fileName.")
                else -> if (attempt < 59) delay(pollIntervalMs)
            }
        }
    }

    private fun callGenerateContent(fileUri: String, apiKey: String, languageCode: String): String {
        val cleanBase = baseUrl.trimEnd('/')
        val payload = buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject {
                            putJsonObject("fileData") {
                                put("fileUri", fileUri)
                                put("mimeType", "audio/m4a")
                            }
                        })
                    })
                })
            })
            putJsonObject("generationConfig") {
                putJsonObject("audioTranscriptionConfig") {
                    put("diarization", true)
                    put("wordTimestamp", true)
                    put("mode", "VERBATIM")
                    if (languageCode.isNotBlank()) {
                        put("languageCodes", buildJsonArray {
                            add(kotlinx.serialization.json.JsonPrimitive(languageCode.trim()))
                        })
                    }
                }
            }
        }
        val req = Request.Builder()
            .url("$cleanBase/v1beta/models/$modelId:generateContent")
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        return httpClient.newCall(req).execute().use { resp ->
            TranscriptionHttp.requireSuccessfulBody(resp, "Gemini Transcribe")
        }
    }

    private fun deleteRemoteFileQuietly(fileName: String, apiKey: String) {
        runCatching {
            val cleanBase = baseUrl.trimEnd('/')
            val normalizedName = fileName.trimStart('/')
            val req = Request.Builder()
                .url("$cleanBase/v1beta/$normalizedName")
                .header("x-goog-api-key", apiKey)
                .delete()
                .build()
            httpClient.newCall(req).execute().close()
        }
    }

    internal fun parseGenerateContentResponse(
        bodyText: String,
        offsetMs: Long,
        startIndex: Int = 0,
        rawToNorm: MutableMap<String, String> = mutableMapOf(),
        speakers: MutableMap<String, SpeakerMetadata> = linkedMapOf()
    ): List<TranscriptSegment> {
        val root = json.parseToJsonElement(bodyText).jsonObject
        val candidates = root["candidates"]?.jsonArray.orEmpty()
        val segments = mutableListOf<TranscriptSegment>()

        var currentSpk: String? = null
        val currentWords = mutableListOf<TranscriptWord>()
        val fallbackTexts = mutableListOf<String>()

        fun flush() {
            if (currentWords.isEmpty() || currentSpk == null) return
            segments.add(
                TranscriptSegment(
                    id = "seg_${startIndex + segments.size + 1}",
                    speakerId = currentSpk!!,
                    startMs = currentWords.first().startMs,
                    endMs = maxOf(currentWords.last().endMs, currentWords.first().startMs),
                    text = currentWords.joinToString(" ") { it.text },
                    words = currentWords.toList()
                )
            )
            currentWords.clear()
        }

        for (candidate in candidates) {
            val parts = candidate.jsonObject["content"]?.jsonObject?.get("parts")?.jsonArray.orEmpty()
            for (part in parts) {
                val partObj = part.jsonObject
                val tx = partObj["audioTranscription"]?.jsonObject
                if (tx != null) {
                    val rawSpk = tx["speakerLabel"]?.jsonPrimitive?.content ?: "spk_1"
                    val spkId = TranscriptionHttp.normalizeSpeakerId(rawSpk, rawToNorm, speakers)
                    val wordsArr = tx["words"]?.jsonArray.orEmpty()
                    if (wordsArr.isNotEmpty()) {
                        for (wElem in wordsArr) {
                            val wObj = wElem.jsonObject
                            val wordText = wObj["word"]?.jsonPrimitive?.content?.trim().orEmpty()
                            if (wordText.isEmpty()) continue
                            val startMs = offsetMs + parseDurationOffsetMs(wObj["startOffset"]?.jsonPrimitive?.content)
                            val endMs = offsetMs + parseDurationOffsetMs(wObj["endOffset"]?.jsonPrimitive?.content)
                            if (currentSpk != null && currentSpk != spkId) flush()
                            currentSpk = spkId
                            currentWords.add(
                                TranscriptWord(
                                    text = wordText,
                                    startMs = startMs,
                                    endMs = maxOf(endMs, startMs)
                                )
                            )
                        }
                    } else {
                        val txt = tx["text"]?.jsonPrimitive?.content?.trim().orEmpty()
                        if (txt.isNotEmpty()) {
                            flush()
                            segments.add(
                                TranscriptSegment(
                                    id = "seg_${startIndex + segments.size + 1}",
                                    speakerId = spkId,
                                    startMs = offsetMs,
                                    endMs = offsetMs,
                                    text = txt
                                )
                            )
                        }
                    }
                } else {
                    val plainText = partObj["text"]?.jsonPrimitive?.content?.trim().orEmpty()
                    if (plainText.isNotEmpty()) fallbackTexts.add(plainText)
                }
            }
        }
        flush()

        if (segments.isEmpty() && fallbackTexts.isNotEmpty()) {
            val spkId = TranscriptionHttp.normalizeSpeakerId("spk_1", rawToNorm, speakers)
            segments.add(
                TranscriptSegment(
                    id = "seg_${startIndex + 1}",
                    speakerId = spkId,
                    startMs = offsetMs,
                    endMs = offsetMs,
                    text = fallbackTexts.joinToString("\n")
                )
            )
        }
        return segments
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
        const val DEFAULT_MODEL_ID = "gemini-transcribe-1"
        private const val MAX_CHUNK_DURATION_MS = 12L * 60L * 1_000L // Safely under 15-min diarization cap
        private const val MAX_CHUNK_BYTES = 40L * 1024L * 1024L

        internal fun parseDurationOffsetMs(raw: String?): Long {
            if (raw.isNullOrBlank()) return 0L
            val trimmed = raw.trim()
            if (trimmed.endsWith("s", ignoreCase = true)) {
                val secs = trimmed.dropLast(1).toDoubleOrNull() ?: return 0L
                return (secs * 1000.0).roundToLong()
            }
            return trimmed.toDoubleOrNull()?.let { (it * 1000.0).roundToLong() } ?: 0L
        }
    }
}
