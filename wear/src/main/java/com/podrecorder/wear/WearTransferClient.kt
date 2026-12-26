package com.podrecorder.wear

import android.content.Context
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed class TransferResult {
    data object Sent : TransferResult()
    data object NoPhoneConnected : TransferResult()
    data class Failed(val reason: String) : TransferResult()
}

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

    suspend fun sendToPhone(context: Context, item: WatchRecording): TransferResult = withContext(Dispatchers.IO) {
        val nodes = runCatching {
            Wearable.getNodeClient(context).connectedNodes.await()
        }.getOrElse {
            return@withContext TransferResult.Failed(it.message ?: "Bluetooth error")
        }

        val targetNode = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
            ?: return@withContext TransferResult.NoPhoneConnected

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
        var channel: com.google.android.gms.wearable.ChannelClient.Channel? = null
        try {
            channel = channelClient.openChannel(
                targetNode.id,
                "$TRANSFER_PATH_PREFIX${item.stem}.wav",
            ).await()

            channelClient.getOutputStream(channel).await().use { output ->
                item.file.inputStream().use { input ->
                    input.copyTo(output, bufferSize = 32 * 1024)
                }
                output.flush()
            }

            val result = withTimeoutOrNull(ACK_TIMEOUT_MS) { ackDeferred.await() }
            when (result?.first) {
                true -> {
                    WearRecordingsStore.markSent(context, item.stem)
                    TransferResult.Sent
                }
                false -> TransferResult.Failed(result.second ?: "Phone failed to save")
                null -> TransferResult.Failed("No confirmation from phone")
            }
        } catch (t: Throwable) {
            TransferResult.Failed(t.message ?: "Transfer failed")
        } finally {
            messageClient.removeListener(listener)
            channel?.let { runCatching { channelClient.close(it) } }
        }
    }
}
