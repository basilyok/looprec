package com.basilyok.looprec.model

enum class TranscriptionProvider(
    val id: String,
    val title: String,
    val subtitle: String,
    val supportsNativeSummary: Boolean
) {
    ASSEMBLY_AI(
        id = "assemblyai",
        title = "AssemblyAI",
        subtitle = "Top-tier diarization, long audio, built-in LLM Gateway summaries",
        supportsNativeSummary = true
    ),
    DEEPGRAM(
        id = "deepgram",
        title = "Deepgram (Nova-3)",
        subtitle = "Fast direct upload, word timestamps, strong multilingual diarization",
        supportsNativeSummary = false
    ),
    OPENAI(
        id = "openai",
        title = "OpenAI (gpt-4o-transcribe-diarize)",
        subtitle = "Segment-level speaker diarization + gpt-4o-mini summaries",
        supportsNativeSummary = true
    ),
    GEMINI(
        id = "gemini",
        title = "Google Gemini (gemini-transcribe-1)",
        subtitle = "93+ languages, word timestamps, auto-chunked for >12 min clips + Flash summaries",
        supportsNativeSummary = true
    );

    companion object {
        fun fromId(id: String?): TranscriptionProvider =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: ASSEMBLY_AI
    }
}

enum class SummaryProvider(val id: String, val title: String) {
    AUTO("auto", "Auto (match active provider or available key)"),
    ASSEMBLY_AI("assemblyai", "AssemblyAI LLM Gateway"),
    GEMINI("gemini", "Google Gemini (gemini-2.5-flash)"),
    OPENAI("openai", "OpenAI (gpt-4o-mini)"),
    DISABLED("disabled", "Disabled");

    companion object {
        fun fromId(id: String?): SummaryProvider =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: AUTO
    }
}
