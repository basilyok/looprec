package com.basilyok.looprec.model

/**
 * User-configurable loop recorder, battery, transcription, and cloud sync settings.
 */
data class LoopSettings(
    val loopDurationSeconds: Int = DEFAULT_LOOP_SECONDS,
    val qualityPreset: AudioQualityPreset = AudioQualityPreset.BALANCED,
    val ecoCoalescedReads: Boolean = true,
    val showLiveLevelMeter: Boolean = false,
    val autoStopOnLowBattery: Boolean = true,
    val autoSaveOnLowBatteryStop: Boolean = true,
    val oledPureBlackDark: Boolean = true,
    // Transcription & Speaker Labeling (BYOK cloud APIs)
    val transcriptionEnabled: Boolean = false,
    val autoTranscribeOnSave: Boolean = true,
    val transcriptionProvider: TranscriptionProvider = TranscriptionProvider.ASSEMBLY_AI,
    val transcriptionLanguageCode: String = "",
    val aiSummaryEnabled: Boolean = true,
    val summaryProvider: SummaryProvider = SummaryProvider.AUTO,
    val speakerVoiceprintsEnabled: Boolean = true,
    // Cloud job battery & network constraints
    val wifiOnlyCloudJobs: Boolean = true,
    val requireChargingForCloudJobs: Boolean = false,
    // Two-way backup targets
    val googleDriveSyncEnabled: Boolean = false,
    val googleDriveAccountEmail: String = "",
    val customGoogleOAuthClientId: String = "",
    val safSyncEnabled: Boolean = false,
    val safTreeUri: String = "",
    val safFolderDisplayName: String = "",
    // Recently entered speaker names for quick rename chips
    val recentSpeakerNames: List<String> = emptyList(),
    // Automatic on-open GitHub release update check preferences
    val autoCheckUpdatesOnLaunch: Boolean = true,
    val skippedUpdateVersionTag: String = ""
) {
    val clampedLoopSeconds: Int
        get() = loopDurationSeconds.coerceIn(MIN_LOOP_SECONDS, MAX_LOOP_SECONDS)

    val hasCloudFeaturesEnabled: Boolean
        get() = transcriptionEnabled || googleDriveSyncEnabled || safSyncEnabled

    companion object {
        const val MIN_LOOP_SECONDS = 30
        const val MAX_LOOP_SECONDS = 3_600 // 60 minutes
        const val DEFAULT_LOOP_SECONDS = 300 // 5 minutes
        const val MAX_RECENT_SPEAKER_NAMES = 12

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

        val COMMON_LANGUAGE_OPTIONS = listOf(
            "" to "Auto-detect (Multilingual)",
            "en" to "English",
            "es" to "Spanish",
            "fr" to "French",
            "de" to "German",
            "pt" to "Portuguese",
            "it" to "Italian",
            "ja" to "Japanese",
            "ko" to "Korean",
            "zh" to "Chinese"
        )
    }
}
