package com.basilyok.looprec.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.basilyok.looprec.LoopRecApplication
import com.basilyok.looprec.audio.ClipPlaybackController
import com.basilyok.looprec.data.CredentialsSummary
import com.basilyok.looprec.model.AudioQualityPreset
import com.basilyok.looprec.model.ClipSearchHit
import com.basilyok.looprec.model.KnownSpeakerProfile
import com.basilyok.looprec.model.LoopSettings
import com.basilyok.looprec.model.SavedClip
import com.basilyok.looprec.model.SummaryProvider
import com.basilyok.looprec.model.TranscriptExportFormat
import com.basilyok.looprec.model.TranscriptionProvider
import com.basilyok.looprec.model.TranscriptionStatus
import com.basilyok.looprec.service.LoopRecordingService
import com.basilyok.looprec.service.RecorderRuntimeState
import com.basilyok.looprec.sync.DriveAuthOutcome
import com.basilyok.looprec.sync.SyncUiStatus
import com.basilyok.looprec.update.AppUpdateInfo
import com.basilyok.looprec.update.UpdateUiState
import com.basilyok.looprec.util.FormattingUtils
import com.basilyok.looprec.voiceprint.VoiceprintModelManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as LoopRecApplication
    private val settingsRepository = app.settingsRepository
    private val savedClipsRepository = app.savedClipsRepository
    private val credentialsStore = app.secureCredentialsStore
    private val knownSpeakersRepository = app.knownSpeakersRepository
    private val voiceprintModelManager = app.voiceprintModelManager
    private val voiceprintEngine = app.speakerVoiceprintEngine
    private val driveAuthManager = app.googleDriveAuthManager
    private val syncEngine = app.syncEngine
    private val scheduler = app.cloudWorkScheduler
    private val appUpdateManager = app.appUpdateManager
    private val playbackController = ClipPlaybackController(viewModelScope)

    val settings: StateFlow<LoopSettings> = settingsRepository.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = LoopSettings()
    )

    val recorderSnapshot: StateFlow<RecorderRuntimeState.Snapshot> = RecorderRuntimeState.snapshot
    val events: SharedFlow<RecorderRuntimeState.Event> = RecorderRuntimeState.events
    val savedClips: StateFlow<List<SavedClip>> = savedClipsRepository.clipsFlow
    val playbackState: StateFlow<ClipPlaybackController.PlaybackState> = playbackController.state
    val credentialsSummary: StateFlow<CredentialsSummary> = credentialsStore.credentialsFlow
    val knownSpeakers: StateFlow<List<KnownSpeakerProfile>> = knownSpeakersRepository.profilesFlow
    val voiceprintModelState: StateFlow<VoiceprintModelManager.ModelState> = voiceprintModelManager.state
    val syncStatus: StateFlow<SyncUiStatus> = syncEngine.status
    val updateState: StateFlow<UpdateUiState> = appUpdateManager.state

    private val _autoInstallEvents = MutableSharedFlow<File>(extraBufferCapacity = 1)
    val autoInstallEvents: SharedFlow<File> = _autoInstallEvents.asSharedFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    val searchHits: StateFlow<List<ClipSearchHit>> = combine(savedClips, _searchQuery) { clips, q ->
        savedClipsRepository.searchClips(q, clips)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = emptyList()
    )

    private val _downloadingClipIds = MutableStateFlow<Set<String>>(emptySet())
    val downloadingClipIds: StateFlow<Set<String>> = _downloadingClipIds.asStateFlow()

    private var lastForegroundPullMs: Long = 0L
    private var lastAutoUpdateCheckMs: Long = 0L
    private var updateDownloadJob: Job? = null

    init {
        viewModelScope.launch {
            savedClipsRepository.refresh()
        }
        driveAuthManager.setPkceCompletionListener { res ->
            viewModelScope.launch {
                res.fold(
                    onSuccess = { token -> finishDriveConnected(token) },
                    onFailure = { err -> emitMessage(err.message ?: "Google Drive sign-in failed.") }
                )
            }
        }
    }

    fun onAppForegrounded() {
        val now = System.currentTimeMillis()
        if (now - lastForegroundPullMs >= 60_000L) {
            val s = settings.value
            if (s.googleDriveSyncEnabled || (s.safSyncEnabled && s.safTreeUri.isNotBlank())) {
                lastForegroundPullMs = now
                scheduler.enqueuePullAll()
            }
        }

        if (lastAutoUpdateCheckMs == 0L || now - lastAutoUpdateCheckMs >= AUTO_UPDATE_CHECK_COOLDOWN_MS) {
            lastAutoUpdateCheckMs = now
            viewModelScope.launch {
                val persisted = settingsRepository.settingsFlow.first()
                if (persisted.autoCheckUpdatesOnLaunch) {
                    appUpdateManager.checkForUpdates(
                        manual = false,
                        skippedVersionTag = persisted.skippedUpdateVersionTag
                    )
                }
            }
        }
    }

    // ---- GitHub App Updates ----
    fun setAutoCheckUpdatesOnLaunch(enabled: Boolean) = viewModelScope.launch {
        settingsRepository.setAutoCheckUpdatesOnLaunch(enabled)
        if (enabled) {
            appUpdateManager.checkForUpdates(
                manual = false,
                skippedVersionTag = settings.value.skippedUpdateVersionTag
            )
        }
    }

    fun checkForUpdatesManually() = viewModelScope.launch {
        val res = appUpdateManager.checkForUpdates(manual = true)
        res.fold(
            onSuccess = { info ->
                if (info == null) {
                    emitMessage("LoopRec is up to date.")
                } else {
                    settingsRepository.setSkippedUpdateVersionTag("")
                }
            },
            onFailure = { err ->
                emitMessage(err.message ?: "Could not check GitHub for updates.")
            }
        )
    }

    fun downloadAndInstallUpdate(info: AppUpdateInfo) {
        if (updateDownloadJob?.isActive == true) return
        updateDownloadJob = viewModelScope.launch {
            val res = appUpdateManager.downloadUpdate(info)
            res.onSuccess { apkFile ->
                if (appUpdateManager.canRequestPackageInstalls(app)) {
                    appUpdateManager.markAwaitingInstallPermission(false)
                    _autoInstallEvents.tryEmit(apkFile)
                } else {
                    appUpdateManager.markAwaitingInstallPermission(true)
                }
            }
        }
    }

    fun cancelUpdateDownload() {
        updateDownloadJob?.cancel()
        updateDownloadJob = null
    }

    fun dismissUpdatePromptForSession() {
        appUpdateManager.dismissPromptForSession()
    }

    fun reopenUpdatePrompt() {
        appUpdateManager.reopenPromptIfAvailable()
    }

    fun skipUpdateVersion(tagName: String) = viewModelScope.launch {
        settingsRepository.setSkippedUpdateVersionTag(tagName)
        appUpdateManager.dismissPromptForSession()
        emitMessage("Skipped $tagName (you can still install it anytime in Settings → App Updates).")
    }

    fun canRequestPackageInstalls(): Boolean = appUpdateManager.canRequestPackageInstalls(app)

    fun buildUnknownSourcesSettingsIntent(): Intent =
        appUpdateManager.buildUnknownSourcesSettingsIntent(app)

    fun buildInstallApkIntent(apkFile: File): Intent {
        appUpdateManager.markAwaitingInstallPermission(false)
        return appUpdateManager.buildInstallApkIntent(app, apkFile)
    }

    companion object {
        private const val AUTO_UPDATE_CHECK_COOLDOWN_MS = 15L * 60L * 1_000L
    }

    // ---- Loop recorder controls ----
    fun startLoopRecording() {
        RecorderRuntimeState.clearError()
        LoopRecordingService.startRecording(app)
    }

    fun stopLoopRecording() = LoopRecordingService.stopRecording(app)
    fun saveCurrentLoop() = LoopRecordingService.saveCurrentLoop(app)
    fun saveAndKeepRecording() = LoopRecordingService.startExtendedClip(app)
    fun finishExtendedClip() = LoopRecordingService.finishExtendedClip(app)
    fun discardExtendedClip() = LoopRecordingService.discardExtendedClip(app)
    fun clearLoopBuffer() = LoopRecordingService.clearBuffer(app)
    fun dismissError() = RecorderRuntimeState.clearError()

    // ---- Loop & battery settings ----
    fun setLoopDurationSeconds(seconds: Int) = viewModelScope.launch {
        settingsRepository.setLoopDurationSeconds(seconds)
    }

    fun setQualityPreset(preset: AudioQualityPreset) = viewModelScope.launch {
        settingsRepository.setQualityPreset(preset)
    }

    fun setEcoCoalescedReads(enabled: Boolean) = viewModelScope.launch {
        settingsRepository.setEcoCoalescedReads(enabled)
    }

    fun setShowLiveLevelMeter(enabled: Boolean) = viewModelScope.launch {
        settingsRepository.setShowLiveLevelMeter(enabled)
    }

    fun setAutoStopOnLowBattery(enabled: Boolean) = viewModelScope.launch {
        settingsRepository.setAutoStopOnLowBattery(enabled)
    }

    fun setAutoSaveOnLowBatteryStop(enabled: Boolean) = viewModelScope.launch {
        settingsRepository.setAutoSaveOnLowBatteryStop(enabled)
    }

    fun setOledPureBlackDark(enabled: Boolean) = viewModelScope.launch {
        settingsRepository.setOledPureBlackDark(enabled)
    }

    // ---- Transcription, AI summary & voiceprint settings ----
    fun setTranscriptionEnabled(enabled: Boolean) = viewModelScope.launch {
        settingsRepository.setTranscriptionEnabled(enabled)
    }

    fun setAutoTranscribeOnSave(enabled: Boolean) = viewModelScope.launch {
        settingsRepository.setAutoTranscribeOnSave(enabled)
    }

    fun setTranscriptionProvider(provider: TranscriptionProvider) = viewModelScope.launch {
        settingsRepository.setTranscriptionProvider(provider)
    }

    fun saveApiKey(provider: TranscriptionProvider, rawKey: String) {
        credentialsStore.setApiKey(provider, rawKey)
        if (rawKey.isBlank()) {
            emitMessage("Cleared ${provider.title} API key.")
        } else {
            emitMessage("Saved encrypted ${provider.title} API key.")
        }
    }

    fun setTranscriptionLanguageCode(code: String) = viewModelScope.launch {
        settingsRepository.setTranscriptionLanguageCode(code)
    }

    fun setAiSummaryEnabled(enabled: Boolean) = viewModelScope.launch {
        settingsRepository.setAiSummaryEnabled(enabled)
    }

    fun setSummaryProvider(provider: SummaryProvider) = viewModelScope.launch {
        settingsRepository.setSummaryProvider(provider)
    }

    fun setSpeakerVoiceprintsEnabled(enabled: Boolean) = viewModelScope.launch {
        settingsRepository.setSpeakerVoiceprintsEnabled(enabled)
    }

    fun downloadVoiceprintModel() = viewModelScope.launch {
        val res = voiceprintModelManager.downloadModel()
        res.fold(
            onSuccess = { emitMessage("Voice recognition model downloaded and verified.") },
            onFailure = { err -> emitMessage(err.message ?: "Voice model download failed.") }
        )
    }

    fun deleteVoiceprintModel() {
        voiceprintModelManager.deleteModel()
        emitMessage("Removed on-device voice model.")
    }

    fun renameKnownSpeaker(profileId: String, newName: String) = viewModelScope.launch {
        knownSpeakersRepository.renameSpeaker(profileId, newName)
        scheduler.enqueuePushSpeakers()
    }

    fun deleteKnownSpeaker(profileId: String) = viewModelScope.launch {
        knownSpeakersRepository.deleteSpeaker(profileId)
        scheduler.enqueuePushSpeakers()
    }

    fun transcribeClip(clip: SavedClip) {
        val provider = settings.value.transcriptionProvider
        if (credentialsStore.getApiKey(provider).isBlank()) {
            emitMessage("Add your ${provider.title} API key in Settings first.")
            return
        }
        viewModelScope.launch {
            savedClipsRepository.updateTranscriptionStatus(clip.id, TranscriptionStatus.PENDING, null)
            scheduler.enqueueTranscription(clip.id)
            emitMessage("Queued \"${clip.displayName}\" for transcription.")
        }
    }

    fun transcribeAllUntranscribed() {
        val provider = settings.value.transcriptionProvider
        if (credentialsStore.getApiKey(provider).isBlank()) {
            emitMessage("Add your ${provider.title} API key in Settings first.")
            return
        }
        val pending = savedClips.value.filter {
            it.hasLocalAudio &&
                (it.transcriptionStatus == TranscriptionStatus.NONE ||
                    it.transcriptionStatus == TranscriptionStatus.FAILED)
        }
        if (pending.isEmpty()) {
            emitMessage("All local clips are already transcribed or queued.")
            return
        }
        viewModelScope.launch {
            pending.forEach { clip ->
                savedClipsRepository.updateTranscriptionStatus(clip.id, TranscriptionStatus.PENDING, null)
                scheduler.enqueueTranscription(clip.id)
            }
            emitMessage("Queued ${pending.size} ${if (pending.size == 1) "clip" else "clips"} for transcription.")
        }
    }

    // ---- Cloud sync & network settings ----
    private val _driveSetupPromptReason = MutableStateFlow<String?>(null)
    val driveSetupPromptReason: StateFlow<String?> = _driveSetupPromptReason.asStateFlow()

    fun dismissDriveSetupPrompt() {
        _driveSetupPromptReason.value = null
    }

    fun showDriveSetupPrompt(reason: String) {
        _driveSetupPromptReason.value = reason
    }

    fun setWifiOnlyCloudJobs(enabled: Boolean) = viewModelScope.launch {
        settingsRepository.setWifiOnlyCloudJobs(enabled)
    }

    fun setRequireChargingForCloudJobs(enabled: Boolean) = viewModelScope.launch {
        settingsRepository.setRequireChargingForCloudJobs(enabled)
    }

    fun setGoogleDriveSyncEnabled(enabled: Boolean) = viewModelScope.launch {
        settingsRepository.setGoogleDriveSyncEnabled(enabled)
        if (enabled) scheduler.enqueuePullAll(expeditedIfPossible = true)
    }

    fun saveCustomOAuthCredentials(clientId: String, clientSecret: String) = viewModelScope.launch {
        val cleanId = clientId.trim()
        val cleanSecret = clientSecret.trim()
        settingsRepository.setCustomGoogleOAuthClientId(cleanId)
        if (cleanSecret.isNotEmpty() || cleanId.isEmpty()) {
            credentialsStore.setCustomOAuthClientSecret(cleanSecret)
        }
        emitMessage(
            if (cleanId.isEmpty()) "Cleared custom Google OAuth credentials."
            else "Saved Google Desktop OAuth credentials."
        )
    }

    suspend fun connectDriveWithCustomOAuth(clientId: String, clientSecret: String): DriveAuthOutcome {
        val cleanId = clientId.trim()
        val cleanSecret = clientSecret.trim()
        settingsRepository.setCustomGoogleOAuthClientId(cleanId)
        if (cleanSecret.isNotEmpty()) {
            credentialsStore.setCustomOAuthClientSecret(cleanSecret)
        }
        _driveSetupPromptReason.value = null
        return driveAuthManager.startBrowserPkceDirectly(clientIdOverride = cleanId)
    }

    suspend fun beginGoogleDriveConnect(): DriveAuthOutcome = driveAuthManager.requestInteractiveConsent()

    fun onGoogleDriveConsentResult(intent: Intent?) {
        when (val outcome = driveAuthManager.handleConsentResult(intent)) {
            is DriveAuthOutcome.Authorized -> viewModelScope.launch {
                finishDriveConnected(outcome.accessToken)
            }
            is DriveAuthOutcome.SetupRequired -> {
                _driveSetupPromptReason.value = outcome.reason
            }
            is DriveAuthOutcome.Failed -> emitMessage(outcome.message)
            else -> Unit
        }
    }

    fun onDriveAuthorizedToken(token: String) = viewModelScope.launch {
        _driveSetupPromptReason.value = null
        finishDriveConnected(token)
    }

    private suspend fun finishDriveConnected(accessToken: String) {
        _driveSetupPromptReason.value = null
        val email = driveAuthManager.fetchAccountEmail(accessToken).orEmpty()
        settingsRepository.setGoogleDriveAccountEmail(email)
        settingsRepository.setGoogleDriveSyncEnabled(true)
        emitMessage(
            if (email.isNotBlank()) "Connected Google Drive ($email)." else "Connected Google Drive."
        )
        scheduler.enqueuePullAll(expeditedIfPossible = true)
    }

    fun disconnectGoogleDrive() = viewModelScope.launch {
        driveAuthManager.disconnect()
        emitMessage("Disconnected Google Drive.")
    }

    fun onSafFolderPicked(treeUri: Uri) = viewModelScope.launch {
        runCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            app.contentResolver.takePersistableUriPermission(treeUri, flags)
            val doc = DocumentFile.fromTreeUri(app, treeUri)
            val label = doc?.name?.takeIf { it.isNotBlank() } ?: "Backup Folder"
            settingsRepository.setSafSync(enabled = true, treeUri = treeUri.toString(), displayName = label)
            emitMessage("Sync folder enabled: $label")
            scheduler.enqueuePullAll()
        }.onFailure { err ->
            emitMessage(err.message ?: "Could not access selected folder.")
        }
    }

    fun setSafSyncEnabled(enabled: Boolean) = viewModelScope.launch {
        settingsRepository.setSafSyncEnabled(enabled)
        if (enabled) scheduler.enqueuePullAll()
    }

    fun clearSafFolder() = viewModelScope.launch {
        settingsRepository.setSafSync(enabled = false, treeUri = "", displayName = "")
        emitMessage("Removed local sync folder.")
    }

    fun syncNow() {
        lastForegroundPullMs = System.currentTimeMillis()
        viewModelScope.launch {
            val res = syncEngine.syncAll()
            res.fold(
                onSuccess = { emitMessage("Cloud sync complete.") },
                onFailure = { err -> emitMessage(err.message ?: "Sync failed.") }
            )
        }
    }

    fun downloadRemoteAudio(clip: SavedClip) {
        if (clip.id in _downloadingClipIds.value) return
        _downloadingClipIds.update { it + clip.id }
        viewModelScope.launch {
            try {
                val res = syncEngine.downloadRemoteAudio(clip.id)
                res.fold(
                    onSuccess = { emitMessage("Downloaded \"${clip.displayName}\".") },
                    onFailure = { err -> emitMessage(err.message ?: "Failed to download audio.") }
                )
            } finally {
                _downloadingClipIds.update { it - clip.id }
            }
        }
    }

    fun removeLocalAudioOnly(clip: SavedClip) {
        playbackController.stopIfPlayingClip(clip.id)
        viewModelScope.launch {
            val freed = savedClipsRepository.removeLocalAudioOnly(clip.id)
            if (freed > 0L) {
                emitMessage("Freed ${FormattingUtils.formatByteSize(freed)} (copy remains in cloud).")
            } else {
                emitMessage("Back up this clip to cloud before removing the local copy.")
            }
        }
    }

    fun freeUpAllBackedUpAudio() {
        playbackController.stopAndRelease()
        viewModelScope.launch {
            val freed = savedClipsRepository.freeUpAllBackedUpAudio()
            if (freed > 0L) {
                emitMessage("Freed ${FormattingUtils.formatByteSize(freed)} of backed-up audio.")
            } else {
                emitMessage("No backed-up local audio files to free.")
            }
        }
    }

    // ---- Search ----
    fun setSearchQuery(query: String) {
        _searchQuery.value = query
    }

    // ---- Playback ----
    fun togglePlayClip(clip: SavedClip, initialSeekMs: Long? = null) {
        playbackController.togglePlayPause(clip, initialSeekMs) { errorMsg ->
            emitMessage(errorMsg)
        }
    }

    fun seekPlayback(fraction: Float) = playbackController.seekToFraction(fraction)
    fun seekPlaybackMs(positionMs: Long) = playbackController.seekToMs(positionMs)
    fun seekPlaybackDeltaMs(deltaMs: Long) = playbackController.seekByDeltaMs(deltaMs)
    fun setPlaybackSpeed(speed: Float) = playbackController.setPlaybackSpeed(speed)
    fun stopPlayback() = playbackController.stopAndRelease()

    // ---- Clip & transcript editing ----
    fun renameClip(clip: SavedClip, newName: String) = viewModelScope.launch {
        savedClipsRepository.renameClip(clip.id, newName)
        scheduler.enqueuePushClip(clip.id)
    }

    fun deleteClipLocalOnly(clip: SavedClip) {
        playbackController.stopIfPlayingClip(clip.id)
        viewModelScope.launch {
            savedClipsRepository.deleteClipLocallyOnly(clip.id)
            emitMessage(
                if (clip.isCloudBackedUp) "Removed from this device (cloud backup kept)."
                else "Deleted \"${clip.displayName}\"."
            )
        }
    }

    fun deleteClipEverywhere(clip: SavedClip) {
        playbackController.stopIfPlayingClip(clip.id)
        viewModelScope.launch {
            savedClipsRepository.markClipDeletedEverywhere(clip.id)
            scheduler.enqueuePushClip(clip.id)
            emitMessage("Deleting \"${clip.displayName}\" everywhere.")
        }
    }

    fun renameSpeaker(
        clip: SavedClip,
        speakerId: String,
        newName: String,
        rememberVoiceprint: Boolean
    ) = viewModelScope.launch {
        var enrolledProfileId: String? = null
        val transcript = clip.transcript
        if (rememberVoiceprint && transcript != null && clip.hasLocalAudio && voiceprintModelManager.isReady()) {
            val profile = voiceprintEngine.enrollSpeakerFromClip(
                audioFile = clip.file,
                transcript = transcript,
                speakerId = speakerId,
                name = newName,
                knownRepo = knownSpeakersRepository
            )
            if (profile != null) {
                enrolledProfileId = profile.id
                scheduler.enqueuePushSpeakers()
                emitMessage("Remembered ${profile.name}'s voice for future recordings.")
            }
        }
        savedClipsRepository.renameSpeakerInClip(
            clipId = clip.id,
            speakerId = speakerId,
            newName = newName,
            profileId = enrolledProfileId
        )
        settingsRepository.recordRecentSpeakerName(newName)
        scheduler.enqueuePushClip(clip.id)
    }

    fun reassignSegmentSpeaker(
        clip: SavedClip,
        segmentId: String,
        targetSpeakerId: String,
        newSpeakerDisplayName: String?
    ) = viewModelScope.launch {
        savedClipsRepository.reassignSegmentSpeaker(
            clipId = clip.id,
            segmentId = segmentId,
            targetSpeakerId = targetSpeakerId,
            newSpeakerDisplayName = newSpeakerDisplayName
        )
        scheduler.enqueuePushClip(clip.id)
    }

    fun editSegmentText(clip: SavedClip, segmentId: String, newText: String) = viewModelScope.launch {
        savedClipsRepository.editSegmentText(clip.id, segmentId, newText)
        scheduler.enqueuePushClip(clip.id)
    }

    fun acceptSpeakerSuggestion(clip: SavedClip, speakerId: String) = viewModelScope.launch {
        savedClipsRepository.acceptSpeakerSuggestion(clip.id, speakerId)
        scheduler.enqueuePushClip(clip.id)
    }

    fun dismissSpeakerSuggestion(clip: SavedClip, speakerId: String) = viewModelScope.launch {
        savedClipsRepository.dismissSpeakerSuggestion(clip.id, speakerId)
        scheduler.enqueuePushClip(clip.id)
    }

    // ---- Exports & Sharing ----
    fun exportClipToUri(clip: SavedClip, destinationUri: Uri) = viewModelScope.launch {
        savedClipsRepository.exportClipToUri(clip, destinationUri).fold(
            onSuccess = { emitMessage("Exported \"${clip.displayName}\" to device storage.") },
            onFailure = { err -> emitMessage(err.message ?: "Failed to export file.") }
        )
    }

    fun exportTranscriptToUri(
        clip: SavedClip,
        format: TranscriptExportFormat,
        destinationUri: Uri
    ) = viewModelScope.launch {
        savedClipsRepository.exportTranscriptToUri(clip, format, destinationUri).fold(
            onSuccess = { emitMessage("Saved ${format.label}.") },
            onFailure = { err -> emitMessage(err.message ?: "Failed to save transcript.") }
        )
    }

    fun buildShareIntent(clip: SavedClip): Intent = savedClipsRepository.createShareIntent(clip)

    fun buildTranscriptShareIntent(clip: SavedClip, format: TranscriptExportFormat): Intent =
        savedClipsRepository.createTranscriptShareIntent(clip, format)

    fun emitMessage(text: String) {
        RecorderRuntimeState.emitEvent(RecorderRuntimeState.Event.Message(text))
    }

    override fun onCleared() {
        driveAuthManager.setPkceCompletionListener(null)
        playbackController.stopAndRelease()
        super.onCleared()
    }
}
