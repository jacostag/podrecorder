package com.podrecorder.publish

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Castopod REST API adapter (`restapi.enabled=true`, HTTP Basic Auth).
 * Uploads default to Draft; immediate publish calls `POST /api/rest/v1/episodes/{id}/publish`.
 */
class CastopodDestination(
    private val baseUrl: String,
    private val podcastId: String,
    private val username: String,
    private val password: String,
    private val client: OkHttpClient = OkHttpClient(),
) : UploadDestination {

    override val id: String = ID
    override val displayName: String = "Castopod"
    override val supportedFields: Set<PodcastField> = SUPPORTED_FIELDS

    override suspend fun upload(request: EpisodeUploadRequest): UploadResult = upload(request, null)

    override suspend fun upload(
        request: EpisodeUploadRequest,
        onProgress: ((Int) -> Unit)?,
    ): UploadResult = withContext(Dispatchers.IO) {
        val root = normalizeBaseUrl(baseUrl)
        if (root.isBlank()) return@withContext UploadResult.Failure("Castopod URL is not configured")
        if (podcastId.isBlank()) return@withContext UploadResult.Failure("Castopod podcast ID is not configured")
        if (!request.audioFile.exists()) return@withContext UploadResult.Failure("Audio file not found")

        val authHeader = Credentials.basic(username, password)
        val body = MultipartBody.Builder().setType(MultipartBody.FORM).apply {
            addFormDataPart("podcast_id", podcastId)
            addFormDataPart("title", request.title)
            if (request.description.isNotBlank()) addFormDataPart("description", request.description)
            request.season?.let { addFormDataPart("season", it.toString()) }
            request.episode?.let { addFormDataPart("episode", it.toString()) }
            addFormDataPart(
                "audio",
                request.audioFile.name,
                countingFileBody(request.audioFile, guessAudioMime(request.audioFile).toMediaType(), onProgress),
            )
            request.coverImage?.takeIf { it.exists() }?.let { cover ->
                addFormDataPart("cover", cover.name, cover.asRequestBody(guessImageMime(cover).toMediaType()))
            }
        }.build()

        val createReq = Request.Builder()
            .url("$root/api/rest/v1/episodes")
            .header("Authorization", authHeader)
            .post(body)
            .build()

        try {
            val remoteId: String?
            client.newCall(createReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext UploadResult.Failure("Castopod HTTP ${resp.code}", resp.code)
                }
                remoteId = extractEpisodeId(resp.body?.string().orEmpty())
            }

            if (request.publishImmediately && !remoteId.isNullOrBlank()) {
                val publishReq = Request.Builder()
                    .url("$root/api/rest/v1/episodes/$remoteId/publish")
                    .header("Authorization", authHeader)
                    .post("".toRequestBody(null))
                    .build()
                client.newCall(publishReq).execute().use { pubResp ->
                    if (!pubResp.isSuccessful) {
                        return@withContext UploadResult.Failure(
                            "Uploaded as draft, but publish failed (HTTP ${pubResp.code})",
                            pubResp.code,
                        )
                    }
                }
                return@withContext UploadResult.Success(remoteId, published = true)
            }

            UploadResult.Success(remoteId, published = false)
        } catch (e: Exception) {
            UploadResult.Failure(e.message ?: "Network error uploading to Castopod")
        }
    }

    private fun extractEpisodeId(jsonText: String): String? = runCatching {
        val obj = Json.parseToJsonElement(jsonText) as? JsonObject ?: return null
        obj["id"]?.jsonPrimitive?.content
    }.getOrNull()

    companion object {
        const val ID = "castopod"
        val SUPPORTED_FIELDS: Set<PodcastField> = setOf(
            PodcastField.TITLE,
            PodcastField.DESCRIPTION,
            PodcastField.SEASON,
            PodcastField.EPISODE,
            PodcastField.COVER_IMAGE,
        )
    }
}
