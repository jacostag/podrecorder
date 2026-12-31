package com.podrecorder.publish

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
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
        val server = settings.servers.firstOrNull { it.id == serverId } ?: run {
            val msg = "Selected server not found"
            db.recordingDao().upsert(item.copy(uploadStatus = "FAILED", uploadError = msg))
            postUploadNotification(recordingId, title.ifBlank { item.stem }, false, msg)
            return Result.failure(workDataOf(KEY_ERROR to msg))
        }

        val audioPath = if (useProcessed && !item.processedPath.isNullOrBlank()) item.processedPath else item.rawWavPath
        val sourceAudio = File(audioPath)
        if (!sourceAudio.exists()) {
            val msg = "Audio file not found"
            db.recordingDao().upsert(item.copy(uploadStatus = "FAILED", uploadError = msg))
            postUploadNotification(recordingId, title.ifBlank { item.stem }, false, msg)
            return Result.failure(workDataOf(KEY_ERROR to msg))
        }

        // Always convert .wav uploads to MP3 using bundled FLAME encoder so servers receive MP3.
        var tempUploadMp3: File? = null
        val audio = if (sourceAudio.extension.equals("wav", ignoreCase = true)) {
            val outMp3 = File(applicationContext.cacheDir, "upload_${item.stem}.mp3")
            val bitrate = resolveUploadBitrateKbps(settings.flameBitrateKbps)
            val encoded = com.podrecorder.processing.FlameEncoder.encodeWavToMp3(sourceAudio, outMp3, bitrateKbps = bitrate)
            if (!encoded || !outMp3.exists()) {
                outMp3.delete()
                val msg = "WAV to MP3 conversion failed before upload"
                db.recordingDao().upsert(item.copy(uploadStatus = "FAILED", uploadError = msg))
                postUploadNotification(recordingId, title.ifBlank { item.stem }, false, msg)
                return Result.failure(workDataOf(KEY_ERROR to msg))
            }
            tempUploadMp3 = outMp3
            outMp3
        } else {
            sourceAudio
        }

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
        val uploadResult = try {
            dest.upload(req) { pct -> setProgressAsync(workDataOf(KEY_PROGRESS to pct)) }
        } finally {
            tempUploadMp3?.delete()
        }
        return when (val res = uploadResult) {
            is UploadResult.Success -> {
                val updated = applyUploadOutcome(item, title, description, res)
                db.recordingDao().upsert(updated)
                postUploadNotification(
                    recordingId,
                    title.ifBlank { item.stem },
                    true,
                    "Uploaded to ${server.name} as ${updated.uploadStatus.lowercase()}",
                )
                Result.success(workDataOf(KEY_STATUS to updated.uploadStatus))
            }
            is UploadResult.Failure -> {
                if (shouldRetry(res, runAttemptCount)) {
                    Result.retry()
                } else {
                    db.recordingDao().upsert(applyUploadOutcome(item, title, description, res))
                    postUploadNotification(
                        recordingId,
                        title.ifBlank { item.stem },
                        false,
                        res.message,
                    )
                    Result.failure(workDataOf(KEY_ERROR to res.message))
                }
            }
        }
    }

    private fun postUploadNotification(recordingId: Long, episodeTitle: String, success: Boolean, detail: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Episode uploads", NotificationManager.IMPORTANCE_DEFAULT),
        )
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle(if (success) "Upload complete: $episodeTitle" else "Upload failed: $episodeTitle")
            .setContentText(detail)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(applicationContext).notify(NOTIFICATION_BASE_ID + recordingId.toInt(), notification)
    }

    companion object {
        private const val CHANNEL_ID = "upload_results"
        private const val NOTIFICATION_BASE_ID = 4100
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

        internal fun resolveUploadBitrateKbps(configured: Int): Int =
            configured.takeIf { it in com.podrecorder.processing.FlameEncoder.SUPPORTED_BITRATES_KBPS } ?: 96

        internal fun applyUploadOutcome(
            item: com.podrecorder.data.RecordingEntity,
            title: String,
            description: String,
            result: UploadResult,
        ): com.podrecorder.data.RecordingEntity = when (result) {
            is UploadResult.Success -> item.copy(
                title = title,
                description = description,
                uploadStatus = if (result.published) "PUBLISHED" else "DRAFT",
                uploadError = null,
            )
            is UploadResult.Failure -> item.copy(
                uploadStatus = "FAILED",
                uploadError = result.message,
            )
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
