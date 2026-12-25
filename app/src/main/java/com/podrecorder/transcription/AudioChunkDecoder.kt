package com.podrecorder.transcription

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.podrecorder.processing.WavFloatReader
import java.io.File
import java.nio.ByteOrder
import kotlin.math.roundToLong

/**
 * Streams WAV or compressed audio (e.g. MP3) as bounded 16 kHz mono float chunks
 * so long recordings (30–90+ min) stay well within mobile heap limits.
 */
object AudioChunkDecoder {
    const val TARGET_SAMPLE_RATE = 16_000
    const val DEFAULT_CHUNK_SECONDS = 30

    /**
     * Invokes [onChunk] with `(samples16k, offsetMs, chunkDurationMs)`.
     * Stops early when [isCancelled] returns true.
     */
    fun forEachChunk16k(
        audioFile: File,
        chunkSeconds: Int = DEFAULT_CHUNK_SECONDS,
        isCancelled: () -> Boolean = { false },
        onChunk: (samples: FloatArray, offsetMs: Long, durationMs: Long) -> Unit,
    ) {
        val chunkSize = (chunkSeconds * TARGET_SAMPLE_RATE).coerceAtLeast(TARGET_SAMPLE_RATE)
        val chunkBuf = FloatArray(chunkSize)
        var chunkFill = 0
        var totalFrames16k = 0L

        fun emit(count: Int) {
            if (count <= 0) return
            val offsetMs = framesToMs(totalFrames16k, TARGET_SAMPLE_RATE)
            val durationMs = framesToMs(count.toLong(), TARGET_SAMPLE_RATE)
            val slice = if (count == chunkBuf.size) chunkBuf else chunkBuf.copyOf(count)
            onChunk(slice, offsetMs, durationMs)
            totalFrames16k += count
        }

        fun push16k(mono16k: FloatArray, count: Int) {
            var pos = 0
            while (pos < count && !isCancelled()) {
                val space = chunkBuf.size - chunkFill
                val take = minOf(space, count - pos)
                System.arraycopy(mono16k, pos, chunkBuf, chunkFill, take)
                chunkFill += take
                pos += take
                if (chunkFill == chunkBuf.size) {
                    emit(chunkFill)
                    chunkFill = 0
                }
            }
        }

        if (audioFile.extension.equals("wav", ignoreCase = true)) {
            decodeWav(audioFile, isCancelled, ::push16k)
        } else {
            decodeCompressed(audioFile, isCancelled, ::push16k)
        }

        if (!isCancelled() && chunkFill > 0) {
            emit(chunkFill)
        }
    }

    private fun decodeWav(
        wavFile: File,
        isCancelled: () -> Boolean,
        push16k: (FloatArray, Int) -> Unit,
    ) {
        WavFloatReader(wavFile).use { reader ->
            val channels = reader.channels.coerceAtLeast(1)
            val srcRate = reader.sampleRate.coerceAtLeast(1)
            val readBuf = FloatArray(4096 * channels)
            while (!isCancelled()) {
                val n = reader.readChunk(readBuf)
                if (n <= 0) break
                val frames = n / channels
                val mono16k = toMono16k(readBuf, frames, channels, srcRate)
                push16k(mono16k, mono16k.size)
            }
        }
    }

    private fun decodeCompressed(
        audioFile: File,
        isCancelled: () -> Boolean,
        push16k: (FloatArray, Int) -> Unit,
    ) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(audioFile.absolutePath)
            val trackIndex = (0 until extractor.trackCount).firstOrNull { i ->
                extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("No audio track found in ${audioFile.name}")
            val format = extractor.getTrackFormat(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME)
                ?: error("Missing MIME type for ${audioFile.name}")
            extractor.selectTrack(trackIndex)

            var srcRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else {
                TARGET_SAMPLE_RATE
            }
            var channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else {
                1
            }

            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(format, null, null, 0)
                start()
            }

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var monoScratch = FloatArray(0)

            while (!outputDone && !isCancelled()) {
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val read = extractor.readSampleData(inBuf, 0)
                        if (read < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, read, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            srcRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val shortBuf = outBuf.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val sampleCount = shortBuf.remaining()
                            if (monoScratch.size < sampleCount) monoScratch = FloatArray(sampleCount)
                            for (i in 0 until sampleCount) {
                                monoScratch[i] = shortBuf.get(i) / 32_768f
                            }
                            val frames = sampleCount / channels.coerceAtLeast(1)
                            if (frames > 0) {
                                val mono16k = toMono16k(monoScratch, frames, channels.coerceAtLeast(1), srcRate.coerceAtLeast(1))
                                push16k(mono16k, mono16k.size)
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    /** Downmixes interleaved PCM float frames to mono and linearly resamples to 16 kHz. */
    fun toMono16k(
        interleaved: FloatArray,
        frames: Int,
        channels: Int,
        srcSampleRate: Int,
    ): FloatArray {
        if (frames <= 0) return FloatArray(0)
        val ch = channels.coerceAtLeast(1)
        val mono = if (ch == 1) {
            if (frames == interleaved.size) interleaved else interleaved.copyOf(frames)
        } else {
            FloatArray(frames) { f ->
                var sum = 0f
                val base = f * ch
                for (c in 0 until ch) sum += interleaved[base + c]
                sum / ch
            }
        }
        if (srcSampleRate == TARGET_SAMPLE_RATE) return mono

        val outCount = ((frames.toLong() * TARGET_SAMPLE_RATE) / srcSampleRate).toInt().coerceAtLeast(1)
        val ratio = srcSampleRate.toDouble() / TARGET_SAMPLE_RATE.toDouble()
        return FloatArray(outCount) { i ->
            val srcPos = i * ratio
            val idx = srcPos.toInt()
            val frac = (srcPos - idx).toFloat()
            val s0 = mono[idx.coerceIn(0, frames - 1)]
            val s1 = mono[(idx + 1).coerceIn(0, frames - 1)]
            s0 + (s1 - s0) * frac
        }
    }

    fun framesToMs(frames: Long, sampleRate: Int): Long =
        ((frames * 1000.0) / sampleRate.coerceAtLeast(1)).roundToLong()

    /**
     * Converts a decoded chunk's text into a [TranscriptSegment] shifted by [offsetMs].
     * Uses token start/end timestamps when available, clamped inside the chunk window.
     */
    fun chunkResultToSegment(
        text: String,
        timestamps: FloatArray?,
        offsetMs: Long,
        chunkDurationMs: Long,
    ): TranscriptSegment? {
        val cleaned = text.trim()
        if (cleaned.isEmpty() || chunkDurationMs <= 0L) return null
        val chunkEndMs = offsetMs + chunkDurationMs
        if (timestamps != null && timestamps.size >= 2) {
            val firstSec = timestamps.first().coerceAtLeast(0f)
            val lastSec = timestamps.last().coerceAtLeast(firstSec)
            val start = (offsetMs + (firstSec * 1000f).roundToLong()).coerceIn(offsetMs, chunkEndMs)
            val end = (offsetMs + (lastSec * 1000f).roundToLong()).coerceIn(start + 1L, chunkEndMs)
            if (end > start) return TranscriptSegment(start, end, cleaned)
        }
        return TranscriptSegment(offsetMs, chunkEndMs, cleaned)
    }
}
