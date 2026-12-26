package com.podrecorder.publish

import okhttp3.MediaType
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source
import java.io.File

enum class PodcastField {
    TITLE,
    DESCRIPTION,
    SEASON,
    EPISODE,
    AUTHOR,
    COVER_IMAGE,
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
    suspend fun upload(request: EpisodeUploadRequest, onProgress: ((Int) -> Unit)?): UploadResult =
        upload(request)
}

internal fun countingFileBody(
    file: File,
    mediaType: MediaType,
    onProgress: ((Int) -> Unit)?,
): RequestBody = object : RequestBody() {
    override fun contentType(): MediaType = mediaType
    override fun contentLength(): Long = file.length()
    override fun writeTo(sink: BufferedSink) {
        val total = file.length().coerceAtLeast(1L)
        var written = 0L
        var lastPct = -1
        file.source().use { source ->
            val buf = okio.Buffer()
            while (true) {
                val read = source.read(buf, 32L * 1024L)
                if (read == -1L) break
                sink.write(buf, read)
                written += read
                val pct = ((written * 100L) / total).toInt().coerceIn(0, 100)
                if (pct != lastPct) {
                    lastPct = pct
                    onProgress?.invoke(pct)
                }
            }
        }
    }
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
