package com.basilyok.looprec

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.basilyok.looprec.data.LoopSettingsRepository
import com.basilyok.looprec.data.SavedClipsRepository

class LoopRecApplication : Application() {

    lateinit var settingsRepository: LoopSettingsRepository
        private set

    lateinit var savedClipsRepository: SavedClipsRepository
        private set

    override fun onCreate() {
        super.onCreate()
        settingsRepository = LoopSettingsRepository(this)
        savedClipsRepository = SavedClipsRepository(this)
        createNotificationChannels()
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(NotificationManager::class.java) ?: return

        val recordingChannel = NotificationChannel(
            CHANNEL_ACTIVE_RECORDING,
            getString(R.string.notif_channel_recording_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notif_channel_recording_desc)
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
        }

        val savedChannel = NotificationChannel(
            CHANNEL_SAVED_CLIPS,
            getString(R.string.notif_channel_saved_name),
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = getString(R.string.notif_channel_saved_desc)
            enableVibration(false)
        }

        manager.createNotificationChannels(listOf(recordingChannel, savedChannel))
    }

    companion object {
        const val CHANNEL_ACTIVE_RECORDING = "looprec_active_recording"
        const val CHANNEL_SAVED_CLIPS = "looprec_saved_clips"
    }
}
