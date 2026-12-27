package com.podrecorder.wear

import android.content.Context
import com.google.android.gms.wearable.ChannelClient
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

sealed class TransferResult {
    data object Sent : TransferResult()
    data object Cancelled : TransferResult()
    data object NoPhoneConnected : TransferResult()
    data class Failed(val reason: String) : TransferResult()
}

data class TransferProgress(
    val phaseLabel: String,
    val fraction: Float,
)

/**
 * Streams watch-recorded WAV files to the paired phone via Wear OS Data Layer [ChannelClient]
 * and awaits a `/podrecorder/ack` or `/podrecorder/nack` message before marking the recording Sent.
 */
object WearTransferClient {
    const val TRANSFER_PATH_PREFIX = "/podrecorder/transfer/"
    const val ACK_PATH = "/podrecorder/ack"
    const val NACK_PATH = "/podrecorder/nack"
    const val SYNC_REQUEST_PATH = "/podrecorder/sync_request"
    const val SYNC_RESPONSE_PATH = "/podrecorder/sync_response"
    private const val ACK_TIMEOUT_MS = 60_000L
    private const val SYNC_TIMEOUT_MS = 12_000L

    /**
     * Asks the paired phone for the stems of all `"Wear OS"` recordings currently in its Library
     * and replaces the watch's local `sent_stems` set. Returns true if synced with the phone.
     */
    suspend fun syncSentStems(context: Context): Boolean = withContext(Dispatchers.IO) {
        val nodes = runCatching {
            Wearable.getNodeClient(context).connectedNodes.await()
        }.getOrNull().orEmpty()
        val targetNode = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull() ?: return@withContext false

        val responseDeferred = CompletableDeferred<Set<String>>()
        val messageClient = Wearable.getMessageClient(context)
        val listener = MessageClient.OnMessageReceivedListener { event ->
            if (event.path == SYNC_RESPONSE_PATH) {
                val stems = event.data.toString(Charsets.UTF_8)
                    .lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .toSet()
                responseDeferred.complete(stems)
            }
        }
        messageClient.addListener(listener)
        try {
            messageClient.sendMessage(targetNode.id, SYNC_REQUEST_PATH, ByteArray(0)).await()
            val stems = withTimeoutOrNull(SYNC_TIMEOUT_MS) { responseDeferred.await() } ?: return@withContext false
            WearRecordingsStore.replaceSentStems(context, stems)
            true
        } catch (_: Throwable) {
            false
        } finally {
            messageClient.removeListener(listener)
        }
    }

    suspend fun sendToPhone(
        context: Context,
        item: WatchRecording,
        onProgress: (TransferProgress) -> Unit = {},
        isCancelled: () -> Boolean = { false },
    ): TransferResult = withContext(Dispatchers.IO) {
        val nodes = runCatching {
            Wearable.getNodeClient(context).connectedNodes.await()
        }.getOrElse {
            return@withContext TransferResult.Failed(it.message ?: "Bluetooth error")
        }

        val targetNode = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
            ?: return@withContext TransferResult.NoPhoneConnected

        if (isCancelled()) return@withContext TransferResult.Cancelled

        // Lossless FLAC compression before sending (~45–55% smaller => ~2x faster BT transfer).
        val tempFlac = File(context.cacheDir, "${item.stem}.flac")
        onProgress(TransferProgress("Compressing FLAC…", 0f))
        val useFlac = WearFlacEncoder.encodeWavToFlac(
            wavFile = item.file,
            outFlac = tempFlac,
            onProgress = { p -> onProgress(TransferProgress("Compressing FLAC…", p)) },
            isCancelled = isCancelled,
        ) && tempFlac.exists() && tempFlac.length() in 1L until item.file.length()

        if (isCancelled()) {
            tempFlac.delete()
            return@withContext TransferResult.Cancelled
        }

        val payloadFile = if (useFlac) tempFlac else item.file
        val ext = if (useFlac) "flac" else "wav"

        val ackDeferred = CompletableDeferred<Pair<Boolean, String?>>()
        val messageClient = Wearable.getMessageClient(context)
        val listener = MessageClient.OnMessageReceivedListener { event ->
            val parts = event.data.toString(Charsets.UTF_8).split('|', limit = 2)
            val stemPayload = parts[0]
            val reason = parts.getOrNull(1)
            if (stemPayload == item.stem) {
                when (event.path) {
                    ACK_PATH -> ackDeferred.complete(true to null)
                    NACK_PATH -> ackDeferred.complete(false to reason)
                }
            }
        }

        messageClient.addListener(listener)
        val channelClient = Wearable.getChannelClient(context)
        var channel: ChannelClient.Channel? = null
        try {
            onProgress(TransferProgress("Sending…", 0f))
            channel = channelClient.openChannel(
                targetNode.id,
                "$TRANSFER_PATH_PREFIX${item.stem}.$ext",
            ).await()

            val totalBytes = payloadFile.length().coerceAtLeast(1L)
            var sentBytes = 0L
            val buf = ByteArray(32 * 1024)
            channelClient.getOutputStream(channel).await().use { output ->
                payloadFile.inputStream().use { input ->
                    while (true) {
                        if (isCancelled()) {
                            return@withContext TransferResult.Cancelled
                        }
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        sentBytes += read
                        onProgress(
                            TransferProgress(
                                "Sending…",
                                (sentBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f),
                            ),
                        )
                    }
                }
                output.flush()
            }

            if (isCancelled()) return@withContext TransferResult.Cancelled
            onProgress(TransferProgress("Waiting for phone…", 1f))
            val result = withTimeoutOrNull(ACK_TIMEOUT_MS) { ackDeferred.await() }
            when (result?.first) {
                true -> {
                    WearRecordingsStore.markSent(context, item.stem)
                    TransferResult.Sent
                }
                false -> TransferResult.Failed(result.second ?: "Phone failed to save")
                null -> TransferResult.Failed("No confirmation from phone")
            }
        } catch (_: CancellationException) {
            TransferResult.Cancelled
        } catch (t: Throwable) {
            if (isCancelled()) TransferResult.Cancelled
            else TransferResult.Failed(t.message ?: "Transfer failed")
        } finally {
            messageClient.removeListener(listener)
            channel?.let { runCatching { channelClient.close(it) } }
            tempFlac.delete()
        }
    }
}
