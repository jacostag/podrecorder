package com.podrecorder.publish

import java.io.File

enum class PodcastField {
    TITLE,
    DESCRIPTION,
    SEASON,
    EPISODE,
    AUTHOR,
    COVER_IMAGE,
    CHAPTERS_JSON,
    TRANSCRIPT_FILE,
}

data class EpisodeUploadRequest(
    val audioFile: File,
    val title: String,
    val description: String = "",
    val season: Int? = null,
    val episode: Int? = null,
    val author: String = "",
    val coverImage: File? = null,
    val chaptersJson: File? = null,
    val transcriptFile: File? = null,
    val publishImmediately: Boolean = false,
)

sealed class UploadResult {
    data class Success(val remoteEpisodeId: String?, val published: Boolean) : UploadResult()
    data class Failure(val message: String, val httpCode: Int? = null) : UploadResult()
}

interface UploadDestination {
    val id: String
    val displayName: String
    val supportedFields: Set<PodcastField>
    suspend fun upload(request: EpisodeUploadRequest): UploadResult
}

internal fun guessAudioMime(file: File): String =
    when (file.extension.lowercase()) {
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        else -> "application/octet-stream"
    }

internal fun guessImageMime(file: File): String =
    when (file.extension.lowercase()) {
        "png" -> "image/png"
        else -> "image/jpeg"
    }

internal fun normalizeBaseUrl(url: String): String = url.trim().trimEnd('/')
