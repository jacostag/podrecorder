package com.podrecorder.processing

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import java.util.Locale

data class ProcessingConfig(
    val enableHighPass: Boolean = true,
    val enableDenoiser: Boolean = false,
    val enableVoiceEq: Boolean = true,
    val enableDeEsser: Boolean = false,
    val enableSpeechLeveler: Boolean = false,
    val enableCompressor: Boolean = true,
    val enableLoudnessNorm: Boolean = true,
    val targetLufs: Int = -19,
    val enableLimiter: Boolean = true,
    val enableSilenceTrim: Boolean = false,
    val exportFormat: String = "FLAME_MP3",
    val flameBitrateKbps: Int = 128,
)

data class ProcessingStats(
    val outputFile: File,
    val measuredLufs: Double,
    val finalLufs: Double,
    val appliedGainDb: Double,
    val outputPeakDbfs: Double,
    val clippedSamples: Long,
)

/**
 * Non-destructive offline broadcast mastering pipeline:
 *   Pass 1: 100 Hz HPF -> optional DeepFilterNet3 -> optional Silero VAD detect -> -6 dB staging + LUFS measure
 *   Pass 2a: Pre-level gain -> optional De-Esser -> optional Expander + Dual-Stage Compressor -> optional Voice EQ -> post-dynamics LUFS measure
 *   Pass 2b: Residual LUFS trim (within ±0.5 LUFS of target) -> 10 ms / 25 ms hold true-peak limiter (-2.0 dBTP)
 *            -> optional global crossfaded Silero VAD -> FLAME CBR MP3 or 24-bit WAV
 */
object AudioProcessingPipeline {

    const val CHUNK_SAMPLES = 48_000 // 1 s streaming chunks at 48 kHz
    private const val PASS1_HEADROOM_SCALE = 0.5f // -6 dB staging headroom prevents intermediate WAV clipping
    private const val MAX_NORMALIZE_GAIN_DB = 30.0
    private const val MIN_NORMALIZE_GAIN_DB = -12.0

    fun enhancedOutputFile(rawWav: File, exportFormat: String): File {
        val stem = rawWav.nameWithoutExtension
        val ext = if (exportFormat == "FLAME_MP3") "mp3" else "wav"
        return File(rawWav.parentFile, "${stem}_enhanced.$ext")
    }

    fun process(
        rawWav: File,
        config: ProcessingConfig,
        denoiser: AudioDenoiser? = null,
        sileroModelFile: File? = null,
        isCancelled: () -> Boolean = { false },
    ): File = processWithStats(rawWav, config, denoiser, sileroModelFile, isCancelled).outputFile

    fun processWithStats(
        rawWav: File,
        config: ProcessingConfig,
        denoiser: AudioDenoiser? = null,
        sileroModelFile: File? = null,
        isCancelled: () -> Boolean = { false },
    ): ProcessingStats {
        require(rawWav.exists()) { "Raw WAV not found: ${rawWav.absolutePath}" }
        val finalOut = enhancedOutputFile(rawWav, config.exportFormat)
        val tempWav = File(rawWav.parentFile, ".tmp_${rawWav.nameWithoutExtension}_stage.wav")
        val dynWav = File(rawWav.parentFile, ".tmp_${rawWav.nameWithoutExtension}_dyn.wav")
        val tempFinal = File(rawWav.parentFile, ".tmp_${finalOut.name}")

        try {
            val hpfHandle = if (config.enableHighPass) NativeDsp.nativeCreateHpf(48_000.0, 100.0) else 0L
            val eqHandle = if (config.enableVoiceEq) NativeDsp.nativeCreateVoiceEq(48_000.0) else 0L
            val deEsserHandle = if (config.enableDeEsser) NativeDsp.nativeCreateDeEsser(48_000.0) else 0L
            val levelerHandle = if (config.enableSpeechLeveler) NativeDsp.nativeCreateSpeechLeveler(48_000.0) else 0L
            val compHandle = if (config.enableCompressor) NativeDsp.nativeCreateCompressor(48_000.0) else 0L
            val useLimiter = config.enableLimiter || config.enableLoudnessNorm
            val limiterHandle = if (useLimiter) NativeDsp.nativeCreateLimiter(48_000.0, -2.0) else 0L
            val eburPass1 = NativeDsp.nativeCreateEbur128(1, 48_000)
            val eburPostDyn = NativeDsp.nativeCreateEbur128(1, 48_000)
            val eburFinal = NativeDsp.nativeCreateEbur128(1, 48_000)

            var measuredLufs = -70.0
            var finalLufs = -70.0
            var totalGainDb = 0.0
            var outputMaxAbs = 0f
            var clippedSamples = 0L

            try {
                var stagedMaxAbs = 0f
                val needsVad = config.enableSilenceTrim && sileroModelFile != null && sileroModelFile.exists()
                val vadDetector = if (needsVad) SileroVadTrimmer(sileroModelFile!!) else null
                val vadResult = try {
                    // Pass 1: clean rumble -> optional DeepFilterNet3 -> optional Silero VAD detect -> measure loudness & peak.
                    WavFloatReader(rawWav).use { reader ->
                        WavFloatWriter(tempWav, reader.sampleRate, reader.channels).use { writer ->
                            val chunk = FloatArray(CHUNK_SAMPLES)
                            while (true) {
                                if (isCancelled()) error("Processing cancelled")
                                val read = reader.readChunk(chunk)
                                if (read <= 0) break

                                if (hpfHandle != 0L) NativeDsp.nativeProcessHpf(hpfHandle, chunk, read)
                                if (config.enableDenoiser && denoiser != null) {
                                    val cleaned = denoiser.denoiseBuffer(chunk, read, isCancelled)
                                    System.arraycopy(cleaned, 0, chunk, 0, minOf(read, cleaned.size))
                                }
                                vadDetector?.pushChunk48k(chunk, read, isCancelled)

                                for (i in 0 until read) {
                                    val v = chunk[i] * PASS1_HEADROOM_SCALE
                                    chunk[i] = v
                                    val a = kotlin.math.abs(v)
                                    if (a > stagedMaxAbs) stagedMaxAbs = a
                                }
                                NativeDsp.nativeAddFramesEbur128(eburPass1, chunk, read)
                                writer.writeChunk(chunk, read)
                            }
                        }
                    }
                    vadDetector?.finishStream()
                } finally {
                    vadDetector?.close()
                }

                measuredLufs = NativeDsp.nativeGetLoudnessEbur128(eburPass1) + 6.0206
                val rawDesiredGainDb = if (config.enableLoudnessNorm && measuredLufs > -69.0) {
                    (config.targetLufs.toDouble() - (measuredLufs - 6.0206)).coerceIn(MIN_NORMALIZE_GAIN_DB, MAX_NORMALIZE_GAIN_DB)
                } else {
                    6.0206
                }

                val gainDb = if (config.enableLoudnessNorm && stagedMaxAbs > 1e-6f) {
                    val stagedPeakDbfs = 20.0 * kotlin.math.log10(stagedMaxAbs.toDouble())
                    val maxPeakTarget = if (config.enableLimiter) 4.0 else -2.5
                    minOf(rawDesiredGainDb, maxPeakTarget - stagedPeakDbfs)
                } else {
                    rawDesiredGainDb
                }
                totalGainDb = gainDb - 6.0206

                val masteredWav = if (config.exportFormat == "FLAME_MP3" || needsVad) {
                    File(rawWav.parentFile, ".tmp_${rawWav.nameWithoutExtension}_norm.wav")
                } else {
                    tempFinal
                }
                val trimmedWav = if (needsVad && config.exportFormat == "FLAME_MP3") {
                    File(rawWav.parentFile, ".tmp_${rawWav.nameWithoutExtension}_trim.wav")
                } else if (needsVad) {
                    tempFinal
                } else {
                    masteredWav
                }

                try {
                    val runPostDynTrim = config.enableLoudnessNorm && (config.enableSpeechLeveler || config.enableCompressor || config.enableDeEsser || config.enableVoiceEq)
                    if (runPostDynTrim) {
                        // Pass 2a: pre-level -> de-esser -> expander/compressor -> post-dynamics voice EQ
                        // (staged at -6 dB to avoid intermediate clip) and measure post-dynamics LUFS.
                        WavFloatReader(tempWav).use { reader ->
                            WavFloatWriter(dynWav, reader.sampleRate, reader.channels).use { writer ->
                                val chunk = FloatArray(CHUNK_SAMPLES)
                                while (true) {
                                    if (isCancelled()) error("Processing cancelled")
                                    val read = reader.readChunk(chunk)
                                    if (read <= 0) break

                                    if (gainDb != 0.0) NativeDsp.nativeApplyGain(chunk, read, gainDb)
                                    if (levelerHandle != 0L) NativeDsp.nativeProcessSpeechLeveler(levelerHandle, chunk, read)
                                    if (deEsserHandle != 0L) NativeDsp.nativeProcessDeEsser(deEsserHandle, chunk, read)
                                    if (compHandle != 0L) NativeDsp.nativeProcessCompressor(compHandle, chunk, read)
                                    if (eqHandle != 0L) NativeDsp.nativeProcessVoiceEq(eqHandle, chunk, read)
                                    NativeDsp.nativeAddFramesEbur128(eburPostDyn, chunk, read)
                                    for (i in 0 until read) chunk[i] *= PASS1_HEADROOM_SCALE
                                    writer.writeChunk(chunk, read)
                                }
                            }
                        }

                        val postDynLufs = NativeDsp.nativeGetLoudnessEbur128(eburPostDyn)
                        val trimDb = if (postDynLufs > -69.0) {
                            (config.targetLufs.toDouble() - postDynLufs).coerceIn(-3.0, 5.0)
                        } else {
                            0.0
                        }
                        totalGainDb += trimDb
                        val pass3GainDb = trimDb + 6.0206

                        // Pass 2b: apply exact residual LUFS trim -> final 10 ms lookahead true-peak limiter (-2.0 dBTP).
                        WavFloatReader(dynWav).use { reader ->
                            WavFloatWriter(masteredWav, reader.sampleRate, reader.channels).use { writer ->
                                val chunk = FloatArray(CHUNK_SAMPLES)
                                while (true) {
                                    if (isCancelled()) error("Processing cancelled")
                                    val read = reader.readChunk(chunk)
                                    if (read <= 0) break

                                    NativeDsp.nativeApplyGain(chunk, read, pass3GainDb)
                                    if (limiterHandle != 0L) NativeDsp.nativeProcessLimiter(limiterHandle, chunk, read)
                                    NativeDsp.nativeAddFramesEbur128(eburFinal, chunk, read)
                                    for (i in 0 until read) {
                                        val a = kotlin.math.abs(chunk[i])
                                        if (a > outputMaxAbs) outputMaxAbs = a
                                        if (a >= 0.999f) clippedSamples++
                                    }
                                    writer.writeChunk(chunk, read)
                                }
                            }
                        }
                    } else {
                        // Single Pass 2 when compressor/de-esser or LUFS norm are disabled.
                        WavFloatReader(tempWav).use { reader ->
                            WavFloatWriter(masteredWav, reader.sampleRate, reader.channels).use { writer ->
                                val chunk = FloatArray(CHUNK_SAMPLES)
                                while (true) {
                                    if (isCancelled()) error("Processing cancelled")
                                    val read = reader.readChunk(chunk)
                                    if (read <= 0) break

                                    if (gainDb != 0.0) NativeDsp.nativeApplyGain(chunk, read, gainDb)
                                    if (levelerHandle != 0L) NativeDsp.nativeProcessSpeechLeveler(levelerHandle, chunk, read)
                                    if (deEsserHandle != 0L) NativeDsp.nativeProcessDeEsser(deEsserHandle, chunk, read)
                                    if (compHandle != 0L) NativeDsp.nativeProcessCompressor(compHandle, chunk, read)
                                    if (eqHandle != 0L) NativeDsp.nativeProcessVoiceEq(eqHandle, chunk, read)
                                    if (limiterHandle != 0L) NativeDsp.nativeProcessLimiter(limiterHandle, chunk, read)
                                    NativeDsp.nativeAddFramesEbur128(eburFinal, chunk, read)
                                    for (i in 0 until read) {
                                        val a = kotlin.math.abs(chunk[i])
                                        if (a > outputMaxAbs) outputMaxAbs = a
                                        if (a >= 0.999f) clippedSamples++
                                    }
                                    writer.writeChunk(chunk, read)
                                }
                            }
                        }
                    }

                    finalLufs = NativeDsp.nativeGetLoudnessEbur128(eburFinal)

                    val exportInputWav = if (needsVad && vadResult != null) {
                        val (totalSamples, keepIntervals) = vadResult
                        if (keepIntervals.isEmpty()) {
                            if (trimmedWav != masteredWav) masteredWav.copyTo(trimmedWav, overwrite = true)
                            trimmedWav
                        } else {
                            writeGlobalIntervalsWithFades(masteredWav, trimmedWav, totalSamples, keepIntervals, isCancelled)
                            trimmedWav
                        }
                    } else {
                        masteredWav
                    }

                    if (config.exportFormat == "FLAME_MP3") {
                        check(FlameEncoder.encodeWavToMp3(exportInputWav, tempFinal, config.flameBitrateKbps)) {
                            "FLAME MP3 encoding failed"
                        }
                    }
                    check(tempFinal.exists() && tempFinal.length() > 0L) {
                        "Processed output file is empty"
                    }
                } finally {
                    if (masteredWav != tempFinal) masteredWav.delete()
                    if (trimmedWav != tempFinal && trimmedWav != masteredWav) trimmedWav.delete()
                }
            } finally {
                if (hpfHandle != 0L) NativeDsp.nativeDestroyHpf(hpfHandle)
                if (eqHandle != 0L) NativeDsp.nativeDestroyVoiceEq(eqHandle)
                if (deEsserHandle != 0L) NativeDsp.nativeDestroyDeEsser(deEsserHandle)
                if (levelerHandle != 0L) NativeDsp.nativeDestroySpeechLeveler(levelerHandle)
                if (compHandle != 0L) NativeDsp.nativeDestroyCompressor(compHandle)
                if (limiterHandle != 0L) NativeDsp.nativeDestroyLimiter(limiterHandle)
                NativeDsp.nativeDestroyEbur128(eburPass1)
                NativeDsp.nativeDestroyEbur128(eburPostDyn)
                NativeDsp.nativeDestroyEbur128(eburFinal)
            }

            if (isCancelled()) error("Processing cancelled")
            if (finalOut.exists()) finalOut.delete()
            check(tempFinal.renameTo(finalOut)) { "Failed to finalize output file ${finalOut.name}" }
            val outPeakDbfs = if (outputMaxAbs <= 1e-6f) -96.0 else 20.0 * kotlin.math.log10(outputMaxAbs.toDouble())
            return ProcessingStats(
                outputFile = finalOut,
                measuredLufs = measuredLufs,
                finalLufs = finalLufs,
                appliedGainDb = totalGainDb,
                outputPeakDbfs = outPeakDbfs,
                clippedSamples = clippedSamples,
            )
        } catch (t: Throwable) {
            tempFinal.delete()
            throw t
        } finally {
            tempWav.delete()
            dynWav.delete()
        }
    }

    /** Copies kept global VAD intervals in streaming chunks with 15 ms fades ONLY at actual cut edges. */
    private fun writeGlobalIntervalsWithFades(
        sourceWav: File,
        destWav: File,
        totalSamples: Long,
        intervals: List<SampleInterval>,
        isCancelled: () -> Boolean,
    ) {
        val fadeLen = SileroVadTrimmer.FADE_SAMPLES_48K.toLong()
        WavFloatReader(sourceWav).use { reader ->
            WavFloatWriter(destWav, reader.sampleRate, reader.channels).use { writer ->
                val chunk = FloatArray(CHUNK_SAMPLES)
                var globalPos = 0L
                var ivIdx = 0

                while (ivIdx < intervals.size) {
                    if (isCancelled()) error("Processing cancelled")
                    val read = reader.readChunk(chunk)
                    if (read <= 0) break
                    val chunkEnd = globalPos + read

                    while (ivIdx < intervals.size && intervals[ivIdx].endSample <= globalPos) {
                        ivIdx++
                    }
                    var j = ivIdx
                    while (j < intervals.size && intervals[j].startSample < chunkEnd) {
                        val iv = intervals[j]
                        val ovStart = maxOf(globalPos, iv.startSample)
                        val ovEnd = minOf(chunkEnd, iv.endSample)
                        val count = (ovEnd - ovStart).toInt()
                        if (count > 0) {
                            val localOffset = (ovStart - globalPos).toInt()
                            val seg = chunk.copyOfRange(localOffset, localOffset + count)
                            val doFadeIn = iv.startSample > 0L
                            val doFadeOut = iv.endSample < totalSamples
                            for (k in 0 until count) {
                                val samplePos = ovStart + k
                                var gain = 1f
                                if (doFadeIn) {
                                    val fromStart = samplePos - iv.startSample
                                    if (fromStart in 0 until fadeLen) {
                                        gain *= (0.5 * (1.0 - kotlin.math.cos(kotlin.math.PI * fromStart / fadeLen))).toFloat()
                                    }
                                }
                                if (doFadeOut) {
                                    val toEnd = iv.endSample - 1L - samplePos
                                    if (toEnd in 0 until fadeLen) {
                                        gain *= (0.5 * (1.0 - kotlin.math.cos(kotlin.math.PI * toEnd / fadeLen))).toFloat()
                                    }
                                }
                                seg[k] *= gain
                            }
                            writer.writeChunk(seg, count)
                        }
                        if (iv.endSample <= chunkEnd) ivIdx = j + 1
                        j++
                    }
                    globalPos = chunkEnd
                }
            }
        }
    }
}

class ProcessingWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val rawPath = inputData.getString(KEY_RAW_WAV_PATH) ?: return Result.failure()
        val rawWav = File(rawPath)
        val config = ProcessingConfig(
            enableHighPass = inputData.getBoolean(KEY_ENABLE_HPF, true),
            enableDenoiser = inputData.getBoolean(KEY_ENABLE_DENOISER, false),
            enableVoiceEq = inputData.getBoolean(KEY_ENABLE_VOICE_EQ, true),
            enableDeEsser = inputData.getBoolean(KEY_ENABLE_DE_ESSER, false),
            enableSpeechLeveler = inputData.getBoolean(KEY_ENABLE_SPEECH_LEVELER, false),
            enableCompressor = inputData.getBoolean(KEY_ENABLE_COMPRESSOR, true),
            enableLoudnessNorm = inputData.getBoolean(KEY_ENABLE_LOUDNESS_NORM, true),
            targetLufs = inputData.getInt(KEY_TARGET_LUFS, -19),
            enableLimiter = inputData.getBoolean(KEY_ENABLE_LIMITER, true),
            enableSilenceTrim = inputData.getBoolean(KEY_ENABLE_SILENCE_TRIM, false),
            exportFormat = inputData.getString(KEY_EXPORT_FORMAT) ?: "FLAME_MP3",
            flameBitrateKbps = inputData.getInt(KEY_FLAME_BITRATE_KBPS, 128),
        )

        val modelsDir = File(applicationContext.filesDir, "models")
        val dfnManager = DeepFilterNet3ModelManager(modelsDir)
        val sileroModel = File(modelsDir, "silero_vad.onnx")

        return try {
            val stats = DeepFilterNet3Denoiser(dfnManager).use { denoiser ->
                AudioProcessingPipeline.processWithStats(
                    rawWav = rawWav,
                    config = config,
                    denoiser = if (config.enableDenoiser) denoiser else null,
                    sileroModelFile = sileroModel,
                    isCancelled = { isStopped },
                )
            }
            val summary = String.format(
                Locale.US,
                "Raw %.1f -> Final %.1f LUFS • peak %.1f dBFS • %d clips",
                stats.measuredLufs,
                stats.finalLufs,
                stats.outputPeakDbfs,
                stats.clippedSamples,
            )
            Result.success(
                workDataOf(
                    KEY_OUTPUT_PATH to stats.outputFile.absolutePath,
                    KEY_STATS_SUMMARY to summary,
                ),
            )
        } catch (t: Throwable) {
            Result.failure(workDataOf(KEY_ERROR to (t.message ?: "Processing failed")))
        }
    }

    companion object {
        const val KEY_RAW_WAV_PATH = "raw_wav_path"
        const val KEY_ENABLE_HPF = "enable_hpf"
        const val KEY_ENABLE_DENOISER = "enable_denoiser"
        const val KEY_ENABLE_VOICE_EQ = "enable_voice_eq"
        const val KEY_ENABLE_DE_ESSER = "enable_de_esser"
        const val KEY_ENABLE_SPEECH_LEVELER = "enable_speech_leveler"
        const val KEY_ENABLE_COMPRESSOR = "enable_compressor"
        const val KEY_ENABLE_LOUDNESS_NORM = "enable_loudness_norm"
        const val KEY_TARGET_LUFS = "target_lufs"
        const val KEY_ENABLE_LIMITER = "enable_limiter"
        const val KEY_ENABLE_SILENCE_TRIM = "enable_silence_trim"
        const val KEY_EXPORT_FORMAT = "export_format"
        const val KEY_FLAME_BITRATE_KBPS = "flame_bitrate_kbps"
        const val KEY_OUTPUT_PATH = "output_path"
        const val KEY_STATS_SUMMARY = "stats_summary"
        const val KEY_ERROR = "error"
    }
}
