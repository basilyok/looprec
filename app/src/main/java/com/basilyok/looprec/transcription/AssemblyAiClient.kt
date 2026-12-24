package com.basilyok.looprec.transcription

import com.basilyok.looprec.model.ClipTranscript
import com.basilyok.looprec.model.SpeakerMetadata
import com.basilyok.looprec.model.TranscriptSegment
import com.basilyok.looprec.model.TranscriptWord
import com.basilyok.looprec.model.TranscriptionProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException

class AssemblyAiClient(
    private val httpClient: OkHttpClient = TranscriptionHttp.sharedClient,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val pollIntervalMs: Long = 3_000L,
    private val maxPollAttempts: Int = 300
) : TranscriptionClient {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun transcribe(
        audioFile: File,
        durationMs: Long,
        apiKey: String,
        languageCode: String
    ): ClipTranscript = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trimEnd('/')
        val trimmedKey = apiKey.trim()

        // 1. Stream raw audio to AssemblyAI upload endpoint
        val uploadReq = Request.Builder()
            .url("$cleanBase/v2/upload")
            .header("Authorization", trimmedKey)
            .header("Content-Type", "application/octet-stream")
            .post(audioFile.asRequestBody("application/octet-stream".toMediaType()))
            .build()
        val uploadBody = httpClient.newCall(uploadReq).execute().use { resp ->
            TranscriptionHttp.requireSuccessfulBody(resp, "AssemblyAI upload")
        }
        val uploadUrl = json.parseToJsonElement(uploadBody).jsonObject["upload_url"]
            ?.jsonPrimitive?.content
            ?: throw IOException("AssemblyAI upload response missing upload_url.")

        // 2. Submit async diarized transcription job
        val submitPayload = buildJsonObject {
            put("audio_url", uploadUrl)
            put("speaker_labels", true)
            if (languageCode.isBlank()) {
                put("language_detection", true)
            } else {
                put("language_code", languageCode.trim())
            }
        }
        val submitReq = Request.Builder()
            .url("$cleanBase/v2/transcript")
            .header("Authorization", trimmedKey)
            .header("Content-Type", "application/json")
            .post(submitPayload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val submitBody = httpClient.newCall(submitReq).execute().use { resp ->
            TranscriptionHttp.requireSuccessfulBody(resp, "AssemblyAI submit")
        }
        val jobId = json.parseToJsonElement(submitBody).jsonObject["id"]
            ?.jsonPrimitive?.content
            ?: throw IOException("AssemblyAI submit response missing transcript id.")

        // 3. Poll until completed or error
        var lastBody = ""
        for (attempt in 0 until maxPollAttempts) {
            if (attempt > 0) delay(pollIntervalMs)
            val pollReq = Request.Builder()
                .url("$cleanBase/v2/transcript/$jobId")
                .header("Authorization", trimmedKey)
                .get()
                .build()
            lastBody = httpClient.newCall(pollReq).execute().use { resp ->
                TranscriptionHttp.requireSuccessfulBody(resp, "AssemblyAI poll")
            }
            val obj = json.parseToJsonElement(lastBody).jsonObject
            when (obj["status"]?.jsonPrimitive?.content) {
                "completed" -> return@withContext parseCompletedTranscript(lastBody)
                "error" -> {
                    val err = obj["error"]?.jsonPrimitive?.content ?: "unknown error"
                    throw IOException("AssemblyAI transcription failed: $err")
                }
            }
        }
        throw IOException("AssemblyAI transcription timed out after ${maxPollAttempts * pollIntervalMs / 1000}s.")
    }

    internal fun parseCompletedTranscript(
        bodyText: String,
        nowEpochMs: Long = System.currentTimeMillis()
    ): ClipTranscript {
        val root = json.parseToJsonElement(bodyText).jsonObject
        val detectedLang = root["language_code"]?.jsonPrimitive?.content
        val rawToNorm = mutableMapOf<String, String>()
        val speakers = linkedMapOf<String, SpeakerMetadata>()
        val segments = mutableListOf<TranscriptSegment>()

        val utterances = root["utterances"]?.jsonArray
        if (!utterances.isNullOrEmpty()) {
            utterances.forEachIndexed { idx, elem ->
                val obj = elem.jsonObject
                val text = obj["text"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (text.isEmpty()) return@forEachIndexed
                val rawSpk = obj["speaker"]?.jsonPrimitive?.content ?: "A"
                val spkId = TranscriptionHttp.normalizeSpeakerId(rawSpk, rawToNorm, speakers)
                val startMs = obj["start"]?.jsonPrimitive?.longOrNull ?: 0L
                val endMs = obj["end"]?.jsonPrimitive?.longOrNull ?: startMs
                val words = obj["words"]?.jsonArray?.mapNotNull { wElem ->
                    val wObj = wElem.jsonObject
                    val wText = wObj["text"]?.jsonPrimitive?.content ?: return@mapNotNull null
                    TranscriptWord(
                        text = wText,
                        startMs = wObj["start"]?.jsonPrimitive?.longOrNull ?: startMs,
                        endMs = wObj["end"]?.jsonPrimitive?.longOrNull ?: endMs,
                        confidence = wObj["confidence"]?.jsonPrimitive?.doubleOrNull?.toFloat() ?: 1f
                    )
                }.orEmpty()
                segments.add(
                    TranscriptSegment(
                        id = "seg_${idx + 1}",
                        speakerId = spkId,
                        startMs = startMs,
                        endMs = maxOf(endMs, startMs),
                        text = text,
                        words = words
                    )
                )
            }
        } else {
            val fullText = root["text"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (fullText.isNotEmpty()) {
                val spkId = TranscriptionHttp.normalizeSpeakerId("A", rawToNorm, speakers)
                segments.add(
                    TranscriptSegment(
                        id = "seg_1",
                        speakerId = spkId,
                        startMs = 0L,
                        endMs = (root["audio_duration"]?.jsonPrimitive?.longOrNull ?: 0L) * 1000L,
                        text = fullText
                    )
                )
            }
        }

        return ClipTranscript(
            provider = TranscriptionProvider.ASSEMBLY_AI.id,
            detectedLanguage = detectedLang,
            segments = segments,
            speakers = speakers,
            generatedAtEpochMs = nowEpochMs,
            updatedAtEpochMs = nowEpochMs
        )
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.assemblyai.com"
    }
}
