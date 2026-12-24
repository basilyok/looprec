package com.basilyok.looprec.transcription

import com.basilyok.looprec.model.ClipTranscript
import com.basilyok.looprec.model.SpeakerMetadata
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

interface TranscriptionClient {
    suspend fun transcribe(
        audioFile: File,
        durationMs: Long,
        apiKey: String,
        languageCode: String
    ): ClipTranscript
}

object TranscriptionHttp {
    val sharedClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.MINUTES)
            .readTimeout(5, TimeUnit.MINUTES)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun requireSuccessfulBody(response: Response, providerName: String): String {
        val bodyText = response.body?.string().orEmpty()
        if (!response.isSuccessful) {
            val snippet = bodyText.take(280).replace("\n", " ").trim()
            throw IOException("$providerName API error (HTTP ${response.code}): ${snippet.ifEmpty { response.message }}")
        }
        return bodyText
    }

    fun normalizeSpeakerId(
        rawSpeaker: String,
        rawToNormalized: MutableMap<String, String>,
        speakersMap: MutableMap<String, SpeakerMetadata>
    ): String {
        val key = rawSpeaker.trim().ifEmpty { "0" }
        val existing = rawToNormalized[key]
        if (existing != null) return existing
        val index = rawToNormalized.size + 1
        val normalizedId = "spk_$index"
        rawToNormalized[key] = normalizedId
        speakersMap[normalizedId] = SpeakerMetadata(
            speakerId = normalizedId,
            displayName = "Speaker $index"
        )
        return normalizedId
    }
}
