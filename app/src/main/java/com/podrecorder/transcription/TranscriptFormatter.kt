package com.podrecorder.transcription

import java.io.File
import java.util.Locale

/** Pure SRT/WebVTT formatter keeping timestamps strictly clamped to exported audio duration. */
object TranscriptFormatter {

    /**
     * Always prefers the processed/silence-trimmed export over the raw WAV so
     * generated SRT/VTT timestamps match the published episode timeline.
     */
    fun targetAudioFile(rawWav: File, processedPath: String?): File {
        val processed = processedPath?.let { File(it) }
        return if (processed != null && processed.exists()) processed else rawWav
    }

    fun format(
        segments: List<TranscriptSegment>,
        format: TranscriptFormat,
        audioDurationMs: Long,
    ): String {
        val clamped = segments.mapNotNull { seg ->
            val start = seg.startMs.coerceIn(0L, audioDurationMs.coerceAtLeast(0L))
            val end = seg.endMs.coerceIn(start, audioDurationMs.coerceAtLeast(start))
            val text = seg.text.trim()
            if (text.isEmpty() || end <= start) null else TranscriptSegment(start, end, text)
        }
        return when (format) {
            TranscriptFormat.SRT -> buildString {
                clamped.forEachIndexed { idx, seg ->
                    appendLine(idx + 1)
                    appendLine("${formatTimestamp(seg.startMs, ',')} --> ${formatTimestamp(seg.endMs, ',')}")
                    appendLine(seg.text)
                    appendLine()
                }
            }.trimEnd() + if (clamped.isNotEmpty()) "\n" else ""

            TranscriptFormat.VTT -> buildString {
                appendLine("WEBVTT")
                if (clamped.isNotEmpty()) appendLine()
                clamped.forEach { seg ->
                    appendLine("${formatTimestamp(seg.startMs, '.')} --> ${formatTimestamp(seg.endMs, '.')}")
                    appendLine(seg.text)
                    appendLine()
                }
            }.trimEnd() + "\n"
        }
    }

    fun writeTranscriptFile(
        outputDir: File,
        stem: String,
        format: TranscriptFormat,
        segments: List<TranscriptSegment>,
        audioDurationMs: Long,
    ): File {
        outputDir.mkdirs()
        val target = File(outputDir, "$stem.${format.extension}")
        val temp = File(outputDir, ".tmp_$stem.${format.extension}")
        val content = format(segments, format, audioDurationMs)
        temp.writeText(content, Charsets.UTF_8)
        if (target.exists()) target.delete()
        check(temp.renameTo(target)) { "Failed to write transcript file ${target.name}" }
        return target
    }

    private fun formatTimestamp(ms: Long, millisSeparator: Char): String {
        val totalMs = ms.coerceAtLeast(0L)
        val hours = totalMs / 3_600_000L
        val minutes = (totalMs % 3_600_000L) / 60_000L
        val seconds = (totalMs % 60_000L) / 1_000L
        val millis = totalMs % 1_000L
        return String.format(
            Locale.US,
            "%02d:%02d:%02d%c%03d",
            hours,
            minutes,
            seconds,
            millisSeparator,
            millis,
        )
    }
}
