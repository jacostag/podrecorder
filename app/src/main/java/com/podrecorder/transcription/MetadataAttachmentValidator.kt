package com.podrecorder.transcription

import java.io.File

sealed class AttachmentValidationResult {
    data class Valid(val file: File) : AttachmentValidationResult()
    data class Invalid(val reason: String) : AttachmentValidationResult()
}

/** Validates SRT/VTT transcript attachments before saving. */
object MetadataAttachmentValidator {

    private val cueRegex = Regex("""\d{2}:\d{2}:\d{2}[,.]\d{3}\s+-->\s+\d{2}:\d{2}:\d{2}[,.]\d{3}""")

    fun validateTranscriptText(rawText: String, extension: String): String? {
        if (rawText.isBlank()) return "Transcript file is empty"
        val normalizedExt = extension.lowercase().trimStart('.')
        return when (normalizedExt) {
            "vtt" -> {
                if (!rawText.trimStart().startsWith("WEBVTT")) {
                    "VTT file must start with WEBVTT header"
                } else {
                    null
                }
            }
            "srt" -> {
                if (!cueRegex.containsMatchIn(rawText)) {
                    "SRT file contains no valid timestamp cues"
                } else {
                    null
                }
            }
            else -> "Unsupported transcript format: .$normalizedExt (expected .srt or .vtt)"
        }
    }

    /** Copies a validated SRT/VTT file into [destDir] without touching existing files on error. */
    fun importTranscriptFile(source: File, destDir: File, stem: String): AttachmentValidationResult {
        if (!source.exists() || !source.canRead()) {
            return AttachmentValidationResult.Invalid("Transcript file is unreadable")
        }
        val text = runCatching { source.readText(Charsets.UTF_8) }.getOrElse {
            return AttachmentValidationResult.Invalid("Failed to read transcript file")
        }
        val ext = source.extension.lowercase()
        validateTranscriptText(text, ext)?.let { return AttachmentValidationResult.Invalid(it) }
        return writeValidated(destDir, "${stem}.$ext", text)
    }

    private fun writeValidated(destDir: File, name: String, content: String): AttachmentValidationResult {
        destDir.mkdirs()
        val temp = File(destDir, ".tmp_$name")
        val target = File(destDir, name)
        return runCatching {
            temp.writeText(content, Charsets.UTF_8)
            if (target.exists()) target.delete()
            check(temp.renameTo(target)) { "Failed to save $name" }
            AttachmentValidationResult.Valid(target)
        }.getOrElse {
            temp.delete()
            AttachmentValidationResult.Invalid(it.message ?: "Failed to save attachment")
        }
    }
}
