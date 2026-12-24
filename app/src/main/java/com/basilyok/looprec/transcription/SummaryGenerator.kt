package com.basilyok.looprec.transcription

import com.basilyok.looprec.data.SecureCredentialsStore
import com.basilyok.looprec.model.ClipTranscript
import com.basilyok.looprec.model.SummaryProvider
import com.basilyok.looprec.model.TranscriptionProvider
import kotlinx.coroutines.Dispatchers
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
import okhttp3.RequestBody.Companion.toRequestBody

data class GeneratedSummary(
    val title: String?,
    val bullets: List<String>
)

/**
 * Generates a concise clip title and 3–5 bullet summary using Gemini, OpenAI, or
 * AssemblyAI's LLM Gateway (replacing deprecated LeMUR).
 */
class SummaryGenerator(
    private val httpClient: OkHttpClient = TranscriptionHttp.sharedClient,
    private val geminiBaseUrl: String = GeminiTranscribeClient.DEFAULT_BASE_URL,
    private val openAiBaseUrl: String = OpenAiDiarizeClient.DEFAULT_BASE_URL,
    private val assemblyGatewayBaseUrl: String = DEFAULT_ASSEMBLY_GATEWAY_URL
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun generate(
        transcript: ClipTranscript,
        activeProvider: TranscriptionProvider,
        summaryProvider: SummaryProvider,
        credentialsStore: SecureCredentialsStore
    ): GeneratedSummary? = withContext(Dispatchers.IO) {
        if (summaryProvider == SummaryProvider.DISABLED) return@withContext null
        val transcriptText = buildPromptTranscript(transcript)
        if (transcriptText.length < 30) return@withContext null

        val target = resolveSummaryTarget(summaryProvider, activeProvider, credentialsStore)
            ?: return@withContext null

        val rawContent = when (target) {
            SummaryTarget.GEMINI -> callGemini(
                apiKey = credentialsStore.getApiKey(TranscriptionProvider.GEMINI),
                transcriptText = transcriptText
            )
            SummaryTarget.OPENAI -> callOpenAiCompatible(
                url = "${openAiBaseUrl.trimEnd('/')}/v1/chat/completions",
                authHeader = "Bearer ${credentialsStore.getApiKey(TranscriptionProvider.OPENAI)}",
                model = "gpt-4o-mini",
                transcriptText = transcriptText
            )
            SummaryTarget.ASSEMBLY_AI -> {
                val key = credentialsStore.getApiKey(TranscriptionProvider.ASSEMBLY_AI)
                runCatching {
                    callOpenAiCompatible(
                        url = "${assemblyGatewayBaseUrl.trimEnd('/')}/v1/chat/completions",
                        authHeader = key,
                        model = "gemini-3.5-flash",
                        transcriptText = transcriptText
                    )
                }.getOrElse {
                    callOpenAiCompatible(
                        url = "${assemblyGatewayBaseUrl.trimEnd('/')}/v1/chat/completions",
                        authHeader = key,
                        model = "openai/gpt-5-nano",
                        transcriptText = transcriptText
                    )
                }
            }
        }

        parseSummaryJson(rawContent)
    }

    private enum class SummaryTarget { GEMINI, OPENAI, ASSEMBLY_AI }

    private fun resolveSummaryTarget(
        preferred: SummaryProvider,
        activeProvider: TranscriptionProvider,
        creds: SecureCredentialsStore
    ): SummaryTarget? {
        val hasGemini = creds.getApiKey(TranscriptionProvider.GEMINI).isNotBlank()
        val hasOpenAi = creds.getApiKey(TranscriptionProvider.OPENAI).isNotBlank()
        val hasAssembly = creds.getApiKey(TranscriptionProvider.ASSEMBLY_AI).isNotBlank()

        return when (preferred) {
            SummaryProvider.DISABLED -> null
            SummaryProvider.GEMINI -> if (hasGemini) SummaryTarget.GEMINI else null
            SummaryProvider.OPENAI -> if (hasOpenAi) SummaryTarget.OPENAI else null
            SummaryProvider.ASSEMBLY_AI -> if (hasAssembly) SummaryTarget.ASSEMBLY_AI else null
            SummaryProvider.AUTO -> when {
                activeProvider == TranscriptionProvider.GEMINI && hasGemini -> SummaryTarget.GEMINI
                activeProvider == TranscriptionProvider.OPENAI && hasOpenAi -> SummaryTarget.OPENAI
                activeProvider == TranscriptionProvider.ASSEMBLY_AI && hasAssembly -> SummaryTarget.ASSEMBLY_AI
                hasGemini -> SummaryTarget.GEMINI
                hasOpenAi -> SummaryTarget.OPENAI
                hasAssembly -> SummaryTarget.ASSEMBLY_AI
                else -> null
            }
        }
    }

    private fun callGemini(apiKey: String, transcriptText: String): String {
        val payload = buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject {
                            put("text", "$SYSTEM_PROMPT\n\nTranscript:\n$transcriptText")
                        })
                    })
                })
            })
            putJsonObject("generationConfig") {
                put("responseMimeType", "application/json")
                put("temperature", 0.2)
            }
        }
        val req = Request.Builder()
            .url("${geminiBaseUrl.trimEnd('/')}/v1beta/models/gemini-2.5-flash:generateContent")
            .header("x-goog-api-key", apiKey.trim())
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val body = httpClient.newCall(req).execute().use { resp ->
            TranscriptionHttp.requireSuccessfulBody(resp, "Gemini Summary")
        }
        val root = json.parseToJsonElement(body).jsonObject
        return root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("content")?.jsonObject?.get("parts")?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("text")?.jsonPrimitive?.content.orEmpty()
    }

    private fun callOpenAiCompatible(
        url: String,
        authHeader: String,
        model: String,
        transcriptText: String
    ): String {
        val payload = buildJsonObject {
            put("model", model)
            put("temperature", 0.2)
            putJsonObject("response_format") {
                put("type", "json_object")
            }
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", "system")
                    put("content", SYSTEM_PROMPT)
                })
                add(buildJsonObject {
                    put("role", "user")
                    put("content", transcriptText)
                })
            })
        }
        val req = Request.Builder()
            .url(url)
            .header("Authorization", authHeader)
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val body = httpClient.newCall(req).execute().use { resp ->
            TranscriptionHttp.requireSuccessfulBody(resp, "Summary")
        }
        val root = json.parseToJsonElement(body).jsonObject
        return root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.content.orEmpty()
    }

    internal fun parseSummaryJson(raw: String): GeneratedSummary? {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        if (cleaned.isEmpty()) return null
        return runCatching {
            val obj = json.parseToJsonElement(cleaned).jsonObject
            val title = obj["title"]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotEmpty() }
            val bullets = obj["bullets"]?.jsonArray
                ?.mapNotNull { it.jsonPrimitive.content.trim().takeIf { b -> b.isNotEmpty() } }
                ?.take(6)
                .orEmpty()
            if (title == null && bullets.isEmpty()) null else GeneratedSummary(title, bullets)
        }.getOrNull()
    }

    private fun buildPromptTranscript(transcript: ClipTranscript): String {
        return transcript.segments.joinToString("\n") { seg ->
            "${transcript.speakerDisplayName(seg.speakerId)}: ${seg.text.trim()}"
        }.take(28_000)
    }

    companion object {
        const val DEFAULT_ASSEMBLY_GATEWAY_URL = "https://llm-gateway.assemblyai.com"

        private const val SYSTEM_PROMPT =
            "You summarize audio transcripts for a voice recorder app. " +
                "Respond ONLY with valid JSON matching this schema: " +
                "{\"title\": \"concise 3 to 7 word title without quotes or trailing punctuation\", " +
                "\"bullets\": [\"key point 1\", \"key point 2\", \"key point 3\"]}. " +
                "Write 3 to 5 short, concrete bullet points in the same language as the transcript."
    }
}
