package com.basilyok.looprec.audio

import android.media.MediaPlayer
import android.media.PlaybackParams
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
 * Lightweight audio player for saved M4A clips with speed control, millisecond seeking,
 * and 80ms position updates strictly while playing (0 Hz when paused/stopped).
 */
class ClipPlaybackController(private val scope: CoroutineScope) {

    data class PlaybackState(
        val activeClipId: String? = null,
        val isPlaying: Boolean = false,
        val positionMs: Long = 0L,
        val durationMs: Long = 0L,
        val playbackSpeed: Float = 1.0f
    ) {
        val progress: Float
            get() = if (durationMs <= 0L) 0f
            else (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    private var mediaPlayer: MediaPlayer? = null
    private var progressJob: Job? = null

    fun togglePlayPause(
        clip: SavedClip,
        initialSeekMs: Long? = null,
        onError: (String) -> Unit
    ) {
        val current = _state.value
        if (current.activeClipId == clip.id && mediaPlayer != null) {
            val player = mediaPlayer ?: return
            if (initialSeekMs != null) {
                seekToMs(initialSeekMs)
            }
            if (player.isPlaying) {
                runCatching { player.pause() }
                progressJob?.cancel()
                _state.value = current.copy(
                    isPlaying = false,
                    positionMs = initialSeekMs ?: runCatching { player.currentPosition.toLong() }
                        .getOrDefault(current.positionMs)
                )
            } else {
                runCatching {
                    applyPlaybackSpeed(player, current.playbackSpeed)
                    player.start()
                    _state.value = _state.value.copy(isPlaying = true)
                    startPositionTicker()
                }.onFailure {
                    stopAndRelease()
                    onError("Unable to resume audio playback.")
                }
            }
            return
        }

        val preservedSpeed = current.playbackSpeed
        stopAndRelease(keepSpeed = true)
        if (!clip.file.exists()) {
            onError("Audio file is not downloaded on this device yet.")
            return
        }

        try {
            val player = MediaPlayer().apply {
                setDataSource(clip.file.absolutePath)
                setOnCompletionListener {
                    stopAndRelease(keepSpeed = true)
                }
                setOnErrorListener { _, _, _ ->
                    stopAndRelease(keepSpeed = true)
                    onError("Failed to play audio clip.")
                    true
                }
                prepare()
                if (initialSeekMs != null && initialSeekMs > 0L) {
                    val safe = initialSeekMs.coerceIn(0L, duration.toLong().coerceAtLeast(0L))
                    seekTo(safe.toInt())
                }
                applyPlaybackSpeed(this, preservedSpeed)
                start()
            }
            mediaPlayer = player
            val totalDuration = player.duration.toLong().takeIf { it > 0L } ?: clip.durationMs
            val startPos = initialSeekMs?.coerceIn(0L, totalDuration.coerceAtLeast(0L)) ?: 0L
            _state.value = PlaybackState(
                activeClipId = clip.id,
                isPlaying = true,
                positionMs = startPos,
                durationMs = totalDuration,
                playbackSpeed = preservedSpeed
            )
            startPositionTicker()
        } catch (t: Throwable) {
            stopAndRelease(keepSpeed = true)
            onError("Could not play clip: ${t.message ?: "decoder error"}")
        }
    }

    fun seekToFraction(fraction: Float) {
        val current = _state.value
        if (current.durationMs <= 0L) return
        seekToMs((current.durationMs * fraction.coerceIn(0f, 1f)).toLong())
    }

    fun seekToMs(positionMs: Long) {
        val player = mediaPlayer ?: return
        val current = _state.value
        val maxMs = current.durationMs.takeIf { it > 0L }
            ?: runCatching { player.duration.toLong() }.getOrDefault(0L)
        val targetMs = if (maxMs > 0L) positionMs.coerceIn(0L, maxMs) else positionMs.coerceAtLeast(0L)
        runCatching {
            player.seekTo(targetMs.toInt())
            _state.value = current.copy(positionMs = targetMs)
        }
    }

    fun seekByDeltaMs(deltaMs: Long) {
        val current = _state.value
        seekToMs(current.positionMs + deltaMs)
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.5f)
        _state.value = _state.value.copy(playbackSpeed = clamped)
        val player = mediaPlayer ?: return
        if (player.isPlaying) {
            applyPlaybackSpeed(player, clamped)
        }
    }

    fun stopIfPlayingClip(clipId: String) {
        if (_state.value.activeClipId == clipId) {
            stopAndRelease(keepSpeed = true)
        }
    }

    fun stopAndRelease(keepSpeed: Boolean = false) {
        val savedSpeed = if (keepSpeed) _state.value.playbackSpeed else 1.0f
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
        _state.value = PlaybackState(playbackSpeed = savedSpeed)
    }

    private fun applyPlaybackSpeed(player: MediaPlayer, speed: Float) {
        runCatching {
            val params: PlaybackParams = player.playbackParams
            params.speed = speed
            player.playbackParams = params
        }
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
                delay(80L)
            }
        }
    }

    companion object {
        val SPEED_OPTIONS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
    }
}
