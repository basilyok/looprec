package com.basilyok.looprec.audio

import android.media.MediaPlayer
import com.basilyok.looprec.model.SavedClip
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Lightweight audio preview player for saved M4A clips that immediately releases
 * hardware audio resources when stopped or completed.
 */
class ClipPlaybackController(private val scope: CoroutineScope) {

    data class PlaybackState(
        val activeClipId: String? = null,
        val isPlaying: Boolean = false,
        val positionMs: Long = 0L,
        val durationMs: Long = 0L
    ) {
        val progress: Float
            get() = if (durationMs <= 0L) 0f
            else (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var mediaPlayer: MediaPlayer? = null
    private var progressJob: Job? = null

    fun togglePlayPause(clip: SavedClip, onError: (String) -> Unit) {
        val current = _state.value
        if (current.activeClipId == clip.id && mediaPlayer != null) {
            val player = mediaPlayer ?: return
            if (player.isPlaying) {
                runCatching { player.pause() }
                progressJob?.cancel()
                _state.value = current.copy(
                    isPlaying = false,
                    positionMs = runCatching { player.currentPosition.toLong() }.getOrDefault(current.positionMs)
                )
            } else {
                runCatching {
                    player.start()
                    _state.value = current.copy(isPlaying = true)
                    startPositionTicker()
                }.onFailure {
                    stopAndRelease()
                    onError("Unable to resume audio playback.")
                }
            }
            return
        }

        stopAndRelease()
        if (!clip.file.exists()) {
            onError("Audio file no longer exists.")
            return
        }

        try {
            val player = MediaPlayer().apply {
                setDataSource(clip.file.absolutePath)
                setOnCompletionListener {
                    stopAndRelease()
                }
                setOnErrorListener { _, _, _ ->
                    stopAndRelease()
                    onError("Failed to play audio clip.")
                    true
                }
                prepare()
                start()
            }
            mediaPlayer = player
            val totalDuration = player.duration.toLong().takeIf { it > 0L } ?: clip.durationMs
            _state.value = PlaybackState(
                activeClipId = clip.id,
                isPlaying = true,
                positionMs = 0L,
                durationMs = totalDuration
            )
            startPositionTicker()
        } catch (t: Throwable) {
            stopAndRelease()
            onError("Could not play clip: ${t.message ?: "decoder error"}")
        }
    }

    fun seekToFraction(fraction: Float) {
        val player = mediaPlayer ?: return
        val current = _state.value
        if (current.durationMs <= 0L) return
        val targetMs = (current.durationMs * fraction.coerceIn(0f, 1f)).toLong()
        runCatching {
            player.seekTo(targetMs.toInt())
            _state.value = current.copy(positionMs = targetMs)
        }
    }

    fun stopIfPlayingClip(clipId: String) {
        if (_state.value.activeClipId == clipId) {
            stopAndRelease()
        }
    }

    fun stopAndRelease() {
        progressJob?.cancel()
        progressJob = null
        val player = mediaPlayer
        mediaPlayer = null
        if (player != null) {
            runCatching {
                if (player.isPlaying) {
                    player.stop()
                }
            }
            runCatching { player.release() }
        }
        _state.value = PlaybackState()
    }

    private fun startPositionTicker() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                val player = mediaPlayer ?: break
                val playing = runCatching { player.isPlaying }.getOrDefault(false)
                if (!playing) break
                val pos = runCatching { player.currentPosition.toLong() }.getOrDefault(0L)
                _state.value = _state.value.copy(positionMs = pos, isPlaying = true)
                delay(200L)
            }
        }
    }
}
