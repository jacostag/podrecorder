package com.podrecorder.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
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

    fun rawDir(context: Context): File = File(context.filesDir, "recordings").apply { mkdirs() }
    fun modelsDir(context: Context): File = File(context.filesDir, SUB_MODELS).apply { mkdirs() }
    fun metadataDir(context: Context): File = File(context.filesDir, SUB_METADATA).apply { mkdirs() }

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
