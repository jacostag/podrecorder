package com.podrecorder.capture

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

enum class MicTestPhase { RECORDING, PLAYING }

data class MicCheckResult(
    val rmsDbfs: Float,
    val peakDbfs: Float,
    val isClipping: Boolean,
    val verdict: String,
)

/**
 * Records a short 3-second mono PCM sample from [preferredDevice] in memory (no library clutter),
 * emits live peak level + phase, then plays it back automatically.
 */
object MicTester {
    private const val SAMPLE_RATE = 48_000
    private const val DURATION_MS = 3_000L

    @SuppressLint("MissingPermission")
    suspend fun recordAndPlayback(
        preferredDevice: AudioDeviceInfo?,
        isCancelled: () -> Boolean,
        onProgress: (phase: MicTestPhase, level: Float) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(4096)
            val record = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(minBuf * 2)
                .build()
            check(record.state == AudioRecord.STATE_INITIALIZED) { "Could not open microphone" }
            if (preferredDevice != null) record.setPreferredDevice(preferredDevice)

            val captured = ByteArrayOutputStream()
            val buf = ByteArray(minBuf)
            try {
                record.startRecording()
                val startMs = System.currentTimeMillis()
                while (!isCancelled() && System.currentTimeMillis() - startMs < DURATION_MS) {
                    val read = record.read(buf, 0, buf.size)
                    if (read > 0) {
                        captured.write(buf, 0, read)
                        onProgress(MicTestPhase.RECORDING, computePeak16(buf, read))
                    }
                }
            } finally {
                runCatching { record.stop() }
                runCatching { record.release() }
            }

            if (isCancelled() || captured.size() == 0) return@runCatching

            val audioBytes = captured.toByteArray()
            val outMinBuf = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(4096)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(outMinBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            try {
                track.play()
                var offset = 0
                val chunk = 4096
                while (!isCancelled() && offset < audioBytes.size) {
                    val len = minOf(chunk, audioBytes.size - offset)
                    track.write(audioBytes, offset, len)
                    onProgress(MicTestPhase.PLAYING, computePeak16(audioBytes, offset + len, offset))
                    offset += len
                }
            } finally {
                runCatching { track.stop() }
                runCatching { track.release() }
            }
        }
    }

    /** Measures 3 seconds of ambient room noise floor and peak level without saving to disk. */
    @SuppressLint("MissingPermission")
    suspend fun measureNoiseFloor(
        preferredDevice: AudioDeviceInfo?,
        durationMs: Long = DURATION_MS,
        isCancelled: () -> Boolean = { false },
        onProgress: (progress: Float, livePeakDbfs: Float) -> Unit = { _, _ -> },
    ): Result<MicCheckResult> = withContext(Dispatchers.IO) {
        runCatching {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(4096)
            val record = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(minBuf * 2)
                .build()
            check(record.state == AudioRecord.STATE_INITIALIZED) { "Could not open microphone" }
            if (preferredDevice != null) record.setPreferredDevice(preferredDevice)

            val buf = ByteArray(minBuf)
            var sumSq = 0.0
            var totalSamples = 0L
            var maxPeak = 0f
            try {
                record.startRecording()
                val startMs = System.currentTimeMillis()
                while (!isCancelled()) {
                    val elapsed = System.currentTimeMillis() - startMs
                    if (elapsed >= durationMs) break
                    val read = record.read(buf, 0, buf.size)
                    if (read > 0) {
                        var chunkMax = 0
                        var i = 0
                        while (i + 1 < read) {
                            val s = ((buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)).toShort().toInt()
                            val norm = s / 32_768.0
                            sumSq += norm * norm
                            totalSamples++
                            val mag = abs(s)
                            if (mag > chunkMax) chunkMax = mag
                            i += 2
                        }
                        val chunkPeak = (chunkMax / 32_768f).coerceIn(0f, 1f)
                        if (chunkPeak > maxPeak) maxPeak = chunkPeak
                        onProgress((elapsed.toFloat() / durationMs).coerceIn(0f, 1f), toDbfs(chunkPeak))
                    }
                }
            } finally {
                runCatching { record.stop() }
                runCatching { record.release() }
            }

            check(!isCancelled()) { "Mic check cancelled" }
            val rms = if (totalSamples > 0) sqrt(sumSq / totalSamples).toFloat() else 0f
            classifyNoiseFloor(toDbfs(rms), toDbfs(maxPeak))
        }
    }

    fun classifyNoiseFloor(rmsDbfs: Float, peakDbfs: Float): MicCheckResult {
        val clipping = peakDbfs >= -1.0f
        val verdict = when {
            clipping -> "Too hot — clipping detected"
            rmsDbfs > -42.0f -> "Noisy room — consider moving or enabling denoiser"
            else -> "Good — clean noise floor"
        }
        return MicCheckResult(
            rmsDbfs = rmsDbfs,
            peakDbfs = peakDbfs,
            isClipping = clipping,
            verdict = verdict,
        )
    }

    private fun toDbfs(linear: Float): Float =
        if (linear <= 1e-5f) -96f else (20f * log10(linear)).coerceIn(-96f, 0f)

    private fun computePeak16(buf: ByteArray, end: Int, start: Int = 0): Float {
        var maxAbs = 0
        var i = start
        while (i + 1 < end) {
            val sample = ((buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)).toShort().toInt()
            val mag = abs(sample)
            if (mag > maxAbs) maxAbs = mag
            i += 2
        }
        return (maxAbs / 32_768f).coerceIn(0f, 1f)
    }
}
