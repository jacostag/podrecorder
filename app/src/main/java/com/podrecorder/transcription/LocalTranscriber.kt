package com.podrecorder.transcription

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class TranscriptSegment(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

enum class TranscriptFormat(val extension: String) {
    SRT("srt"),
    VTT("vtt"),
}

/** Minimal contract for offline speech-to-text generating timestamped segments. */
interface LocalTranscriber : Closeable {
    fun isModelInstalled(): Boolean
    suspend fun transcribe(
        audioFile: File,
        language: String = "auto",
        isCancelled: () -> Boolean = { false },
    ): List<TranscriptSegment>
}

/** Supported on-demand quantized Whisper presets from official sherpa-onnx releases. */
enum class WhisperModelPreset(
    val id: String,
    val label: String,
    val approxSizeMb: Int,
    val downloadUrl: String,
) {
    TINY_INT8(
        id = "whisper-tiny-int8",
        label = "Whisper Tiny (int8, fast)",
        approxSizeMb = 75,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-tiny.tar.bz2",
    ),
    BASE_INT8(
        id = "whisper-base-int8",
        label = "Whisper Base (int8, better accuracy)",
        approxSizeMb = 145,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-base.tar.bz2",
    ),
    SMALL_INT8(
        id = "whisper-small-int8",
        label = "Whisper Small (int8, multilingual/ES)",
        approxSizeMb = 244,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-small.tar.bz2",
    ),
    ;

    companion object {
        fun fromId(id: String?): WhisperModelPreset =
            entries.firstOrNull { it.id == id } ?: TINY_INT8
    }
}

/** Manages optional, deletable Whisper/Sherpa-ONNX model files in app-private storage. */
class WhisperModelManager(
    private val modelsRootDir: File,
    val modelId: String = DEFAULT_MODEL_ID,
) {
    constructor(modelsRootDir: File, preset: WhisperModelPreset) : this(modelsRootDir, preset.id)

    fun modelDir(): File = File(modelsRootDir, modelId)

    fun encoderFile(): File = File(modelDir(), "encoder.onnx")
    fun decoderFile(): File = File(modelDir(), "decoder.onnx")
    fun tokensFile(): File = File(modelDir(), "tokens.txt")

    fun isInstalled(): Boolean =
        encoderFile().exists() && decoderFile().exists() && tokensFile().exists()

    fun installedSizeBytes(): Long {
        val dir = modelDir()
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /** Deletes all local files for this model completely. Returns true when directory is absent. */
    fun deleteModel(): Boolean {
        val dir = modelDir()
        if (!dir.exists()) return true
        return dir.deleteRecursively() && !dir.exists()
    }

    /**
     * Extracts a Sherpa-ONNX Whisper `.tar.bz2` archive into `encoder.onnx`, `decoder.onnx`, and `tokens.txt`
     * (preferring quantized `int8` variants when present) and removes the archive on success.
     */
    fun extractModelArchive(archiveFile: File): Result<Unit> = runCatching {
        require(archiveFile.exists()) { "Archive not found: ${archiveFile.name}" }
        val destDir = modelDir().apply { mkdirs() }
        val canonicalDest = destDir.canonicalPath + File.separator

        var wroteEncoder = false
        var wroteDecoder = false
        var wroteTokens = false

        TarArchiveInputStream(BZip2CompressorInputStream(BufferedInputStream(archiveFile.inputStream()))).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                if (entry.isDirectory) continue
                val baseName = File(entry.name).name
                // Reject path traversal entries (zip-slip protection).
                val checkTarget = File(destDir, baseName)
                require(checkTarget.canonicalPath.startsWith(canonicalDest)) {
                    "Refusing unsafe archive entry: ${entry.name}"
                }

                val targetFile = when {
                    baseName.endsWith("encoder.int8.onnx") -> {
                        wroteEncoder = true
                        encoderFile()
                    }
                    !wroteEncoder && baseName.endsWith("encoder.onnx") -> {
                        wroteEncoder = true
                        encoderFile()
                    }
                    baseName.endsWith("decoder.int8.onnx") -> {
                        wroteDecoder = true
                        decoderFile()
                    }
                    !wroteDecoder && baseName.endsWith("decoder.onnx") -> {
                        wroteDecoder = true
                        decoderFile()
                    }
                    baseName.endsWith("tokens.txt") -> {
                        wroteTokens = true
                        tokensFile()
                    }
                    else -> continue
                }

                val temp = File(destDir, ".tmp_${targetFile.name}")
                try {
                    temp.outputStream().use { out -> tar.copyTo(out) }
                    if (targetFile.exists()) targetFile.delete()
                    check(temp.renameTo(targetFile)) { "Failed to write ${targetFile.name}" }
                } finally {
                    temp.delete()
                }
            }
        }

        check(isInstalled()) { "Archive did not contain required encoder, decoder, and tokens files" }
        archiveFile.delete()
    }

    /** Explicit user-initiated download of a single model asset into app-private storage. */
    suspend fun downloadAsset(
        urlString: String,
        targetFile: File,
        isCancelled: () -> Boolean = { false },
        onProgress: (bytesRead: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Result<File> = withContext(Dispatchers.IO) {
        targetFile.parentFile?.mkdirs()
        val tempFile = File(targetFile.parentFile, ".tmp_${targetFile.name}")
        runCatching {
            var currentUrl = urlString
            var conn: HttpURLConnection? = null
            var redirects = 0
            while (true) {
                val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 120_000
                    instanceFollowRedirects = true
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "PodRecorder/0.1")
                }
                val code = c.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val location = c.getHeaderField("Location")
                    c.disconnect()
                    check(!location.isNullOrBlank() && redirects < 5) { "Redirect failed (HTTP $code)" }
                    currentUrl = URL(URL(currentUrl), location).toString()
                    redirects++
                    continue
                }
                conn = c
                break
            }
            try {
                check(conn.responseCode in 200..299) { "HTTP ${conn.responseCode} downloading model" }
                val total = conn.contentLengthLong
                var readTotal = 0L
                var lastReported = 0L
                conn.inputStream.use { input ->
                    tempFile.outputStream().use { out ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            if (isCancelled()) error("Download cancelled")
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            readTotal += n
                            if (readTotal - lastReported >= 512 * 1024L || (total > 0 && readTotal == total)) {
                                lastReported = readTotal
                                onProgress(readTotal, total)
                            }
                        }
                    }
                }
                if (targetFile.exists()) targetFile.delete()
                check(tempFile.renameTo(targetFile)) { "Failed to finalize ${targetFile.name}" }
                targetFile
            } finally {
                conn.disconnect()
            }
        }.onFailure {
            tempFile.delete()
        }
    }

    companion object {
        const val DEFAULT_MODEL_ID = "whisper-tiny-int8"
    }
}

/**
 * Offline Sherpa-ONNX Whisper adapter decoding audio in bounded 30 s 16 kHz mono chunks.
 * Degrades cleanly (empty segments) when no model is installed.
 */
class SherpaOnnxTranscriber(
    private val modelManager: WhisperModelManager,
) : LocalTranscriber {

    override fun isModelInstalled(): Boolean = modelManager.isInstalled()

    override suspend fun transcribe(
        audioFile: File,
        language: String,
        isCancelled: () -> Boolean,
    ): List<TranscriptSegment> = withContext(Dispatchers.IO) {
        if (!isModelInstalled() || !audioFile.exists() || isCancelled()) return@withContext emptyList()
        val whisperLang = if (language.isBlank() || language.equals("auto", ignoreCase = true)) "" else language.trim()
        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(
                sampleRate = AudioChunkDecoder.TARGET_SAMPLE_RATE,
                featureDim = 80,
            ),
            modelConfig = OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = modelManager.encoderFile().absolutePath,
                    decoder = modelManager.decoderFile().absolutePath,
                    language = whisperLang,
                    task = "transcribe",
                    enableSegmentTimestamps = true,
                ),
                tokens = modelManager.tokensFile().absolutePath,
                numThreads = 2,
                provider = "cpu",
            ),
        )

        val segments = mutableListOf<TranscriptSegment>()
        val recognizer = OfflineRecognizer(assetManager = null, config = config)
        try {
            AudioChunkDecoder.forEachChunk16k(audioFile, isCancelled = isCancelled) { samples, offsetMs, durationMs ->
                if (isCancelled()) return@forEachChunk16k
                val stream = recognizer.createStream()
                try {
                    stream.acceptWaveform(samples, AudioChunkDecoder.TARGET_SAMPLE_RATE)
                    recognizer.decode(stream)
                    val result = recognizer.getResult(stream)
                    AudioChunkDecoder.chunkResultToSegment(
                        text = result.text,
                        timestamps = result.timestamps,
                        offsetMs = offsetMs,
                        chunkDurationMs = durationMs,
                    )?.let(segments::add)
                } finally {
                    stream.release()
                }
            }
        } finally {
            recognizer.release()
        }
        segments
    }

    override fun close() = Unit
}
