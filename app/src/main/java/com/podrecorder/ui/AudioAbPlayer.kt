package com.podrecorder.ui

import android.media.MediaPlayer
import com.podrecorder.data.RecordingEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileInputStream

enum class AudioMode { RAW, PROCESSED }

data class PlaybackState(
    val recordingId: Long? = null,
    val mode: AudioMode = AudioMode.RAW,
    val isPlaying: Boolean = false,
    val positionMs: Int = 0,
    val durationMs: Int = 0,
    val speed: Float = 1.0f,
    val errorMessage: String? = null,
) {
    companion object {
        val SPEED_OPTIONS = listOf(1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
    }
}

/**
 * Single-instance A/B player wrapping platform [MediaPlayer] for instant
 * Raw vs. Processed comparison while preserving exact playback position (clamped to target duration).
 */
class AudioAbPlayer(private val scope: CoroutineScope) {
    private var mediaPlayer: MediaPlayer? = null
    private var tickerJob: Job? = null
    private var currentPath: String? = null
    private var currentSpeed: Float = 1.0f

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    fun togglePlay(recording: RecordingEntity, preferredMode: AudioMode? = null) {
        val current = _state.value
        val desiredMode = when {
            preferredMode == AudioMode.PROCESSED && recording.processedPath != null -> AudioMode.PROCESSED
            preferredMode == AudioMode.RAW -> AudioMode.RAW
            current.recordingId == recording.id -> current.mode
            else -> AudioMode.RAW
        }
        if (current.recordingId == recording.id && mediaPlayer != null && current.mode == desiredMode) {
            val mp = mediaPlayer ?: return
            if (mp.isPlaying) {
                mp.pause()
                stopTicker()
                _state.update { it.copy(isPlaying = false, positionMs = mp.currentPosition) }
            } else {
                val dur = _state.value.durationMs
                if (dur > 0 && runCatching { mp.currentPosition >= dur - 50 }.getOrDefault(false)) {
                    runCatching { mp.seekTo(0) }
                }
                mp.start()
                applySpeedSafely(mp, currentSpeed)
                val startPos = runCatching { mp.currentPosition }.getOrDefault(0)
                _state.update { it.copy(isPlaying = true, positionMs = startPos, speed = currentSpeed) }
                startTicker()
            }
            return
        }

        val seekMs = if (current.recordingId == recording.id) current.positionMs else 0
        loadAndStart(recording, desiredMode, seekMs = seekMs, autoPlay = true)
    }

    fun switchMode(recording: RecordingEntity, newMode: AudioMode) {
        if (newMode == AudioMode.PROCESSED && recording.processedPath == null) return
        val current = _state.value
        val sameRecording = current.recordingId == recording.id
        if (sameRecording && current.mode == newMode) return

        val preservedPos = if (sameRecording) (mediaPlayer?.currentPosition ?: current.positionMs) else 0
        val wasPlaying = sameRecording && current.isPlaying
        loadAndStart(recording, newMode, seekMs = preservedPos, autoPlay = wasPlaying)
    }

    fun seekTo(positionMs: Int) {
        val mp = mediaPlayer ?: return
        val clamped = positionMs.coerceIn(0, _state.value.durationMs.coerceAtLeast(0))
        runCatching { mp.seekTo(clamped) }
        _state.update { it.copy(positionMs = clamped) }
    }

    fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 3.0f)
        currentSpeed = clamped
        val mp = mediaPlayer
        // Avoid calling setPlaybackParams while paused on Android (can auto-resume on some OEM builds).
        if (mp != null && runCatching { mp.isPlaying }.getOrDefault(false)) {
            applySpeedSafely(mp, clamped)
        }
        _state.update { it.copy(speed = clamped) }
    }

    private fun applySpeedSafely(mp: MediaPlayer, speed: Float) {
        runCatching {
            val params = mp.playbackParams
            params.speed = speed
            mp.playbackParams = params
        }
    }

    fun stopIfPlaying(recordingId: Long) {
        if (_state.value.recordingId == recordingId) release()
    }

    fun release() {
        stopTicker()
        runCatching { mediaPlayer?.stop() }
        runCatching { mediaPlayer?.release() }
        mediaPlayer = null
        currentPath = null
        _state.value = PlaybackState(speed = currentSpeed)
    }

    private fun loadAndStart(recording: RecordingEntity, mode: AudioMode, seekMs: Int, autoPlay: Boolean) {
        val path = when (mode) {
            AudioMode.RAW -> recording.rawWavPath
            AudioMode.PROCESSED -> recording.processedPath ?: return
        }
        val file = File(path)
        if (!file.exists() || file.length() == 0L) {
            _state.value = PlaybackState(
                recordingId = recording.id,
                mode = mode,
                errorMessage = "Audio file missing or empty: ${file.name}",
            )
            return
        }

        stopTicker()
        runCatching { mediaPlayer?.release() }
        mediaPlayer = null

        val mp = MediaPlayer()
        val result = runCatching {
            FileInputStream(file).use { fis ->
                mp.setDataSource(fis.fd)
            }
            mp.prepare()
            val duration = mp.duration.coerceAtLeast(0)
            val clampedSeek = seekMs.coerceIn(0, duration)
            if (clampedSeek > 0) mp.seekTo(clampedSeek)
            mp.setOnCompletionListener {
                stopTicker()
                runCatching { mp.seekTo(0) }
                _state.update { it.copy(isPlaying = false, positionMs = 0) }
            }
            if (autoPlay) {
                mp.start()
                applySpeedSafely(mp, currentSpeed)
            }
            mediaPlayer = mp
            currentPath = path
            _state.value = PlaybackState(
                recordingId = recording.id,
                mode = mode,
                isPlaying = autoPlay,
                positionMs = clampedSeek,
                durationMs = duration,
                speed = currentSpeed,
                errorMessage = null,
            )
            if (autoPlay) startTicker()
        }

        if (result.isFailure) {
            runCatching { mp.release() }
            _state.value = PlaybackState(
                recordingId = recording.id,
                mode = mode,
                errorMessage = "Cannot play ${file.name} (${file.length()} B): ${result.exceptionOrNull()?.message}",
            )
        }
    }

    private fun startTicker() {
        stopTicker()
        tickerJob = scope.launch {
            while (true) {
                val mp = mediaPlayer ?: break
                if (!runCatching { mp.isPlaying }.getOrDefault(false)) break
                _state.update { it.copy(positionMs = runCatching { mp.currentPosition }.getOrDefault(it.positionMs)) }
                delay(100L)
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }
}
