package com.basilyok.looprec.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.basilyok.looprec.LoopRecApplication
import com.basilyok.looprec.audio.ClipPlaybackController
import com.basilyok.looprec.model.AudioQualityPreset
import com.basilyok.looprec.model.LoopSettings
import com.basilyok.looprec.model.SavedClip
import com.basilyok.looprec.service.LoopRecordingService
import com.basilyok.looprec.service.RecorderRuntimeState
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as LoopRecApplication
    private val settingsRepository = app.settingsRepository
    private val savedClipsRepository = app.savedClipsRepository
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

    init {
        viewModelScope.launch {
            savedClipsRepository.refresh()
        }
    }

    fun startLoopRecording() {
        RecorderRuntimeState.clearError()
        LoopRecordingService.startRecording(app)
    }

    fun stopLoopRecording() {
        LoopRecordingService.stopRecording(app)
    }

    fun saveCurrentLoop() {
        LoopRecordingService.saveCurrentLoop(app)
    }

    fun saveAndKeepRecording() {
        LoopRecordingService.startExtendedClip(app)
    }

    fun finishExtendedClip() {
        LoopRecordingService.finishExtendedClip(app)
    }

    fun discardExtendedClip() {
        LoopRecordingService.discardExtendedClip(app)
    }

    fun clearLoopBuffer() {
        LoopRecordingService.clearBuffer(app)
    }

    fun dismissError() {
        RecorderRuntimeState.clearError()
    }

    fun setLoopDurationSeconds(seconds: Int) {
        viewModelScope.launch {
            settingsRepository.setLoopDurationSeconds(seconds)
        }
    }

    fun setQualityPreset(preset: AudioQualityPreset) {
        viewModelScope.launch {
            settingsRepository.setQualityPreset(preset)
        }
    }

    fun setEcoCoalescedReads(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setEcoCoalescedReads(enabled)
        }
    }

    fun setShowLiveLevelMeter(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setShowLiveLevelMeter(enabled)
        }
    }

    fun setAutoStopOnLowBattery(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setAutoStopOnLowBattery(enabled)
        }
    }

    fun setAutoSaveOnLowBatteryStop(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setAutoSaveOnLowBatteryStop(enabled)
        }
    }

    fun setOledPureBlackDark(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setOledPureBlackDark(enabled)
        }
    }

    fun togglePlayClip(clip: SavedClip) {
        playbackController.togglePlayPause(clip) { errorMsg ->
            RecorderRuntimeState.emitEvent(RecorderRuntimeState.Event.Message(errorMsg))
        }
    }

    fun seekPlayback(fraction: Float) {
        playbackController.seekToFraction(fraction)
    }

    fun stopPlayback() {
        playbackController.stopAndRelease()
    }

    fun renameClip(clip: SavedClip, newName: String) {
        viewModelScope.launch {
            savedClipsRepository.renameClip(clip.id, newName)
        }
    }

    fun deleteClip(clip: SavedClip) {
        playbackController.stopIfPlayingClip(clip.id)
        viewModelScope.launch {
            savedClipsRepository.deleteClip(clip.id)
            RecorderRuntimeState.emitEvent(
                RecorderRuntimeState.Event.Message("Deleted \"${clip.displayName}\".")
            )
        }
    }

    fun exportClipToUri(clip: SavedClip, destinationUri: Uri) {
        viewModelScope.launch {
            val result = savedClipsRepository.exportClipToUri(clip, destinationUri)
            result.fold(
                onSuccess = {
                    RecorderRuntimeState.emitEvent(
                        RecorderRuntimeState.Event.Message("Exported \"${clip.displayName}\" to device storage.")
                    )
                },
                onFailure = { err ->
                    RecorderRuntimeState.emitEvent(
                        RecorderRuntimeState.Event.Message(err.message ?: "Failed to export file.")
                    )
                }
            )
        }
    }

    fun buildShareIntent(clip: SavedClip): Intent {
        return savedClipsRepository.createShareIntent(clip)
    }

    override fun onCleared() {
        playbackController.stopAndRelease()
        super.onCleared()
    }
}
