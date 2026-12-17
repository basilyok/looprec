package com.basilyok.looprec.model

/**
 * User-configurable loop recorder and battery optimization settings.
 */
data class LoopSettings(
    val loopDurationSeconds: Int = DEFAULT_LOOP_SECONDS,
    val qualityPreset: AudioQualityPreset = AudioQualityPreset.BALANCED,
    val ecoCoalescedReads: Boolean = true,
    val showLiveLevelMeter: Boolean = false,
    val autoStopOnLowBattery: Boolean = true,
    val autoSaveOnLowBatteryStop: Boolean = true,
    val oledPureBlackDark: Boolean = true
) {
    val clampedLoopSeconds: Int
        get() = loopDurationSeconds.coerceIn(MIN_LOOP_SECONDS, MAX_LOOP_SECONDS)

    companion object {
        const val MIN_LOOP_SECONDS = 30
        const val MAX_LOOP_SECONDS = 3_600 // 60 minutes
        const val DEFAULT_LOOP_SECONDS = 300 // 5 minutes

        val PRESET_DURATIONS_SECONDS = listOf(
            30,     // 30s
            60,     // 1m
            120,    // 2m
            300,    // 5m
            600,    // 10m
            900,    // 15m
            1_800,  // 30m
            3_600   // 60m
        )
    }
}
