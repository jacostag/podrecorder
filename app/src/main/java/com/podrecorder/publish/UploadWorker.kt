package com.podrecorder.publish

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.podrecorder.data.CredentialStore
import com.podrecorder.data.RecordingDatabase
import com.podrecorder.data.ServerType
import com.podrecorder.data.SettingsPreferences
import kotlinx.coroutines.flow.first
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Background WorkManager uploader with live progress % and exponential backoff retry on transient errors. */
class UploadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val recordingId = inputData.getLong(KEY_RECORDING_ID, -1L)
        val serverId = inputData.getString(KEY_SERVER_ID).orEmpty()
        val title = inputData.getString(KEY_TITLE).orEmpty()
        val description = inputData.getString(KEY_DESCRIPTION).orEmpty()
        val useProcessed = inputData.getBoolean(KEY_USE_PROCESSED, true)
        val saveAsDraft = inputData.getBoolean(KEY_SAVE_AS_DRAFT, false)

        if (recordingId <= 0L || serverId.isBlank()) {
            return Result.failure(workDataOf(KEY_ERROR to "Missing upload parameters"))
        }

        val db = RecordingDatabase.getInstance(applicationContext)
        val item = db.recordingDao().getById(recordingId)
            ?: return Result.failure(workDataOf(KEY_ERROR to "Recording not found"))
        val settings = SettingsPreferences(applicationContext).settings.first()
        val server = settings.servers.firstOrNull { it.id == serverId }
            ?: return Result.failure(workDataOf(KEY_ERROR to "Selected server not found"))

        val audioPath = if (useProcessed && !item.processedPath.isNullOrBlank()) item.processedPath else item.rawWavPath
        val audio = File(audioPath)
        if (!audio.exists()) return Result.failure(workDataOf(KEY_ERROR to "Audio file not found"))

        val credentialStore = CredentialStore(applicationContext)
        val dest: UploadDestination = if (server.serverType == ServerType.CASTOPOD) {
            CastopodDestination(
                baseUrl = server.baseUrl,
                podcastId = server.podcastId,
                username = credentialStore.getSecret(CredentialStore.serverUserKey(server.id)).orEmpty(),
                password = credentialStore.getSecret(CredentialStore.serverPassKey(server.id)).orEmpty(),
            )
        } else {
            KutPodDestination(
                baseUrl = server.baseUrl,
                bearerToken = credentialStore.getSecret(CredentialStore.serverTokenKey(server.id)).orEmpty(),
            )
        }

        val req = EpisodeUploadRequest(
            audioFile = audio,
            title = title,
            description = description,
            season = item.season,
            episode = item.episode,
            author = item.author,
            coverImage = item.coverPath?.let(::File),
            transcriptFile = item.transcriptPath?.let(::File),
            publishImmediately = !saveAsDraft,
        )

        setProgress(workDataOf(KEY_PROGRESS to 0))
        return when (val res = dest.upload(req) { pct -> setProgressAsync(workDataOf(KEY_PROGRESS to pct)) }) {
            is UploadResult.Success -> {
                val stateLabel = if (res.published) "PUBLISHED" else "DRAFT"
                db.recordingDao().upsert(
                    item.copy(
                        title = title,
                        description = description,
                        uploadStatus = stateLabel,
                    ),
                )
                Result.success(workDataOf(KEY_STATUS to stateLabel))
            }
            is UploadResult.Failure -> {
                if (shouldRetry(res, runAttemptCount)) {
                    Result.retry()
                } else {
                    Result.failure(workDataOf(KEY_ERROR to res.message))
                }
            }
        }
    }

    companion object {
        const val KEY_RECORDING_ID = "recording_id"
        const val KEY_SERVER_ID = "server_id"
        const val KEY_TITLE = "title"
        const val KEY_DESCRIPTION = "description"
        const val KEY_USE_PROCESSED = "use_processed"
        const val KEY_SAVE_AS_DRAFT = "save_as_draft"
        const val KEY_PROGRESS = "progress"
        const val KEY_STATUS = "status"
        const val KEY_ERROR = "error"
        private const val MAX_RETRIES = 3

        fun shouldRetry(failure: UploadResult.Failure, attemptCount: Int): Boolean {
            if (attemptCount >= MAX_RETRIES) return false
            val code = failure.httpCode
            return code == null || code >= 500 || code == 429
        }

        fun buildRequest(
            recordingId: Long,
            serverId: String,
            title: String,
            description: String,
            useProcessed: Boolean,
            saveAsDraft: Boolean,
        ): OneTimeWorkRequest = OneTimeWorkRequestBuilder<UploadWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .setInputData(
                workDataOf(
                    KEY_RECORDING_ID to recordingId,
                    KEY_SERVER_ID to serverId,
                    KEY_TITLE to title,
                    KEY_DESCRIPTION to description,
                    KEY_USE_PROCESSED to useProcessed,
                    KEY_SAVE_AS_DRAFT to saveAsDraft,
                ),
            )
            .build()

        fun enqueue(
            context: Context,
            recordingId: Long,
            serverId: String,
            title: String,
            description: String,
            useProcessed: Boolean,
            saveAsDraft: Boolean,
        ): UUID {
            val req = buildRequest(recordingId, serverId, title, description, useProcessed, saveAsDraft)
            WorkManager.getInstance(context).enqueue(req)
            return req.id
        }
    }
}
