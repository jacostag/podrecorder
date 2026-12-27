package com.podrecorder.capture

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.nio.ByteOrder
import kotlin.math.roundToInt

data class ImportedAudio(
    val stem: String,
    val wavFile: File,
    val durationMs: Long,
)

/**
 * Decodes any Android-supported audio file (WAV, MP3, M4A, OGG, FLAC) into a canonical
 * 48 kHz mono 24-bit WAVE_FORMAT_PCM WAV via [MediaExtractor] + [MediaCodec] + [WavWriter].
 */
object AudioImporter {
    private const val TARGET_SAMPLE_RATE = 48_000
    private const val TIMEOUT_US = 10_000L

    /** Computes a lowercase hex SHA-256 digest of [file], or null if unreadable. */
    fun sha256Hex(file: File): String? = runCatching {
        if (!file.isFile) return null
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    fun importToCanonicalWav(
        context: Context,
        uri: Uri,
        recordingsDir: File,
    ): ImportedAudio {
        val rawName = queryDisplayName(context, uri) ?: "imported_${System.currentTimeMillis()}"
        val baseStem = rawName.substringBeforeLast('.')
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_')
            .ifBlank { "imported_${System.currentTimeMillis()}" }
        val uniqueStem = uniqueStem(recordingsDir, baseStem)
        val outFile = File(recordingsDir, "$uniqueStem.wav")

        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val audioTrack = (0 until extractor.trackCount).firstOrNull { idx ->
                val mime = extractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME)
                mime?.startsWith("audio/") == true
            } ?: error("No audio track found in selected file")

            extractor.selectTrack(audioTrack)
            val inputFormat = extractor.getTrackFormat(audioTrack)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME)
                ?: error("Unknown audio MIME type")

            var sampleRate = inputFormat.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, TARGET_SAMPLE_RATE)
            var channels = inputFormat.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 1).coerceAtLeast(1)
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT

            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(inputFormat, null, null, 0)
                start()
            }

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var totalOutFrames = 0L
            var phase = 0.0
            var hasPrev = false
            var prevSample = 0f

            WavWriter(outFile, sampleRate = TARGET_SAMPLE_RATE, channels = 1, bitsPerSample = 24).use { writer ->
                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(TIMEOUT_US)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)
                            val read = if (inBuf != null) extractor.readSampleData(inBuf, 0) else -1
                            if (read < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, read, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFmt = codec.outputFormat
                            sampleRate = outFmt.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
                            channels = outFmt.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channels).coerceAtLeast(1)
                            pcmEncoding = outFmt.getIntegerOrDefault(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        }
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && info.size > 0) {
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                outBuf.order(ByteOrder.LITTLE_ENDIAN)

                                val mono = decodeBufferToMonoFloat(outBuf, channels, pcmEncoding)
                                if (mono.isNotEmpty()) {
                                    val pcm24 = resampleAndPack24(
                                        mono = mono,
                                        srcRate = sampleRate,
                                        prevSample = prevSample,
                                        hasPrev = hasPrev,
                                        startPhase = phase,
                                    )
                                    prevSample = mono.last()
                                    hasPrev = true
                                    phase = pcm24.nextPhase
                                    if (pcm24.bytes.isNotEmpty()) {
                                        writer.writePcm(pcm24.bytes)
                                        totalOutFrames += pcm24.bytes.size / 3
                                    }
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                    }
                }
            }

            check(totalOutFrames > 0L) { "Selected audio file produced no samples" }
            val durationMs = (totalOutFrames * 1000L) / TARGET_SAMPLE_RATE
            return ImportedAudio(stem = uniqueStem, wavFile = outFile, durationMs = durationMs)
        } catch (t: Throwable) {
            outFile.delete()
            throw t
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun decodeBufferToMonoFloat(
        buffer: java.nio.ByteBuffer,
        channels: Int,
        pcmEncoding: Int,
    ): FloatArray {
        return when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val totalFloats = buffer.remaining() / 4
                val frames = totalFloats / channels
                FloatArray(frames) {
                    var sum = 0f
                    repeat(channels) { sum += buffer.float }
                    (sum / channels).coerceIn(-1f, 1f)
                }
            }
            else -> {
                val totalShorts = buffer.remaining() / 2
                val frames = totalShorts / channels
                FloatArray(frames) {
                    var sum = 0f
                    repeat(channels) { sum += buffer.short / 32768f }
                    (sum / channels).coerceIn(-1f, 1f)
                }
            }
        }
    }

    private class ResampleResult(val bytes: ByteArray, val nextPhase: Double)

    private fun resampleAndPack24(
        mono: FloatArray,
        srcRate: Int,
        prevSample: Float,
        hasPrev: Boolean,
        startPhase: Double,
    ): ResampleResult {
        if (srcRate == TARGET_SAMPLE_RATE) {
            val out = ByteArray(mono.size * 3)
            var w = 0
            for (s in mono) {
                w = writeS24Le(out, w, s)
            }
            return ResampleResult(out, 0.0)
        }

        val step = srcRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
        val estFrames = ((mono.size - startPhase) / step).toInt().coerceAtLeast(0) + 4
        val temp = ByteArray(estFrames * 3)
        var pos = startPhase
        var w = 0
        val lastIdx = mono.size - 1
        while (pos < mono.size) {
            val idx0 = kotlin.math.floor(pos).toInt()
            val frac = (pos - idx0).toFloat()
            val s0 = when {
                idx0 < 0 -> if (hasPrev) prevSample else mono[0]
                idx0 <= lastIdx -> mono[idx0]
                else -> mono[lastIdx]
            }
            val s1 = if (idx0 + 1 <= lastIdx && idx0 + 1 >= 0) mono[idx0 + 1] else s0
            val sample = (s0 + (s1 - s0) * frac).coerceIn(-1f, 1f)
            if (w + 3 <= temp.size) {
                w = writeS24Le(temp, w, sample)
            }
            pos += step
        }
        return ResampleResult(temp.copyOf(w), pos - mono.size)
    }

    private fun writeS24Le(dst: ByteArray, offset: Int, sample: Float): Int {
        val v = (sample.coerceIn(-1f, 1f) * 8_388_607f).roundToInt().coerceIn(-8_388_608, 8_388_607)
        dst[offset] = (v and 0xFF).toByte()
        dst[offset + 1] = ((v shr 8) and 0xFF).toByte()
        dst[offset + 2] = ((v shr 16) and 0xFF).toByte()
        return offset + 3
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    private fun uniqueStem(dir: File, base: String): String {
        var candidate = base
        var idx = 2
        while (File(dir, "$candidate.wav").exists()) {
            candidate = "${base}_$idx"
            idx++
        }
        return candidate
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, default: Int): Int =
        if (containsKey(key)) getInteger(key) else default
}
