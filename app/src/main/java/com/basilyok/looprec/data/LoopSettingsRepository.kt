package com.basilyok.looprec.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.basilyok.looprec.model.AudioQualityPreset
import com.basilyok.looprec.model.LoopSettings
import com.basilyok.looprec.model.SummaryProvider
import com.basilyok.looprec.model.TranscriptionProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.loopSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "looprec_settings"
)

class LoopSettingsRepository(private val context: Context) {

    val settingsFlow: Flow<LoopSettings> = context.loopSettingsDataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { prefs ->
            val rawDuration = prefs[KEY_LOOP_DURATION_SECONDS] ?: LoopSettings.DEFAULT_LOOP_SECONDS
            val recentRaw = prefs[KEY_RECENT_SPEAKER_NAMES].orEmpty()
            val recentList = recentRaw
                .split('\n')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(LoopSettings.MAX_RECENT_SPEAKER_NAMES)

            LoopSettings(
                loopDurationSeconds = rawDuration.coerceIn(
                    LoopSettings.MIN_LOOP_SECONDS,
                    LoopSettings.MAX_LOOP_SECONDS
                ),
                qualityPreset = AudioQualityPreset.fromId(prefs[KEY_QUALITY_PRESET]),
                ecoCoalescedReads = prefs[KEY_ECO_COALESCED_READS] ?: true,
                showLiveLevelMeter = prefs[KEY_SHOW_LIVE_LEVEL_METER] ?: false,
                autoStopOnLowBattery = prefs[KEY_AUTO_STOP_LOW_BATTERY] ?: true,
                autoSaveOnLowBatteryStop = prefs[KEY_AUTO_SAVE_LOW_BATTERY] ?: true,
                oledPureBlackDark = prefs[KEY_OLED_PURE_BLACK_DARK] ?: true,
                transcriptionEnabled = prefs[KEY_TRANSCRIPTION_ENABLED] ?: false,
                autoTranscribeOnSave = prefs[KEY_AUTO_TRANSCRIBE_ON_SAVE] ?: true,
                transcriptionProvider = TranscriptionProvider.fromId(prefs[KEY_TRANSCRIPTION_PROVIDER]),
                transcriptionLanguageCode = prefs[KEY_TRANSCRIPTION_LANGUAGE].orEmpty(),
                aiSummaryEnabled = prefs[KEY_AI_SUMMARY_ENABLED] ?: true,
                summaryProvider = SummaryProvider.fromId(prefs[KEY_SUMMARY_PROVIDER]),
                speakerVoiceprintsEnabled = prefs[KEY_SPEAKER_VOICEPRINTS_ENABLED] ?: true,
                wifiOnlyCloudJobs = prefs[KEY_WIFI_ONLY_CLOUD_JOBS] ?: true,
                requireChargingForCloudJobs = prefs[KEY_REQUIRE_CHARGING_CLOUD_JOBS] ?: false,
                googleDriveSyncEnabled = prefs[KEY_GOOGLE_DRIVE_SYNC_ENABLED] ?: false,
                googleDriveAccountEmail = prefs[KEY_GOOGLE_DRIVE_ACCOUNT_EMAIL].orEmpty(),
                customGoogleOAuthClientId = prefs[KEY_CUSTOM_GOOGLE_OAUTH_CLIENT_ID].orEmpty(),
                safSyncEnabled = prefs[KEY_SAF_SYNC_ENABLED] ?: false,
                safTreeUri = prefs[KEY_SAF_TREE_URI].orEmpty(),
                safFolderDisplayName = prefs[KEY_SAF_FOLDER_DISPLAY_NAME].orEmpty(),
                recentSpeakerNames = recentList,
                autoCheckUpdatesOnLaunch = prefs[KEY_AUTO_CHECK_UPDATES_ON_LAUNCH] ?: true,
                skippedUpdateVersionTag = prefs[KEY_SKIPPED_UPDATE_VERSION_TAG].orEmpty()
            )
        }

    suspend fun setLoopDurationSeconds(seconds: Int) {
        val clamped = seconds.coerceIn(
            LoopSettings.MIN_LOOP_SECONDS,
            LoopSettings.MAX_LOOP_SECONDS
        )
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_LOOP_DURATION_SECONDS] = clamped
        }
    }

    suspend fun setQualityPreset(preset: AudioQualityPreset) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_QUALITY_PRESET] = preset.id
        }
    }

    suspend fun setEcoCoalescedReads(enabled: Boolean) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_ECO_COALESCED_READS] = enabled
        }
    }

    suspend fun setShowLiveLevelMeter(enabled: Boolean) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_SHOW_LIVE_LEVEL_METER] = enabled
        }
    }

    suspend fun setAutoStopOnLowBattery(enabled: Boolean) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_AUTO_STOP_LOW_BATTERY] = enabled
        }
    }

    suspend fun setAutoSaveOnLowBatteryStop(enabled: Boolean) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_AUTO_SAVE_LOW_BATTERY] = enabled
        }
    }

    suspend fun setOledPureBlackDark(enabled: Boolean) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_OLED_PURE_BLACK_DARK] = enabled
        }
    }

    suspend fun setTranscriptionEnabled(enabled: Boolean) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_TRANSCRIPTION_ENABLED] = enabled
        }
    }

    suspend fun setAutoTranscribeOnSave(enabled: Boolean) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_AUTO_TRANSCRIBE_ON_SAVE] = enabled
        }
    }

    suspend fun setTranscriptionProvider(provider: TranscriptionProvider) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_TRANSCRIPTION_PROVIDER] = provider.id
        }
    }

    suspend fun setTranscriptionLanguageCode(languageCode: String) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_TRANSCRIPTION_LANGUAGE] = languageCode.trim()
        }
    }

    suspend fun setAiSummaryEnabled(enabled: Boolean) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_AI_SUMMARY_ENABLED] = enabled
        }
    }

    suspend fun setSummaryProvider(provider: SummaryProvider) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_SUMMARY_PROVIDER] = provider.id
        }
    }

    suspend fun setSpeakerVoiceprintsEnabled(enabled: Boolean) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_SPEAKER_VOICEPRINTS_ENABLED] = enabled
        }
    }

    suspend fun setWifiOnlyCloudJobs(enabled: Boolean) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_WIFI_ONLY_CLOUD_JOBS] = enabled
        }
    }

    suspend fun setRequireChargingForCloudJobs(enabled: Boolean) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_REQUIRE_CHARGING_CLOUD_JOBS] = enabled
        }
    }

    suspend fun setGoogleDriveSyncEnabled(enabled: Boolean) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_GOOGLE_DRIVE_SYNC_ENABLED] = enabled
        }
    }

    suspend fun setGoogleDriveAccountEmail(email: String) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_GOOGLE_DRIVE_ACCOUNT_EMAIL] = email.trim()
        }
    }

    suspend fun setCustomGoogleOAuthClientId(clientId: String) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_CUSTOM_GOOGLE_OAUTH_CLIENT_ID] = clientId.trim()
        }
    }

    suspend fun setSafSync(enabled: Boolean, treeUri: String, displayName: String) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_SAF_SYNC_ENABLED] = enabled
            prefs[KEY_SAF_TREE_URI] = treeUri
            prefs[KEY_SAF_FOLDER_DISPLAY_NAME] = displayName
        }
    }

    suspend fun setSafSyncEnabled(enabled: Boolean) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_SAF_SYNC_ENABLED] = enabled
        }
    }

    suspend fun recordRecentSpeakerName(name: String) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        context.loopSettingsDataStore.edit { prefs ->
            val current = prefs[KEY_RECENT_SPEAKER_NAMES].orEmpty()
                .split('\n')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val updated = (listOf(trimmed) + current.filterNot { it.equals(trimmed, ignoreCase = true) })
                .take(LoopSettings.MAX_RECENT_SPEAKER_NAMES)
            prefs[KEY_RECENT_SPEAKER_NAMES] = updated.joinToString("\n")
        }
    }

    suspend fun setAutoCheckUpdatesOnLaunch(enabled: Boolean) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_AUTO_CHECK_UPDATES_ON_LAUNCH] = enabled
        }
    }

    suspend fun setSkippedUpdateVersionTag(tag: String) {
        context.loopSettingsDataStore.edit { prefs ->
            prefs[KEY_SKIPPED_UPDATE_VERSION_TAG] = tag.trim()
        }
    }

    companion object {
        private val KEY_LOOP_DURATION_SECONDS = intPreferencesKey("loop_duration_seconds")
        private val KEY_QUALITY_PRESET = stringPreferencesKey("quality_preset")
        private val KEY_ECO_COALESCED_READS = booleanPreferencesKey("eco_coalesced_reads")
        private val KEY_SHOW_LIVE_LEVEL_METER = booleanPreferencesKey("show_live_level_meter")
        private val KEY_AUTO_STOP_LOW_BATTERY = booleanPreferencesKey("auto_stop_low_battery")
        private val KEY_AUTO_SAVE_LOW_BATTERY = booleanPreferencesKey("auto_save_low_battery")
        private val KEY_OLED_PURE_BLACK_DARK = booleanPreferencesKey("oled_pure_black_dark")

        private val KEY_TRANSCRIPTION_ENABLED = booleanPreferencesKey("transcription_enabled")
        private val KEY_AUTO_TRANSCRIBE_ON_SAVE = booleanPreferencesKey("auto_transcribe_on_save")
        private val KEY_TRANSCRIPTION_PROVIDER = stringPreferencesKey("transcription_provider")
        private val KEY_TRANSCRIPTION_LANGUAGE = stringPreferencesKey("transcription_language")
        private val KEY_AI_SUMMARY_ENABLED = booleanPreferencesKey("ai_summary_enabled")
        private val KEY_SUMMARY_PROVIDER = stringPreferencesKey("summary_provider")
        private val KEY_SPEAKER_VOICEPRINTS_ENABLED = booleanPreferencesKey("speaker_voiceprints_enabled")

        private val KEY_WIFI_ONLY_CLOUD_JOBS = booleanPreferencesKey("wifi_only_cloud_jobs")
        private val KEY_REQUIRE_CHARGING_CLOUD_JOBS = booleanPreferencesKey("require_charging_cloud_jobs")

        private val KEY_GOOGLE_DRIVE_SYNC_ENABLED = booleanPreferencesKey("google_drive_sync_enabled")
        private val KEY_GOOGLE_DRIVE_ACCOUNT_EMAIL = stringPreferencesKey("google_drive_account_email")
        private val KEY_CUSTOM_GOOGLE_OAUTH_CLIENT_ID = stringPreferencesKey("custom_google_oauth_client_id")
        private val KEY_SAF_SYNC_ENABLED = booleanPreferencesKey("saf_sync_enabled")
        private val KEY_SAF_TREE_URI = stringPreferencesKey("saf_tree_uri")
        private val KEY_SAF_FOLDER_DISPLAY_NAME = stringPreferencesKey("saf_folder_display_name")

        private val KEY_RECENT_SPEAKER_NAMES = stringPreferencesKey("recent_speaker_names")
        private val KEY_AUTO_CHECK_UPDATES_ON_LAUNCH = booleanPreferencesKey("auto_check_updates_on_launch")
        private val KEY_SKIPPED_UPDATE_VERSION_TAG = stringPreferencesKey("skipped_update_version_tag")
    }
}
