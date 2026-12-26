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
    private const val ACK_TIMEOUT_MS = 60_000L

    suspend fun sendToPhone(context: Context, item: WatchRecording): TransferResult = withContext(Dispatchers.IO) {
        val nodes = runCatching {
            Wearable.getNodeClient(context).connectedNodes.await()
        }.getOrElse {
            return@withContext TransferResult.Failed(it.message ?: "Bluetooth error")
        }

        val targetNode = nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull()
            ?: return@withContext TransferResult.NoPhoneConnected

        val ackDeferred = CompletableDeferred<Boolean>()
        val messageClient = Wearable.getMessageClient(context)
        val listener = MessageClient.OnMessageReceivedListener { event ->
            val payload = event.data.toString(Charsets.UTF_8)
            if (payload == item.stem) {
                when (event.path) {
                    ACK_PATH -> ackDeferred.complete(true)
                    NACK_PATH -> ackDeferred.complete(false)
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

            val acked = withTimeoutOrNull(ACK_TIMEOUT_MS) { ackDeferred.await() }
            when (acked) {
                true -> {
                    WearRecordingsStore.markSent(context, item.stem)
                    TransferResult.Sent
                }
                false -> TransferResult.Failed("Phone failed to save")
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
