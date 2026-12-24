package com.basilyok.looprec.model

enum class TranscriptionProvider(
    val id: String,
    val title: String,
    val modelLabel: String,
    val bestForTag: String,
    val approxCostPerHour: String,
    val approxCostPerMin: String,
    val freeTierSummary: String,
    val accuracyRating: Int,
    val diarizationRating: Int,
    val highlightModeLabel: String,
    val summaryIncludedLabel: String,
    val longClipLabel: String,
    val subtitle: String,
    val supportsNativeSummary: Boolean
) {
    ASSEMBLY_AI(
        id = "assemblyai",
        title = "AssemblyAI",
        modelLabel = "STT-3.7 / Universal-2",
        bestForTag = "Best Speakers",
        approxCostPerHour = "~\$0.23/hr",
        approxCostPerMin = "~\$0.0038/min",
        freeTierSummary = "\$50 free credit",
        accuracyRating = 5,
        diarizationRating = 5,
        highlightModeLabel = "Word highlight",
        summaryIncludedLabel = "Summaries included",
        longClipLabel = "Multi-hour native",
        subtitle = "Top-tier diarization, long audio, built-in LLM Gateway summaries",
        supportsNativeSummary = true
    ),
    GEMINI(
        id = "gemini",
        title = "Google Gemini",
        modelLabel = "gemini-transcribe-1",
        bestForTag = "Lowest Cost",
        approxCostPerHour = "~\$0.19/hr",
        approxCostPerMin = "~\$0.0032/min",
        freeTierSummary = "Free AI Studio tier",
        accuracyRating = 4,
        diarizationRating = 4,
        highlightModeLabel = "Word highlight",
        summaryIncludedLabel = "Summaries included",
        longClipLabel = "Auto-chunked (12m)",
        subtitle = "93+ languages, word timestamps, auto-chunked for >12 min clips + Flash summaries",
        supportsNativeSummary = true
    ),
    DEEPGRAM(
        id = "deepgram",
        title = "Deepgram",
        modelLabel = "Nova-3",
        bestForTag = "Fastest · \$200 Credit",
        approxCostPerHour = "~\$0.26/hr",
        approxCostPerMin = "~\$0.0043/min",
        freeTierSummary = "\$200 free credit",
        accuracyRating = 4,
        diarizationRating = 4,
        highlightModeLabel = "Word highlight",
        summaryIncludedLabel = "Optional 2nd key",
        longClipLabel = "Multi-hour native",
        subtitle = "Fast direct upload, word timestamps, strong multilingual diarization",
        supportsNativeSummary = false
    ),
    OPENAI(
        id = "openai",
        title = "OpenAI",
        modelLabel = "gpt-4o-transcribe-diarize",
        bestForTag = "Strong Context",
        approxCostPerHour = "~\$0.36/hr",
        approxCostPerMin = "~\$0.006/min",
        freeTierSummary = "Pay-as-you-go",
        accuracyRating = 5,
        diarizationRating = 4,
        highlightModeLabel = "Turn highlight",
        summaryIncludedLabel = "Summaries included",
        longClipLabel = "Auto-chunked (18 MB)",
        subtitle = "Segment-level speaker diarization + gpt-4o-mini summaries",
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
