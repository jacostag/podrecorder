package com.podrecorder.capture

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Streams PCM samples into a RIFF/WAVE file with periodic header updates
 * so unexpected termination leaves data recoverable via [repairHeader].
 */
class WavWriter(
    val file: File,
    private val sampleRate: Int = 48_000,
    private val channels: Int = 1,
    private val bitsPerSample: Int = 24,
    private val syncEveryBytes: Long = 288_000L, // ~2s at 48 kHz 24-bit mono
) : Closeable {

    private val raf: RandomAccessFile
    private var dataBytes: Long = 0L
    private var bytesSinceSync: Long = 0L
    private var closed: Boolean = false

    init {
        file.parentFile?.mkdirs()
        raf = RandomAccessFile(file, "rw")
        raf.setLength(0L)
        raf.write(buildHeader(0L, sampleRate, channels, bitsPerSample))
        raf.fd.sync()
    }

    fun writePcm(buffer: ByteArray, length: Int = buffer.size) {
        check(!closed) { "WavWriter is closed" }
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

    fun flushHeader() {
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
                putInt(16) // PCM fmt chunk size
                putShort(1) // AudioFormat = PCM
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
            val riffSize = (36L + dataBytes).coerceAtMost(UInt.MAX_VALUE.toLong()).toInt()
            val dataSize = dataBytes.coerceAtMost(UInt.MAX_VALUE.toLong()).toInt()
            val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)

            raf.seek(4L)
            buf.clear()
            buf.putInt(riffSize)
            raf.write(buf.array())

            raf.seek(40L)
            buf.clear()
            buf.putInt(dataSize)
            raf.write(buf.array())
        }

        /**
         * Repairs RIFF and data chunk sizes to match [file] length on disk.
         * Returns true if the header was updated, false if already consistent or not a WAV file.
         */
        fun repairHeader(file: File): Boolean {
            if (!file.exists() || file.length() < HEADER_SIZE) return false
            RandomAccessFile(file, "rw").use { raf ->
                val header = ByteArray(HEADER_SIZE)
                raf.readFully(header)
                val riff = String(header, 0, 4, Charsets.US_ASCII)
                val wave = String(header, 8, 4, Charsets.US_ASCII)
                val dataTag = String(header, 36, 4, Charsets.US_ASCII)
                if (riff != "RIFF" || wave != "WAVE" || dataTag != "data") return false

                val expectedData = (raf.length() - HEADER_SIZE).coerceAtLeast(0L)
                val expectedRiff = 36L + expectedData
                val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
                val currentRiff = bb.getInt(4).toLong() and 0xFFFF_FFFFL
                val currentData = bb.getInt(40).toLong() and 0xFFFF_FFFFL
                if (currentRiff == expectedRiff && currentData == expectedData) return false

                writeChunkSizes(raf, expectedData)
                raf.fd.sync()
                return true
            }
        }
    }
}
