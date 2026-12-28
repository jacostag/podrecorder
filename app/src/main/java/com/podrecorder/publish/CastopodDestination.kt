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

    override suspend fun testConnection(): ConnectionTestResult = withContext(Dispatchers.IO) {
        val root = normalizeBaseUrl(baseUrl)
        if (root.isBlank()) return@withContext ConnectionTestResult.Failure("Castopod URL is not configured")
        val path = if (podcastId.isNotBlank()) "/api/rest/v1/podcasts/$podcastId" else "/api/rest/v1/episodes"
        executeGetCheck(client, "$root$path", Credentials.basic(username, password), "Castopod")
    }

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
            addFormDataPart("slug", slugify(request.title))
            addFormDataPart("type", "full")
            addFormDataPart("created_by", "1")
            addFormDataPart("updated_by", "1")
            // Castopod returns HTTP 500 if `description` is omitted completely.
            addFormDataPart("description", request.description.ifBlank { request.title })
            request.season?.let { addFormDataPart("season", it.toString()) }
            request.episode?.let { addFormDataPart("episode", it.toString()) }
            addFormDataPart(
                "audio_file",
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
                val respBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val detail = extractErrorDetail(respBody)
                    val msg = if (detail != null) "Castopod HTTP ${resp.code}: $detail" else "Castopod HTTP ${resp.code}"
                    return@withContext UploadResult.Failure(msg, resp.code)
                }
                remoteId = extractEpisodeId(respBody)
            }

            val published = if (request.publishImmediately && !remoteId.isNullOrBlank()) {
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
                true
            } else {
                false
            }

            if (!remoteId.isNullOrBlank()) {
                val verify = executeGetCheck(client, "$root/api/rest/v1/episodes/$remoteId", authHeader, "Castopod")
                if (verify is ConnectionTestResult.Failure) {
                    return@withContext UploadResult.Failure(
                        "Upload sent, but verification failed (${verify.message})",
                        verify.httpCode,
                    )
                }
            }

            UploadResult.Success(remoteId, published = published)
        } catch (e: Exception) {
            UploadResult.Failure(e.message ?: "Network error uploading to Castopod")
        }
    }

    private fun extractEpisodeId(jsonText: String): String? = runCatching {
        val obj = Json.parseToJsonElement(jsonText) as? JsonObject ?: return null
        obj["id"]?.jsonPrimitive?.content
    }.getOrNull()

    private fun extractErrorDetail(jsonText: String): String? = runCatching {
        val obj = Json.parseToJsonElement(jsonText) as? JsonObject ?: return null
        val msgs = obj["messages"]
        when (msgs) {
            is kotlinx.serialization.json.JsonArray ->
                msgs.mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }
                    .joinToString("; ")
                    .ifBlank { null }
            is kotlinx.serialization.json.JsonObject ->
                msgs.values.mapNotNull { runCatching { it.jsonPrimitive.content }.getOrNull() }
                    .joinToString("; ")
                    .ifBlank { null }
            else -> obj["message"]?.jsonPrimitive?.content?.ifBlank { null }
        }
    }.getOrNull()

    private fun slugify(title: String): String =
        java.text.Normalizer.normalize(title, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .lowercase(java.util.Locale.US)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .ifBlank { "episode-${System.currentTimeMillis() / 1000}" }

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
