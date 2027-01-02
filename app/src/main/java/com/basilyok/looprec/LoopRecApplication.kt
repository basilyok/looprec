package com.basilyok.looprec

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import com.basilyok.looprec.data.KnownSpeakersRepository
import com.basilyok.looprec.data.LoopSettingsRepository
import com.basilyok.looprec.data.SavedClipsRepository
import com.basilyok.looprec.data.SecureCredentialsStore
import com.basilyok.looprec.sync.GoogleDriveApiClient
import com.basilyok.looprec.sync.GoogleDriveAuthManager
import com.basilyok.looprec.sync.SafFolderSyncClient
import com.basilyok.looprec.sync.SyncEngine
import com.basilyok.looprec.tasker.TaskerConditionProtocol
import com.basilyok.looprec.update.AppUpdateManager
import com.basilyok.looprec.voiceprint.SpeakerVoiceprintEngine
import com.basilyok.looprec.voiceprint.VoiceprintModelManager
import com.basilyok.looprec.work.CloudWorkScheduler

class LoopRecApplication : Application() {

    lateinit var settingsRepository: LoopSettingsRepository
        private set

    lateinit var savedClipsRepository: SavedClipsRepository
        private set

    lateinit var secureCredentialsStore: SecureCredentialsStore
        private set

    lateinit var knownSpeakersRepository: KnownSpeakersRepository
        private set

    lateinit var voiceprintModelManager: VoiceprintModelManager
        private set

    lateinit var speakerVoiceprintEngine: SpeakerVoiceprintEngine
        private set

    lateinit var googleDriveAuthManager: GoogleDriveAuthManager
        private set

    lateinit var syncEngine: SyncEngine
        private set

    lateinit var cloudWorkScheduler: CloudWorkScheduler
        private set

    lateinit var appUpdateManager: AppUpdateManager
        private set

    override fun onCreate() {
        super.onCreate()
        settingsRepository = LoopSettingsRepository(this)
        savedClipsRepository = SavedClipsRepository(this)
        secureCredentialsStore = SecureCredentialsStore(this)
        knownSpeakersRepository = KnownSpeakersRepository(this)
        voiceprintModelManager = VoiceprintModelManager(this)
        speakerVoiceprintEngine = SpeakerVoiceprintEngine(voiceprintModelManager)
        googleDriveAuthManager = GoogleDriveAuthManager(
            context = this,
            settingsRepository = settingsRepository,
            credentialsStore = secureCredentialsStore
        )
        syncEngine = SyncEngine(
            settingsRepository = settingsRepository,
            clipsRepository = savedClipsRepository,
            knownSpeakersRepository = knownSpeakersRepository,
            driveClient = GoogleDriveApiClient(googleDriveAuthManager),
            safClient = SafFolderSyncClient(this)
        )
        cloudWorkScheduler = CloudWorkScheduler(
            context = this,
            settingsRepository = settingsRepository,
            credentialsStore = secureCredentialsStore
        )
        appUpdateManager = AppUpdateManager(this)
        createNotificationChannels()
        TaskerConditionProtocol.startStateWatcher(this)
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
