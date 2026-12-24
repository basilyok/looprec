package com.basilyok.looprec.transcription

import com.basilyok.looprec.model.ClipTranscript
import com.basilyok.looprec.model.SpeakerMetadata
import com.basilyok.looprec.model.TranscriptSegment
import com.basilyok.looprec.model.TranscriptWord
import com.basilyok.looprec.model.TranscriptionProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import kotlin.math.roundToLong

class DeepgramClient(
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
        val urlBuilder = "${baseUrl.trimEnd('/')}/v1/listen".toHttpUrl().newBuilder()
            .addQueryParameter("model", "nova-3")
            .addQueryParameter("diarize", "true")
            .addQueryParameter("utterances", "true")
            .addQueryParameter("smart_format", "true")
            .addQueryParameter("punctuate", "true")

        if (languageCode.isBlank()) {
            urlBuilder.addQueryParameter("language", "multi")
        } else {
            urlBuilder.addQueryParameter("language", languageCode.trim())
        }

        val request = Request.Builder()
            .url(urlBuilder.build())
            .header("Authorization", "Token ${apiKey.trim()}")
            .header("Content-Type", "audio/mp4")
            .post(audioFile.asRequestBody("audio/mp4".toMediaType()))
            .build()

        val bodyText = httpClient.newCall(request).execute().use { response ->
            TranscriptionHttp.requireSuccessfulBody(response, "Deepgram")
        }
        parseResponse(bodyText)
    }

    internal fun parseResponse(
        bodyText: String,
        nowEpochMs: Long = System.currentTimeMillis()
    ): ClipTranscript {
        val root = json.parseToJsonElement(bodyText).jsonObject
        val results = root["results"]?.jsonObject
        val channel0 = results?.get("channels")?.jsonArray?.firstOrNull()?.jsonObject
        val detectedLang = channel0?.get("detected_language")?.jsonPrimitive?.content

        val rawToNorm = mutableMapOf<String, String>()
        val speakers = linkedMapOf<String, SpeakerMetadata>()
        val segments = mutableListOf<TranscriptSegment>()

        val utterances = results?.get("utterances")?.jsonArray
        if (!utterances.isNullOrEmpty()) {
            utterances.forEachIndexed { idx, elem ->
                val obj = elem.jsonObject
                val text = obj["transcript"]?.jsonPrimitive?.content?.trim().orEmpty()
                if (text.isEmpty()) return@forEachIndexed
                val rawSpk = obj["speaker"]?.jsonPrimitive?.intOrNull?.toString()
                    ?: obj["speaker"]?.jsonPrimitive?.content
                    ?: "0"
                val spkId = TranscriptionHttp.normalizeSpeakerId(rawSpk, rawToNorm, speakers)
                val startMs = ((obj["start"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * 1000.0).roundToLong()
                val endMs = ((obj["end"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * 1000.0).roundToLong()
                val words = obj["words"]?.jsonArray?.mapNotNull { wElem ->
                    val wObj = wElem.jsonObject
                    val wordText = wObj["punctuated_word"]?.jsonPrimitive?.content
                        ?: wObj["word"]?.jsonPrimitive?.content
                        ?: return@mapNotNull null
                    TranscriptWord(
                        text = wordText,
                        startMs = ((wObj["start"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * 1000.0).roundToLong(),
                        endMs = ((wObj["end"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * 1000.0).roundToLong(),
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
            // Fallback: group channel alternative words by consecutive speaker
            val wordsArr = channel0?.get("alternatives")?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("words")?.jsonArray.orEmpty()
            var currentSpk: String? = null
            val currentWords = mutableListOf<TranscriptWord>()

            fun flush() {
                if (currentWords.isEmpty() || currentSpk == null) return
                val id = "seg_${segments.size + 1}"
                segments.add(
                    TranscriptSegment(
                        id = id,
                        speakerId = currentSpk!!,
                        startMs = currentWords.first().startMs,
                        endMs = currentWords.last().endMs,
                        text = currentWords.joinToString(" ") { it.text },
                        words = currentWords.toList()
                    )
                )
                currentWords.clear()
            }

            for (wElem in wordsArr) {
                val wObj = wElem.jsonObject
                val text = wObj["punctuated_word"]?.jsonPrimitive?.content
                    ?: wObj["word"]?.jsonPrimitive?.content
                    ?: continue
                val rawSpk = wObj["speaker"]?.jsonPrimitive?.intOrNull?.toString()
                    ?: wObj["speaker"]?.jsonPrimitive?.content
                    ?: "0"
                val spkId = TranscriptionHttp.normalizeSpeakerId(rawSpk, rawToNorm, speakers)
                if (currentSpk != null && currentSpk != spkId) flush()
                currentSpk = spkId
                currentWords.add(
                    TranscriptWord(
                        text = text,
                        startMs = ((wObj["start"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * 1000.0).roundToLong(),
                        endMs = ((wObj["end"]?.jsonPrimitive?.doubleOrNull ?: 0.0) * 1000.0).roundToLong(),
                        confidence = wObj["confidence"]?.jsonPrimitive?.doubleOrNull?.toFloat() ?: 1f
                    )
                )
            }
            flush()
        }

        return ClipTranscript(
            provider = TranscriptionProvider.DEEPGRAM.id,
            detectedLanguage = detectedLang,
            segments = segments,
            speakers = speakers,
            generatedAtEpochMs = nowEpochMs,
            updatedAtEpochMs = nowEpochMs
        )
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.deepgram.com"
    }
}
