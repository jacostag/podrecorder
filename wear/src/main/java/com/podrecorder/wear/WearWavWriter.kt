package com.podrecorder.wear

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal RIFF/WAVE PCM writer for Wear OS supporting 16-bit and 24-bit mono streams.
 * Periodically updates chunk sizes so an unexpected shutdown leaves a valid WAV file.
 */
class WearWavWriter(
    val file: File,
    val sampleRate: Int,
    val channels: Int = 1,
    val bitsPerSample: Int,
    private val syncEveryBytes: Long = 192_000L,
) : Closeable {

    private val raf: RandomAccessFile
    private var dataBytes = 0L
    private var bytesSinceSync = 0L
    private var closed = false

    init {
        file.parentFile?.mkdirs()
        raf = RandomAccessFile(file, "rw")
        raf.setLength(0L)
        raf.write(buildHeader(0L, sampleRate, channels, bitsPerSample))
        raf.fd.sync()
    }

    fun writePcm(buffer: ByteArray, length: Int = buffer.size) {
        check(!closed) { "WearWavWriter is closed" }
        if (length <= 0) return
        raf.write(buffer, 0, length)
        dataBytes += length
        bytesSinceSync += length
        if (bytesSinceSync >= syncEveryBytes) {
            flushHeader()
            bytesSinceSync = 0L
        }
    }

    fun totalDataBytes(): Long = dataBytes

    private fun flushHeader() {
        val pos = raf.filePointer
        writeChunkSizes(raf, dataBytes)
        raf.seek(pos)
        raf.fd.sync()
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            writeChunkSizes(raf, dataBytes)
            raf.fd.sync()
        } finally {
            raf.close()
        }
    }

    companion object {
        const val HEADER_SIZE = 44

        fun buildHeader(dataBytes: Long, sampleRate: Int, channels: Int, bitsPerSample: Int): ByteArray {
            val byteRate = sampleRate * channels * (bitsPerSample / 8)
            val blockAlign = channels * (bitsPerSample / 8)
            return ByteBuffer.allocate(HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt((36L + dataBytes).coerceAtMost(UInt.MAX_VALUE.toLong()).toInt())
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16)
                putShort(1) // WAVE_FORMAT_PCM
                putShort(channels.toShort())
                putInt(sampleRate)
                putInt(byteRate)
                putShort(blockAlign.toShort())
                putShort(bitsPerSample.toShort())
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(dataBytes.coerceAtMost(UInt.MAX_VALUE.toLong()).toInt())
            }.array()
        }

        private fun writeChunkSizes(raf: RandomAccessFile, dataBytes: Long) {
            val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            raf.seek(4L)
            buf.putInt((36L + dataBytes).coerceAtMost(UInt.MAX_VALUE.toLong()).toInt())
            raf.write(buf.array())

            raf.seek(40L)
            buf.clear()
            buf.putInt(dataBytes.coerceAtMost(UInt.MAX_VALUE.toLong()).toInt())
            raf.write(buf.array())
        }
    }
}
