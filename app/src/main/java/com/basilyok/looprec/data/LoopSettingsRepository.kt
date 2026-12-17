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
                oledPureBlackDark = prefs[KEY_OLED_PURE_BLACK_DARK] ?: true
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

    companion object {
        private val KEY_LOOP_DURATION_SECONDS = intPreferencesKey("loop_duration_seconds")
        private val KEY_QUALITY_PRESET = stringPreferencesKey("quality_preset")
        private val KEY_ECO_COALESCED_READS = booleanPreferencesKey("eco_coalesced_reads")
        private val KEY_SHOW_LIVE_LEVEL_METER = booleanPreferencesKey("show_live_level_meter")
        private val KEY_AUTO_STOP_LOW_BATTERY = booleanPreferencesKey("auto_stop_low_battery")
        private val KEY_AUTO_SAVE_LOW_BATTERY = booleanPreferencesKey("auto_save_low_battery")
        private val KEY_OLED_PURE_BLACK_DARK = booleanPreferencesKey("oled_pure_black_dark")
    }
}
