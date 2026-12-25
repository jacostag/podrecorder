package com.podrecorder.transcription

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

sealed class AttachmentValidationResult {
    data class Valid(val file: File) : AttachmentValidationResult()
    data class Invalid(val reason: String) : AttachmentValidationResult()
}

/** Validates Podcasting 2.0 chapters JSON and SRT/VTT transcript attachments before saving. */
object MetadataAttachmentValidator {

    private val cueRegex = Regex("""\d{2}:\d{2}:\d{2}[,.]\d{3}\s+-->\s+\d{2}:\d{2}:\d{2}[,.]\d{3}""")

    fun validateChaptersJson(rawText: String): String? {
        if (rawText.isBlank()) return "Chapters JSON is empty"
        val element = try {
            Json.parseToJsonElement(rawText)
        } catch (e: Exception) {
            return "Invalid JSON: ${e.message ?: "parse error"}"
        }
        val obj = element as? JsonObject ?: return "Chapters JSON must be an object"
        val version = obj["version"]?.jsonPrimitive?.content
        if (version.isNullOrBlank()) return "Missing required 'version' field"
        val chapters = obj["chapters"] as? JsonArray ?: return "Missing required 'chapters' array"
        chapters.forEachIndexed { idx, entry ->
            val ch = entry as? JsonObject ?: return "Chapter $idx must be an object"
            val start = ch["startTime"]?.jsonPrimitive?.doubleOrNull
            if (start == null || start < 0.0) return "Chapter $idx missing valid non-negative 'startTime'"
        }
        return null
    }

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

    /** Copies a validated chapters JSON file into [destDir] without touching existing files on error. */
    fun importChaptersFile(source: File, destDir: File, stem: String): AttachmentValidationResult {
        if (!source.exists() || !source.canRead()) {
            return AttachmentValidationResult.Invalid("Chapters file is unreadable")
        }
        val text = runCatching { source.readText(Charsets.UTF_8) }.getOrElse {
            return AttachmentValidationResult.Invalid("Failed to read chapters file")
        }
        validateChaptersJson(text)?.let { return AttachmentValidationResult.Invalid(it) }
        return writeValidated(destDir, "${stem}_chapters.json", text)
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
