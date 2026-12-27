package com.podrecorder.wear

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import com.podrecorder.MainActivity
import com.podrecorder.R
import com.podrecorder.capture.AudioImporter
import com.podrecorder.data.AppStorage
import com.podrecorder.data.RecordingDatabase
import com.podrecorder.data.RecordingEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.io.File

/**
 * Receives uncompressed WAV recordings streamed from the PodRecorder Wear OS companion app
 * over [ChannelClient], stores them as canonical 48 kHz mono 24-bit WAV in the phone Library
 * with `micLabel = "Wear OS"`, notifies the user, and ACKs back to the watch.
 */
class WearTransferReceiverService : WearableListenerService() {

    override fun onChannelOpened(channel: ChannelClient.Channel) {
        super.onChannelOpened(channel)
        if (!channel.path.startsWith(TRANSFER_PATH_PREFIX)) return

        val appCtx = applicationContext
        val rawName = channel.path.removePrefix(TRANSFER_PATH_PREFIX).substringBefore('/')
        val ext = rawName.substringAfterLast('.', "wav").lowercase().let {
            if (it == "flac") "flac" else "wav"
        }
        val stem = rawName.substringBeforeLast('.')
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .trim('_')
            .ifBlank { "wear_${System.currentTimeMillis()}" }

        processScope.launch {
            val channelClient = Wearable.getChannelClient(appCtx)
            val tempDir = File(appCtx.cacheDir, "wear_rx_${System.nanoTime()}").apply { mkdirs() }
            val tempFile = File(tempDir, "$stem.$ext")
            try {
                channelClient.getInputStream(channel).await().use { input ->
                    tempFile.outputStream().use { output ->
                        input.copyTo(output, bufferSize = 32 * 1024)
                    }
                }
                check(tempFile.exists() && tempFile.length() > 44L) { "Empty transfer" }

                val db = RecordingDatabase.getInstance(appCtx)
                val isDuplicate = db.recordingDao().getAll().any { rec ->
                    val base = DUPLICATE_SUFFIX_REGEX.matchEntire(rec.stem)?.groupValues?.get(1) ?: rec.stem
                    rec.micLabel.equals("Wear OS", ignoreCase = true) && (rec.stem == stem || base == stem)
                }
                val imported = AudioImporter.importToCanonicalWav(
                    context = appCtx,
                    uri = Uri.fromFile(tempFile),
                    recordingsDir = AppStorage.rawDir(appCtx),
                )
                db.recordingDao().upsert(
                    RecordingEntity(
                        stem = imported.stem,
                        rawWavPath = imported.wavFile.absolutePath,
                        durationMs = imported.durationMs,
                        micLabel = "Wear OS",
                    ),
                )
                sendAck(appCtx, channel.nodeId, ACK_PATH, stem)
                runCatching { showReceivedNotification(appCtx, stem, imported.stem, imported.durationMs, isDuplicate) }
                Log.i(TAG, "Imported Wear OS recording: ${imported.stem} (dup=$isDuplicate, ${imported.durationMs} ms)")
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to receive Wear OS recording $stem", t)
                val reason = (t.message ?: t.javaClass.simpleName).take(80)
                sendAck(appCtx, channel.nodeId, NACK_PATH, "$stem|$reason")
            } finally {
                tempDir.deleteRecursively()
                runCatching { channelClient.close(channel) }
            }
        }
    }

    private suspend fun sendAck(context: android.content.Context, nodeId: String, path: String, payload: String) {
        runCatching {
            Wearable.getMessageClient(context)
                .sendMessage(nodeId, path, payload.toByteArray(Charsets.UTF_8))
                .await()
        }.onFailure {
            Log.w(TAG, "Failed to send $path for $payload", it)
        }
    }

    private fun showReceivedNotification(
        context: android.content.Context,
        originalStem: String,
        savedStem: String,
        durationMs: Long,
        isDuplicate: Boolean,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(
                    NOTIF_CHANNEL_ID,
                    "Watch Transfers",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ),
            )
        }
        val openIntent = PendingIntent.getActivity(
            context,
            savedStem.hashCode(),
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val totalSec = durationMs / 1000L
        val durText = String.format(java.util.Locale.US, "%02d:%02d", totalSec / 60L, totalSec % 60L)
        val title = if (isDuplicate) "Duplicate watch recording saved" else "Watch recording saved"
        val body = if (isDuplicate) {
            "$originalStem already existed — saved copy as $savedStem ($durText)"
        } else {
            "$savedStem ($durText) added to Library"
        }
        val notif = NotificationCompat.Builder(context, NOTIF_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher_round)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(openIntent)
            .setAutoCancel(true)
            .build()
        nm.notify(savedStem.hashCode(), notif)
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        super.onMessageReceived(messageEvent)
        if (messageEvent.path != SYNC_REQUEST_PATH) return
        val appCtx = applicationContext
        processScope.launch {
            val db = RecordingDatabase.getInstance(appCtx)
            val stems = db.recordingDao().getAll()
                .filter { it.micLabel.equals("Wear OS", ignoreCase = true) }
                .flatMap { rec ->
                    val base = DUPLICATE_SUFFIX_REGEX.matchEntire(rec.stem)?.groupValues?.get(1) ?: rec.stem
                    if (base != rec.stem) listOf(rec.stem, base) else listOf(rec.stem)
                }
                .distinct()
            val payload = stems.joinToString("\n").toByteArray(Charsets.UTF_8)
            runCatching {
                Wearable.getMessageClient(appCtx)
                    .sendMessage(messageEvent.sourceNodeId, SYNC_RESPONSE_PATH, payload)
                    .await()
            }.onFailure {
                Log.w(TAG, "Failed to send $SYNC_RESPONSE_PATH", it)
            }
        }
    }

    companion object {
        private const val TAG = "WearTransferReceiver"
        // Process-scoped so Play Services unbinding WearableListenerService never cancels active transfers/syncs.
        private val processScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        const val TRANSFER_PATH_PREFIX = "/podrecorder/transfer/"
        const val ACK_PATH = "/podrecorder/ack"
        const val NACK_PATH = "/podrecorder/nack"
        const val SYNC_REQUEST_PATH = "/podrecorder/sync_request"
        const val SYNC_RESPONSE_PATH = "/podrecorder/sync_response"
        private const val NOTIF_CHANNEL_ID = "wear_transfer"
        private val DUPLICATE_SUFFIX_REGEX = Regex("^(wear_\\d{8}_\\d{6})_\\d+$")
    }
}
