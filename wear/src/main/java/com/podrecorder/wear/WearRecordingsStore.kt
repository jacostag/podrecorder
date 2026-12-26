package com.podrecorder.wear

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class WatchRecording(
    val stem: String,
    val file: File,
    val durationMs: Long,
    val sizeBytes: Long,
    val formatLabel: String,
    val createdAtMs: Long,
    val isSent: Boolean,
)

/**
 * Manages watch-local WAV recordings and persists which stems were confirmed by the phone.
 */
object WearRecordingsStore {
    private const val PREFS_NAME = "wear_recordings"
    private const val KEY_SENT_STEMS = "sent_stems"

    fun recordingsDir(context: Context): File =
        File(context.filesDir, "recordings").apply { mkdirs() }

    fun newStem(nowMs: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
        return "wear_$stamp"
    }

    fun listRecordings(context: Context): List<WatchRecording> {
        val sent = getSentStems(context)
        val dir = recordingsDir(context)
        return dir.listFiles()
            ?.filter { it.isFile && it.extension.equals("wav", ignoreCase = true) && it.length() > WearWavWriter.HEADER_SIZE }
            ?.sortedByDescending { it.lastModified() }
            ?.map { file ->
                val meta = readWavMeta(file)
                val stem = file.nameWithoutExtension
                WatchRecording(
                    stem = stem,
                    file = file,
                    durationMs = meta.durationMs,
                    sizeBytes = file.length(),
                    formatLabel = meta.formatLabel,
                    createdAtMs = file.lastModified(),
                    isSent = stem in sent,
                )
            }
            .orEmpty()
    }

    fun markSent(context: Context, stem: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val updated = prefs.getStringSet(KEY_SENT_STEMS, emptySet()).orEmpty().toMutableSet()
        updated.add(stem)
        prefs.edit().putStringSet(KEY_SENT_STEMS, updated).apply()
    }

    fun replaceSentStems(context: Context, stems: Set<String>) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_SENT_STEMS, stems.toSet())
            .apply()
    }

    fun deleteRecording(context: Context, item: WatchRecording): Boolean {
        val deleted = item.file.delete()
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val current = prefs.getStringSet(KEY_SENT_STEMS, emptySet()).orEmpty()
        if (item.stem in current) {
            val updated = current.toMutableSet().apply { remove(item.stem) }
            prefs.edit().putStringSet(KEY_SENT_STEMS, updated).apply()
        }
        return deleted
    }

    private fun getSentStems(context: Context): Set<String> =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(KEY_SENT_STEMS, emptySet())
            .orEmpty()

    internal data class WavMeta(val durationMs: Long, val formatLabel: String)

    internal fun readWavMeta(file: File): WavMeta {
        return runCatching {
            RandomAccessFile(file, "r").use { raf ->
                val header = ByteArray(WearWavWriter.HEADER_SIZE)
                raf.readFully(header)
                val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                val sampleRate = buf.getInt(24)
                val byteRate = buf.getInt(28)
                val bitsPerSample = buf.getShort(34).toInt()
                val dataBytes = (file.length() - WearWavWriter.HEADER_SIZE).coerceAtLeast(0L)
                val durationMs = if (byteRate > 0) (dataBytes * 1000L) / byteRate else 0L
                val kHz = if (sampleRate == 44_100) "44.1" else (sampleRate / 1000).toString()
                WavMeta(durationMs = durationMs, formatLabel = "${kHz}kHz/${bitsPerSample}b")
            }
        }.getOrDefault(WavMeta(0L, "WAV"))
    }
}
