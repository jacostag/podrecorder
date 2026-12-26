package com.podrecorder.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.MediaStore
import java.io.File

/**
 * Manages clean POSIX working subfolders under `filesDir` (required for WavWriter, FLAME, and ONNX)
 * and mirrors exported artifacts to either a user-selected SAF folder or `Downloads/PodRecorder/`.
 */
object AppStorage {
    const val SUB_RAW = "raw"
    const val SUB_PROCESSED = "processed"
    const val SUB_TRANSCRIPTS = "transcripts"
    const val SUB_MODELS = "models"
    const val SUB_METADATA = "metadata"

    data class StorageUsage(
        val rawBytes: Long = 0L,
        val processedBytes: Long = 0L,
        val transcriptsBytes: Long = 0L,
        val modelsBytes: Long = 0L,
    ) {
        val totalBytes: Long get() = rawBytes + processedBytes + transcriptsBytes + modelsBytes
    }

    fun rawDir(context: Context): File = File(context.filesDir, "recordings").apply { mkdirs() }
    fun modelsDir(context: Context): File = File(context.filesDir, SUB_MODELS).apply { mkdirs() }
    fun metadataDir(context: Context): File = File(context.filesDir, SUB_METADATA).apply { mkdirs() }

    /** Computes app-private storage usage across raw/processed audio, transcripts, and models. */
    fun computeUsage(context: Context): StorageUsage {
        val rawDir = File(context.filesDir, "recordings")
        var raw = 0L
        var processed = 0L
        if (rawDir.exists()) {
            rawDir.walkTopDown().filter { it.isFile }.forEach { f ->
                if (f.name.contains("_enhanced")) processed += f.length() else raw += f.length()
            }
        }
        val transcripts = dirSize(File(context.filesDir, SUB_TRANSCRIPTS))
        val models = dirSize(File(context.filesDir, SUB_MODELS))
        return StorageUsage(rawBytes = raw, processedBytes = processed, transcriptsBytes = transcripts, modelsBytes = models)
    }

    /**
     * Deletes raw WAV files ONLY when a valid, non-empty processed file already exists for that recording.
     * Returns (deletedFileCount, bytesFreed).
     */
    fun deleteProcessedRawWavs(recordings: List<RecordingEntity>): Pair<Int, Long> {
        var count = 0
        var freed = 0L
        for (rec in recordings) {
            val processed = rec.processedPath?.let(::File) ?: continue
            if (!processed.exists() || processed.length() <= 0L) continue
            val raw = File(rec.rawWavPath)
            if (!raw.exists() || raw.canonicalPath == processed.canonicalPath) continue
            val size = raw.length()
            if (raw.delete()) {
                count++
                freed += size
            }
        }
        return count to freed
    }

    /** Returns available free bytes on the filesystem backing app-private raw recordings. */
    fun availableBytes(context: Context): Long =
        runCatching { StatFs(rawDir(context).path).availableBytes }.getOrDefault(0L)

    /** Formats a pre-roll recording format + estimated remaining time label (e.g. `48 kHz · 24-bit WAV · ~14h free`). */
    fun formatHeadroomLabel(
        freeBytes: Long,
        sampleRateHz: Int = 48_000,
        isLowResBt: Boolean = false,
    ): String {
        val formatPrefix = if (isLowResBt) "8–16 kHz · BT Mono" else "${sampleRateHz / 1000} kHz · 24-bit WAV"
        if (freeBytes <= 0L) return formatPrefix
        val bytesPerSecond = if (isLowResBt) 16_000L * 2L else sampleRateHz.toLong() * 3L
        val totalMinutes = (freeBytes / bytesPerSecond) / 60L
        val timeText = when {
            totalMinutes >= 120L -> "~${totalMinutes / 60L}h free"
            totalMinutes >= 60L -> String.format(java.util.Locale.US, "~%.1fh free", totalMinutes / 60.0)
            totalMinutes >= 1L -> "~${totalMinutes}m free"
            else -> "< 1m free"
        }
        return "$formatPrefix · $timeText"
    }

    private fun dirSize(dir: File): Long =
        if (!dir.exists()) 0L else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /** Mirrors [file] to the user's chosen SAF folder or `Downloads/PodRecorder/<subfolder>/`. */
    fun syncExport(context: Context, file: File, subfolder: String, safTreeUriString: String?): Boolean {
        if (!file.exists()) return false
        val mime = when (file.extension.lowercase()) {
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "json" -> "application/json"
            "vtt" -> "text/vtt"
            "srt" -> "application/x-subrip"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            else -> "application/octet-stream"
        }

        if (!safTreeUriString.isNullOrBlank()) {
            return runCatching {
                val treeUri = Uri.parse(safTreeUriString)
                val parentDocId = DocumentsContract.getTreeDocumentId(treeUri)
                val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, parentDocId)
                val subDocUri = DocumentsContract.createDocument(
                    context.contentResolver,
                    parentDocUri,
                    DocumentsContract.Document.MIME_TYPE_DIR,
                    subfolder,
                ) ?: parentDocUri
                val docUri = DocumentsContract.createDocument(
                    context.contentResolver,
                    subDocUri,
                    mime,
                    file.name,
                ) ?: return@runCatching false
                context.contentResolver.openOutputStream(docUri)?.use { out ->
                    file.inputStream().use { input -> input.copyTo(out) }
                } ?: return@runCatching false
                true
            }.getOrDefault(false)
        }

        // Default: visible Downloads/PodRecorder/<subfolder>/ via MediaStore on API 29+.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, file.name)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(
                        MediaStore.Downloads.RELATIVE_PATH,
                        "${Environment.DIRECTORY_DOWNLOADS}/PodRecorder/$subfolder",
                    )
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val itemUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return@runCatching false
                resolver.openOutputStream(itemUri)?.use { out ->
                    file.inputStream().use { input -> input.copyTo(out) }
                } ?: return@runCatching false
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(itemUri, values, null, null)
                true
            }.getOrDefault(false)
        }
        return false
    }
}
