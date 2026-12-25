package com.podrecorder.publish

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody

/**
 * KutPod `/api/` client adapter (Bearer Token auth).
 * Supports full Podcasting 2.0 attachments and defaults to `status=draft`.
 */
class KutPodDestination(
    private val baseUrl: String,
    private val bearerToken: String,
    private val client: OkHttpClient = OkHttpClient(),
) : UploadDestination {

    override val id: String = ID
    override val displayName: String = "KutPod"
    override val supportedFields: Set<PodcastField> = SUPPORTED_FIELDS

    override suspend fun upload(request: EpisodeUploadRequest): UploadResult = withContext(Dispatchers.IO) {
        val root = normalizeBaseUrl(baseUrl)
        if (root.isBlank()) return@withContext UploadResult.Failure("KutPod URL is not configured")
        if (bearerToken.isBlank()) return@withContext UploadResult.Failure("KutPod bearer token is not configured")
        if (!request.audioFile.exists()) return@withContext UploadResult.Failure("Audio file not found")

        val body = MultipartBody.Builder().setType(MultipartBody.FORM).apply {
            addFormDataPart("title", request.title)
            addFormDataPart("status", if (request.publishImmediately) "published" else "draft")
            if (request.description.isNotBlank()) addFormDataPart("description", request.description)
            request.season?.let { addFormDataPart("season", it.toString()) }
            request.episode?.let { addFormDataPart("episode", it.toString()) }
            if (request.author.isNotBlank()) addFormDataPart("author", request.author)
            addFormDataPart(
                "audio",
                request.audioFile.name,
                request.audioFile.asRequestBody(guessAudioMime(request.audioFile).toMediaType()),
            )
            request.coverImage?.takeIf { it.exists() }?.let { cover ->
                addFormDataPart("cover", cover.name, cover.asRequestBody(guessImageMime(cover).toMediaType()))
            }
            request.chaptersJson?.takeIf { it.exists() }?.let { chapters ->
                addFormDataPart("chapters", chapters.name, chapters.asRequestBody("application/json".toMediaType()))
            }
            request.transcriptFile?.takeIf { it.exists() }?.let { transcript ->
                val mime = if (transcript.extension.lowercase() == "vtt") "text/vtt" else "application/x-subrip"
                addFormDataPart("transcript", transcript.name, transcript.asRequestBody(mime.toMediaType()))
            }
        }.build()

        val httpReq = Request.Builder()
            .url("$root/api/episodes")
            .header("Authorization", "Bearer $bearerToken")
            .post(body)
            .build()

        try {
            client.newCall(httpReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext UploadResult.Failure("KutPod HTTP ${resp.code}", resp.code)
                }
                val id = extractEpisodeId(resp.body?.string().orEmpty())
                UploadResult.Success(id, published = request.publishImmediately)
            }
        } catch (e: Exception) {
            UploadResult.Failure(e.message ?: "Network error uploading to KutPod")
        }
    }

    private fun extractEpisodeId(jsonText: String): String? = runCatching {
        val obj = Json.parseToJsonElement(jsonText) as? JsonObject ?: return null
        obj["id"]?.jsonPrimitive?.content
    }.getOrNull()

    companion object {
        const val ID = "kutpod"
        val SUPPORTED_FIELDS: Set<PodcastField> = PodcastField.entries.toSet()
    }
}
