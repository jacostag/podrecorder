package com.podrecorder.processing

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.PI
import kotlin.math.cos

data class SampleInterval(val startSample: Long, val endSample: Long)

/**
 * Stateful Silero VAD silence trimmer running on the shared ONNX Runtime.
 * Keeps persistent LSTM state across streaming chunks, preserves natural pauses shorter than
 * [minSilenceMs], pads speech edges by [paddingMs], and applies smooth raised-cosine edge fades.
 */
class SileroVadTrimmer(
    modelFile: File,
    private val speechThreshold: Float = 0.5f,
    private val paddingMs: Int = 250,
    private val minSilenceMs: Int = 750,
) : Closeable {

    private val session: OrtSession? = if (modelFile.exists()) {
        OnnxRuntimeHolder.environment.createSession(modelFile.absolutePath, OrtSession.SessionOptions())
    } else {
        null
    }
    private var lstmState = Array(2) { Array(1) { FloatArray(128) } }
    private var streamTotalSamples = 0L
    private val streamRawIntervals = mutableListOf<SampleInterval>()
    private var streamInSpeech = false
    private var streamSpeechStart48k = 0L
    private var streamCarry16k = FloatArray(0)
    private var streamCarryStart48k = 0L

    /** Feeds a 48 kHz mono chunk directly (e.g., right after HPF/denoiser) without writing an extra WAV. */
    fun pushChunk48k(chunk: FloatArray, read: Int, isCancelled: () -> Boolean = { false }) {
        val activeSession = session
        if (activeSession != null && read > 0) {
            val frameSize = VAD_FRAME_16K
            val fresh16k = downsample48kTo16k(chunk, read)
            val samples16k = if (streamCarry16k.isEmpty()) fresh16k else streamCarry16k + fresh16k
            val basePos48k = if (streamCarry16k.isEmpty()) streamTotalSamples else streamCarryStart48k
            var offset = 0
            while (offset + frameSize <= samples16k.size) {
                if (isCancelled()) return
                val frame = samples16k.copyOfRange(offset, offset + frameSize)
                val prob = runVadFrame(activeSession, frame, lstmState) { nextState -> lstmState = nextState }
                val globalPos48k = basePos48k + offset.toLong() * 3L
                if (prob >= speechThreshold && !streamInSpeech) {
                    streamInSpeech = true
                    streamSpeechStart48k = globalPos48k
                } else if (prob < speechThreshold && streamInSpeech) {
                    streamInSpeech = false
                    streamRawIntervals.add(SampleInterval(streamSpeechStart48k, globalPos48k + frameSize * 3L))
                }
                offset += frameSize
            }
            streamCarry16k = if (offset < samples16k.size) samples16k.copyOfRange(offset, samples16k.size) else FloatArray(0)
            streamCarryStart48k = basePos48k + offset.toLong() * 3L
        }
        streamTotalSamples += read
    }

    /** Finalizes a streaming [pushChunk48k] pass and returns `(totalSamples, keepIntervals)`. */
    fun finishStream(): Pair<Long, List<SampleInterval>> {
        if (session == null) {
            return streamTotalSamples to listOf(SampleInterval(0L, streamTotalSamples))
        }
        if (streamInSpeech) {
            streamRawIntervals.add(SampleInterval(streamSpeechStart48k, streamTotalSamples))
            streamInSpeech = false
        }
        return streamTotalSamples to padAndMergeIntervals(
            streamRawIntervals,
            streamTotalSamples,
            paddingMs,
            48_000,
            minSilenceMs,
        )
    }

    /** Streams a full 48 kHz mono WAV through Silero VAD to compute global padded keep intervals. */
    fun detectKeepIntervalsForFile(
        wavFile: File,
        isCancelled: () -> Boolean = { false },
    ): Pair<Long, List<SampleInterval>> {
        WavFloatReader(wavFile).use { reader ->
            val chunk = FloatArray(48_000)
            while (true) {
                if (isCancelled()) return streamTotalSamples to emptyList()
                val read = reader.readChunk(chunk)
                if (read <= 0) break
                pushChunk48k(chunk, read, isCancelled)
            }
        }
        return finishStream()
    }

    fun detectKeepIntervals48k(
        samples48k: FloatArray,
        totalFrames48k: Int = samples48k.size,
        isCancelled: () -> Boolean = { false },
    ): List<SampleInterval> {
        val activeSession = session ?: return listOf(SampleInterval(0L, totalFrames48k.toLong()))
        val samples16k = downsample48kTo16k(samples48k, totalFrames48k)
        val rawIntervals48k = mutableListOf<SampleInterval>()

        val frameSize = VAD_FRAME_16K
        var inSpeech = false
        var start48k = 0L

        var offset = 0
        while (offset + frameSize <= samples16k.size) {
            if (isCancelled()) return emptyList()
            val frame = samples16k.copyOfRange(offset, offset + frameSize)
            val prob = runVadFrame(activeSession, frame, lstmState) { nextState -> lstmState = nextState }
            val pos48k = offset.toLong() * 3L

            if (prob >= speechThreshold && !inSpeech) {
                inSpeech = true
                start48k = pos48k
            } else if (prob < speechThreshold && inSpeech) {
                inSpeech = false
                rawIntervals48k.add(SampleInterval(start48k, pos48k + frameSize * 3L))
            }
            offset += frameSize
        }
        if (inSpeech) {
            rawIntervals48k.add(SampleInterval(start48k, totalFrames48k.toLong()))
        }
        return padAndMergeIntervals(rawIntervals48k, totalFrames48k.toLong(), paddingMs, 48_000, minSilenceMs)
    }

    private fun runVadFrame(
        activeSession: OrtSession,
        frame16k: FloatArray,
        state: Array<Array<FloatArray>>,
        onNextState: (Array<Array<FloatArray>>) -> Unit,
    ): Float {
        val env = OnnxRuntimeHolder.environment
        val inputTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(frame16k), longArrayOf(1, frame16k.size.toLong()))
        val srTensor = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(16_000L)), longArrayOf())
        val stateTensor = OnnxTensor.createTensor(env, state)
        return inputTensor.use { inp ->
            srTensor.use { sr ->
                stateTensor.use { st ->
                    val inputs = mapOf("input" to inp, "sr" to sr, "state" to st)
                    activeSession.run(inputs).use { out ->
                        @Suppress("UNCHECKED_CAST")
                        val next = out[1].value as Array<Array<FloatArray>>
                        onNextState(next)
                        @Suppress("UNCHECKED_CAST")
                        val probArr = out[0].value as Array<FloatArray>
                        probArr[0][0]
                    }
                }
            }
        }
    }

    override fun close() {
        session?.close()
    }

    companion object {
        const val VAD_FRAME_16K = 512 // 32 ms at 16 kHz
        const val FADE_SAMPLES_48K = 720 // 15 ms raised-cosine fade prevents splice clicks

        fun downsample48kTo16k(src48k: FloatArray, length: Int = src48k.size): FloatArray {
            val outLen = length / 3
            val dst = FloatArray(outLen)
            var i = 0
            while (i < outLen) {
                val base = i * 3
                dst[i] = (src48k[base] + src48k[base + 1] + src48k[base + 2]) / 3f
                i++
            }
            return dst
        }

        /** Bridges raw silence gaps shorter than [minSilenceMs], then expands kept speech intervals by [paddingMs] and merges overlaps. */
        fun padAndMergeIntervals(
            intervals: List<SampleInterval>,
            totalSamples: Long,
            paddingMs: Int,
            sampleRate: Int,
            minSilenceMs: Int = 0,
        ): List<SampleInterval> {
            if (intervals.isEmpty() || totalSamples <= 0L) return emptyList()
            val padSamples = (paddingMs.toLong() * sampleRate) / 1000L
            val minGapSamples = (minSilenceMs.toLong() * sampleRate) / 1000L
            val sorted = intervals.sortedBy { it.startSample }

            val bridged = mutableListOf(sorted.first())
            for (next in sorted.drop(1)) {
                val prev = bridged.last()
                if (next.startSample - prev.endSample <= minGapSamples) {
                    bridged[bridged.lastIndex] = SampleInterval(prev.startSample, maxOf(prev.endSample, next.endSample))
                } else {
                    bridged.add(next)
                }
            }

            val padded = bridged.map {
                SampleInterval(
                    startSample = (it.startSample - padSamples).coerceAtLeast(0L),
                    endSample = (it.endSample + padSamples).coerceAtMost(totalSamples),
                )
            }
            val merged = mutableListOf(padded.first())
            for (next in padded.drop(1)) {
                val prev = merged.last()
                if (next.startSample <= prev.endSample) {
                    merged[merged.lastIndex] = SampleInterval(prev.startSample, maxOf(prev.endSample, next.endSample))
                } else {
                    merged.add(next)
                }
            }
            return merged
        }

        /** Applies smooth 15 ms raised-cosine fades only on edges where a silence cut occurred. */
        fun applyEdgeFades(
            segment: FloatArray,
            fadeIn: Boolean = true,
            fadeOut: Boolean = true,
            fadeSamples: Int = FADE_SAMPLES_48K,
        ) {
            val n = minOf(fadeSamples, segment.size / 2)
            if (n <= 1) return
            for (i in 0 until n) {
                val gain = (0.5 * (1.0 - cos(PI * i / (n - 1)))).toFloat()
                if (fadeIn) segment[i] *= gain
                if (fadeOut) segment[segment.size - 1 - i] *= gain
            }
        }
    }
}
