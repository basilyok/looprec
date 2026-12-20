package com.basilyok.looprec.service

import com.basilyok.looprec.model.AudioQualityPreset
import com.basilyok.looprec.model.SavedClip
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Process-wide reactive bridge between [LoopRecordingService] and the Compose UI.
 *
 * Crucially tracks [uiVisible] so the foreground service can suspend all UI timer ticks
 * and level metering the instant the app leaves the screen, saving CPU wakeups.
 */
object RecorderRuntimeState {

    data class Snapshot(
        val isRecording: Boolean = false,
        val isSaving: Boolean = false,
        val bufferedDurationMs: Long = 0L,
        val targetLoopDurationMs: Long = 300_000L,
        val bufferedBytes: Long = 0L,
        val sealedSlabCount: Int = 0,
        val normalizedInputLevel: Float = 0f,
        val activeSampleRateHz: Int = AudioQualityPreset.BALANCED.sampleRateHz,
        val activeChannelCount: Int = AudioQualityPreset.BALANCED.channelCount,
        val activeBitRateBps: Int = AudioQualityPreset.BALANCED.bitRateBps,
        val activePreset: AudioQualityPreset = AudioQualityPreset.BALANCED,
        val lastErrorMessage: String? = null,
        val isExtendedCapture: Boolean = false,
        val extendedClipDurationMs: Long = 0L,
        val extendedPreRollMs: Long = 0L
    ) {
        val fillFraction: Float
            get() = if (targetLoopDurationMs <= 0L) 0f
            else (bufferedDurationMs.toFloat() / targetLoopDurationMs.toFloat()).coerceIn(0f, 1f)

        val isLoopFull: Boolean
            get() = isRecording && targetLoopDurationMs > 0L &&
                bufferedDurationMs >= (targetLoopDurationMs - 500L)
    }

    sealed interface Event {
        data class ClipSaved(val clip: SavedClip) : Event
        data class Message(val text: String) : Event
    }

    private val _snapshot = MutableStateFlow(Snapshot())
    val snapshot: StateFlow<Snapshot> = _snapshot.asStateFlow()

    private val _uiVisible = MutableStateFlow(false)
    val uiVisible: StateFlow<Boolean> = _uiVisible.asStateFlow()

    private val _events = MutableSharedFlow<Event>(extraBufferCapacity = 8)
    val events: SharedFlow<Event> = _events.asSharedFlow()

    fun setUiVisible(visible: Boolean) {
        _uiVisible.value = visible
    }

    fun update(transform: (Snapshot) -> Snapshot) {
        _snapshot.update(transform)
    }

    fun clearError() {
        _snapshot.update { it.copy(lastErrorMessage = null) }
    }

    fun emitEvent(event: Event) {
        _events.tryEmit(event)
    }
}
