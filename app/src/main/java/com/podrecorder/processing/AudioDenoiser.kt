package com.podrecorder.processing

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Minimal contract for offline waveform speech enhancement. */
interface AudioDenoiser : Closeable {
    /** Hop size in samples at 48 kHz (480 samples = 10 ms). */
    val hopSamples: Int

    /** Enhances a bounded mono 48 kHz float32 buffer. Returns input slice unchanged if unavailable/cancelled. */
    fun denoiseBuffer(
        samples48k: FloatArray,
        length: Int = samples48k.size,
        isCancelled: () -> Boolean = { false },
    ): FloatArray
}

/** Manages the official 3-model DeepFilterNet3 ONNX bundle (`enc.onnx`, `erb_dec.onnx`, `df_dec.onnx`, `config.ini`). */
class DeepFilterNet3ModelManager(
    private val modelsRootDir: File,
) {
    fun modelDir(): File = File(modelsRootDir, MODEL_DIR_NAME)
    fun encFile(): File = File(modelDir(), "enc.onnx")
    fun erbDecFile(): File = File(modelDir(), "erb_dec.onnx")
    fun dfDecFile(): File = File(modelDir(), "df_dec.onnx")
    fun configFile(): File = File(modelDir(), "config.ini")

    fun isInstalled(): Boolean =
        encFile().exists() && erbDecFile().exists() && dfDecFile().exists()

    fun installedSizeBytes(): Long {
        val dir = modelDir()
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun deleteModel(): Boolean {
        val dir = modelDir()
        if (!dir.exists()) return true
        return dir.deleteRecursively() && !dir.exists()
    }

    /** Extracts `DeepFilterNet3_onnx.tar.gz` (handles `tmp/export/...` layout) and deletes the archive on success. */
    fun extractModelArchive(archiveFile: File): Result<Unit> = runCatching {
        require(archiveFile.exists()) { "Archive not found: ${archiveFile.name}" }
        val destDir = modelDir().apply { mkdirs() }
        val canonicalDest = destDir.canonicalPath + File.separator
        val allowedNames = setOf("enc.onnx", "erb_dec.onnx", "df_dec.onnx", "config.ini")

        TarArchiveInputStream(GzipCompressorInputStream(BufferedInputStream(archiveFile.inputStream()))).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                if (entry.isDirectory) continue
                val baseName = File(entry.name).name
                if (baseName !in allowedNames) continue

                val target = File(destDir, baseName)
                require(target.canonicalPath.startsWith(canonicalDest)) {
                    "Refusing unsafe archive entry: ${entry.name}"
                }
                val temp = File(destDir, ".tmp_$baseName")
                try {
                    temp.outputStream().use { out -> tar.copyTo(out) }
                    if (target.exists()) target.delete()
                    check(temp.renameTo(target)) { "Failed to write $baseName" }
                } finally {
                    temp.delete()
                }
            }
        }

        check(isInstalled()) { "Archive missing required enc.onnx, erb_dec.onnx, or df_dec.onnx" }
        archiveFile.delete()
    }

    companion object {
        const val MODEL_DIR_NAME = "deepfilternet3"
        const val OFFICIAL_ONNX_URL =
            "https://github.com/Rikorose/DeepFilterNet/raw/main/models/DeepFilterNet3_onnx.tar.gz"
    }
}

/**
 * 3-stage DeepFilterNet3 pipeline on the shared ONNX Runtime matching `libDF` / `deepfilternet3.py`:
 * - `wnorm = 1 / 960` STFT normalization
 * - Persistent `meanState` (ERB dB) and `unitState` (`x / sqrt(state)`) across streaming chunks
 * - `conv_lookahead = 2` feature alignment before `enc.onnx`
 * - `erb_dec.onnx` mask across upper bins (`96..480`) + `df_dec.onnx` 5-tap complex FIR on bins `0..95`
 * - Cross-chunk overlap-add context to prevent boundary clicks
 */
class DeepFilterNet3Denoiser(
    modelManager: DeepFilterNet3ModelManager,
) : AudioDenoiser {

    override val hopSamples: Int = HOP_SIZE

    private val encSession: OrtSession?
    private val erbDecSession: OrtSession?
    private val dfDecSession: OrtSession?
    private val erbWidths: IntArray = computeErbWidths(SAMPLE_RATE, FFT_SIZE, NB_ERB, MIN_NB_ERB_FREQS)

    // Persistent normalization & overlap state across streaming chunks.
    private val meanState = FloatArray(NB_ERB) { -60f - 30f * it / (NB_ERB - 1).toFloat() }
    private val unitState = FloatArray(NB_DF) { 0.001f - 0.0009f * it / (NB_DF - 1).toFloat() }
    private val alphaNorm = exp(-HOP_SIZE.toDouble() / SAMPLE_RATE / 1.0).toFloat()
    private var prevInputTail = FloatArray(0)
    private var prevOutputTail = FloatArray(0)

    init {
        if (modelManager.isInstalled()) {
            val env = OnnxRuntimeHolder.environment
            val opts = OrtSession.SessionOptions()
            encSession = env.createSession(modelManager.encFile().absolutePath, opts)
            erbDecSession = env.createSession(modelManager.erbDecFile().absolutePath, opts)
            dfDecSession = env.createSession(modelManager.dfDecFile().absolutePath, opts)
        } else {
            encSession = null
            erbDecSession = null
            dfDecSession = null
        }
    }

    override fun denoiseBuffer(
        samples48k: FloatArray,
        length: Int,
        isCancelled: () -> Boolean,
    ): FloatArray {
        val enc = encSession ?: return samples48k.copyOf(length)
        val erbDec = erbDecSession ?: return samples48k.copyOf(length)
        val dfDec = dfDecSession ?: return samples48k.copyOf(length)
        if (length <= 0 || isCancelled()) return samples48k.copyOf(length)

        // Prepend overlap context from the previous chunk so STFT & GRU boundaries stay seamless.
        val ctxLen = prevInputTail.size
        val combined = FloatArray(ctxLen + length)
        if (ctxLen > 0) System.arraycopy(prevInputTail, 0, combined, 0, ctxLen)
        System.arraycopy(samples48k, 0, combined, ctxLen, length)

        val nextCtxLen = minOf(OVERLAP_CONTEXT_SAMPLES, length)
        prevInputTail = samples48k.copyOfRange(length - nextCtxLen, length)

        val (specRe, specIm) = Stft960.analyze(combined, combined.size)
        val numFrames = specRe.size
        if (numFrames == 0) return samples48k.copyOf(length)

        // Build raw per-frame features with persistent state (update state only on new frames).
        val ctxFrames = ctxLen / HOP_SIZE
        val rawErb = Array(numFrames) { FloatArray(NB_ERB) }
        val rawSpecRe = Array(numFrames) { FloatArray(NB_DF) }
        val rawSpecIm = Array(numFrames) { FloatArray(NB_DF) }

        val localMean = meanState.copyOf()
        val localUnit = unitState.copyOf()

        for (t in 0 until numFrames) {
            var bin = 0
            for (b in 0 until NB_ERB) {
                val width = erbWidths[b]
                var power = 0f
                for (k in 0 until width) {
                    val re = specRe[t][bin]
                    val im = specIm[t][bin]
                    power += re * re + im * im
                    bin++
                }
                val db = 10f * ln((power / width) + 1e-10f) / LN10
                localMean[b] = alphaNorm * localMean[b] + (1f - alphaNorm) * db
                rawErb[t][b] = (db - localMean[b]) / 40f
            }
            for (f in 0 until NB_DF) {
                val re = specRe[t][f]
                val im = specIm[t][f]
                val mag = sqrt(re * re + im * im)
                localUnit[f] = alphaNorm * localUnit[f] + (1f - alphaNorm) * mag
                val denom = sqrt(localUnit[f]) + 1e-8f
                rawSpecRe[t][f] = re / denom
                rawSpecIm[t][f] = im / denom
            }
            if (t == numFrames - 1 - ctxFrames.coerceAtMost(0)) {
                System.arraycopy(localMean, 0, meanState, 0, NB_ERB)
                System.arraycopy(localUnit, 0, unitState, 0, NB_DF)
            }
        }
        System.arraycopy(localMean, 0, meanState, 0, NB_ERB)
        System.arraycopy(localUnit, 0, unitState, 0, NB_DF)

        // Apply conv_lookahead = 2 shift: pad_feat shifts features 2 frames ahead (zeros at end).
        val featErb = FloatArray(numFrames * NB_ERB)
        val featSpec = FloatArray(2 * numFrames * NB_DF)
        for (t in 0 until numFrames) {
            val srcT = t + CONV_LOOKAHEAD
            if (srcT < numFrames) {
                System.arraycopy(rawErb[srcT], 0, featErb, t * NB_ERB, NB_ERB)
                System.arraycopy(rawSpecRe[srcT], 0, featSpec, t * NB_DF, NB_DF)
                System.arraycopy(rawSpecIm[srcT], 0, featSpec, numFrames * NB_DF + t * NB_DF, NB_DF)
            }
        }

        if (isCancelled()) return samples48k.copyOf(length)

        val env = OnnxRuntimeHolder.environment
        val erbTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(featErb), longArrayOf(1, 1, numFrames.toLong(), NB_ERB.toLong()))
        val specTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(featSpec), longArrayOf(1, 2, numFrames.toLong(), NB_DF.toLong()))

        val enhancedRe = Array(numFrames) { t -> specRe[t].copyOf() }
        val enhancedIm = Array(numFrames) { t -> specIm[t].copyOf() }

        erbTensor.use { tErb ->
            specTensor.use { tSpec ->
                enc.run(mapOf("feat_erb" to tErb, "feat_spec" to tSpec)).use { encOut ->
                    val e0 = encOut["e0"].get() as OnnxTensor
                    val e1 = encOut["e1"].get() as OnnxTensor
                    val e2 = encOut["e2"].get() as OnnxTensor
                    val e3 = encOut["e3"].get() as OnnxTensor
                    val emb = encOut["emb"].get() as OnnxTensor
                    val c0 = encOut["c0"].get() as OnnxTensor

                    // Stage 2: ERB gain mask across all 481 frequency bins.
                    erbDec.run(mapOf("emb" to emb, "e3" to e3, "e2" to e2, "e1" to e1, "e0" to e0)).use { erbOut ->
                        val maskBuf = (erbOut["m"].get() as OnnxTensor).floatBuffer
                        for (t in 0 until numFrames) {
                            var bin = 0
                            for (b in 0 until NB_ERB) {
                                val gain = maskBuf.get(t * NB_ERB + b).coerceIn(0f, 1f)
                                val width = erbWidths[b]
                                for (k in 0 until width) {
                                    enhancedRe[t][bin] = specRe[t][bin] * gain
                                    enhancedIm[t][bin] = specIm[t][bin] * gain
                                    bin++
                                }
                            }
                        }
                    }

                    if (isCancelled()) return samples48k.copyOf(length)

                    // Stage 3: Deep Filtering 5-tap complex FIR on lowest 96 bins.
                    dfDec.run(mapOf("emb" to emb, "c0" to c0)).use { dfOut ->
                        val coefsBuf = (dfOut["coefs"].get() as OnnxTensor).floatBuffer
                        val strideT = NB_DF * DF_ORDER * 2
                        for (t in 0 until numFrames) {
                            for (f in 0 until NB_DF) {
                                var accRe = 0f
                                var accIm = 0f
                                val base = t * strideT + f * DF_ORDER * 2
                                for (o in 0 until DF_ORDER) {
                                    val srcT = (t - DF_ORDER + 1 + o + DF_LOOKAHEAD).coerceIn(0, numFrames - 1)
                                    val xRe = specRe[srcT][f]
                                    val xIm = specIm[srcT][f]
                                    val wRe = coefsBuf.get(base + o * 2)
                                    val wIm = coefsBuf.get(base + o * 2 + 1)
                                    accRe += xRe * wRe - xIm * wIm
                                    accIm += xRe * wIm + xIm * wRe
                                }
                                enhancedRe[t][f] = accRe
                                enhancedIm[t][f] = accIm
                            }
                        }
                    }
                }
            }
        }

        val fullOut = Stft960.synthesize(enhancedRe, enhancedIm, combined.size)
        val out = fullOut.copyOfRange(ctxLen, ctxLen + length)

        // Blend 15% dry signal (~16.5 dB attenuation limit, matching DeepFilterNet3 --atten-lim-db 15)
        // to preserve vocal air and room naturalness instead of sounding vacuum-sealed.
        for (i in 0 until length) {
            out[i] = out[i] * WET_MIX + samples48k[i] * DRY_MIX
        }

        // Smooth 10 ms raised-cosine blend at the chunk seam prevents any step tick between chunks.
        val seamLen = minOf(SEAM_CROSSFADE_SAMPLES, prevOutputTail.size, out.size)
        if (seamLen > 1) {
            val tailStart = prevOutputTail.size - seamLen
            for (i in 0 until seamLen) {
                val w = (0.5 * (1.0 - cos(PI * i / (seamLen - 1)))).toFloat()
                out[i] = prevOutputTail[tailStart + i] * (1f - w) + out[i] * w
            }
        }
        val saveTail = minOf(SEAM_CROSSFADE_SAMPLES, out.size)
        prevOutputTail = out.copyOfRange(out.size - saveTail, out.size)
        return out
    }

    override fun close() {
        encSession?.close()
        erbDecSession?.close()
        dfDecSession?.close()
    }

    companion object {
        const val SAMPLE_RATE = 48_000
        const val FFT_SIZE = 960
        const val HOP_SIZE = 480
        const val NB_FREQS = FFT_SIZE / 2 + 1 // 481
        const val NB_ERB = 32
        const val NB_DF = 96
        const val MIN_NB_ERB_FREQS = 2
        const val DF_ORDER = 5
        const val DF_LOOKAHEAD = 2
        const val CONV_LOOKAHEAD = 2
        const val OVERLAP_CONTEXT_SAMPLES = HOP_SIZE * 6 // 60 ms seamless chunk overlap
        const val SEAM_CROSSFADE_SAMPLES = HOP_SIZE // 10 ms raised-cosine seam blend
        private const val WET_MIX = 0.85f
        private const val DRY_MIX = 0.15f
        private val LN10 = ln(10f)

        /** Computes 32 ERB band widths summing exactly to [fftSize] / 2 + 1 (481 bins). */
        fun computeErbWidths(sampleRate: Int, fftSize: Int, nbErb: Int, minFreqs: Int): IntArray {
            val nbFreqs = fftSize / 2 + 1
            val nyquist = sampleRate / 2.0
            val erbLow = 21.4 * ln(0.00437 * 0.0 + 1.0) / ln(10.0)
            val erbHigh = 21.4 * ln(0.00437 * nyquist + 1.0) / ln(10.0)
            val freqPerBin = sampleRate.toDouble() / fftSize

            val widths = IntArray(nbErb)
            var prevBin = 0
            for (b in 0 until nbErb) {
                val nextErb = erbLow + (erbHigh - erbLow) * (b + 1) / nbErb
                val nextHz = (10.0.pow(nextErb / 21.4) - 1.0) / 0.00437
                val rawBin = (nextHz / freqPerBin).toInt()
                val remainingBands = nbErb - b - 1
                val targetBin = if (b == nbErb - 1) {
                    nbFreqs
                } else {
                    rawBin.coerceIn(prevBin + minFreqs, nbFreqs - remainingBands * minFreqs)
                }
                widths[b] = targetBin - prevBin
                prevBin = targetBin
            }
            return widths
        }
    }
}

/**
 * Compact Vorbis-windowed STFT / iSTFT for DeepFilterNet3 (`N = 960`, `H = 480`, `wnorm = 1/960`).
 */
object Stft960 {
    private const val N = DeepFilterNet3Denoiser.FFT_SIZE
    private const val H = DeepFilterNet3Denoiser.HOP_SIZE
    private const val BINS = DeepFilterNet3Denoiser.NB_FREQS
    private const val WNORM = 1f / N // libDF normalization: 1 / (N^2 / (2 * H))

    private val window: FloatArray = FloatArray(N) { n ->
        val s = sin(PI * (n + 0.5) / N)
        sin(PI * 0.5 * s * s).toFloat()
    }

    private val cosTable: Array<FloatArray> = Array(BINS) { k ->
        FloatArray(N) { n -> cos(2.0 * PI * k * n / N).toFloat() }
    }
    private val sinTable: Array<FloatArray> = Array(BINS) { k ->
        FloatArray(N) { n -> sin(2.0 * PI * k * n / N).toFloat() }
    }

    fun analyze(signal: FloatArray, length: Int = signal.size): Pair<Array<FloatArray>, Array<FloatArray>> {
        // Cover all samples [0..length-1] with two overlapping Vorbis half-windows so norm[i] == 1.0 everywhere.
        val numFrames = (((length + H - 1) / H) + 2).coerceAtLeast(2)
        val re = Array(numFrames) { FloatArray(BINS) }
        val im = Array(numFrames) { FloatArray(BINS) }
        val windowed = FloatArray(N)

        for (t in 0 until numFrames) {
            val start = t * H - H
            for (n in 0 until N) {
                val idx = start + n
                val s = if (idx in 0 until length) signal[idx] else 0f
                windowed[n] = s * window[n]
            }
            for (k in 0 until BINS) {
                val c = cosTable[k]
                val sn = sinTable[k]
                var sumRe = 0f
                var sumIm = 0f
                for (n in 0 until N) {
                    val x = windowed[n]
                    sumRe += x * c[n]
                    sumIm -= x * sn[n]
                }
                re[t][k] = sumRe * WNORM
                im[t][k] = sumIm * WNORM
            }
        }
        return re to im
    }

    fun synthesize(re: Array<FloatArray>, im: Array<FloatArray>, outLength: Int): FloatArray {
        val numFrames = re.size
        val bufLen = maxOf(outLength + N, numFrames * H + N)
        val acc = FloatArray(bufLen)
        val norm = FloatArray(bufLen)
        // Undo WNORM (1/N) * (2/N) -> 2.0f
        val scale = 2f

        for (t in 0 until numFrames) {
            val start = t * H - H
            for (n in 0 until N) {
                val idx = start + n
                if (idx !in 0 until bufLen) continue
                var sum = re[t][0] * 0.5f + (if (n % 2 == 0) re[t][BINS - 1] else -re[t][BINS - 1]) * 0.5f
                for (k in 1 until BINS - 1) {
                    sum += re[t][k] * cosTable[k][n] - im[t][k] * sinTable[k][n]
                }
                val w = window[n]
                acc[idx] += (sum * scale) * w
                norm[idx] += w * w
            }
        }

        return FloatArray(outLength) { i ->
            val d = norm[i]
            if (d > 1e-6f && !acc[i].isNaN() && abs(acc[i]) < 1e6f) acc[i] / d else 0f
        }
    }
}
