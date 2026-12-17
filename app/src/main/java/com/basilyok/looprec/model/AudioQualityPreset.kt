package com.basilyok.looprec.model

/**
 * Audio quality presets engineered to expose the exact trade-off between
 * acoustic fidelity, rolling buffer footprint, and battery consumption.
 */
enum class AudioQualityPreset(
    val id: String,
    val title: String,
    val specsLabel: String,
    val description: String,
    val batteryImpactLabel: String,
    val sampleRateHz: Int,
    val channelCount: Int,
    val bitRateBps: Int
) {
    ECO_VOICE(
        id = "eco_voice",
        title = "Eco Voice (Low)",
        specsLabel = "16 kHz · Mono · 32 kbps AAC",
        description = "Minimizes audio HAL throughput, encoder wakeups, and slab flushes for maximum battery life.",
        batteryImpactLabel = "Lowest Battery",
        sampleRateHz = 16_000,
        channelCount = 1,
        bitRateBps = 32_000
    ),
    BALANCED(
        id = "balanced",
        title = "Balanced (Standard)",
        specsLabel = "24 kHz · Mono · 64 kbps AAC",
        description = "Clear speech and ambient room detail with low power draw.",
        batteryImpactLabel = "Low Battery",
        sampleRateHz = 24_000,
        channelCount = 1,
        bitRateBps = 64_000
    ),
    HIGH_CLARITY(
        id = "high_clarity",
        title = "High Clarity",
        specsLabel = "44.1 kHz · Mono · 96 kbps AAC",
        description = "Full-bandwidth mono capture suited for meetings, lectures, and acoustic notes.",
        batteryImpactLabel = "Moderate Battery",
        sampleRateHz = 44_100,
        channelCount = 1,
        bitRateBps = 96_000
    ),
    STUDIO_STEREO(
        id = "studio_stereo",
        title = "Studio Stereo (Max)",
        specsLabel = "48 kHz · Stereo · 128 kbps AAC",
        description = "Dual-channel full-spectrum stereo capture for music and rich environments.",
        batteryImpactLabel = "Higher Battery",
        sampleRateHz = 48_000,
        channelCount = 2,
        bitRateBps = 128_000
    );

    val estimatedBytesPerSecond: Long
        get() = (bitRateBps / 8).toLong()

    fun estimatedLoopBytes(loopDurationSeconds: Int): Long {
        return estimatedBytesPerSecond * loopDurationSeconds.coerceAtLeast(1)
    }

    val estimatedMegabytesPerMinute: Double
        get() = (estimatedBytesPerSecond * 60.0) / (1024.0 * 1024.0)

    companion object {
        fun fromId(id: String?): AudioQualityPreset {
            return entries.firstOrNull { it.id == id } ?: BALANCED
        }
    }
}
