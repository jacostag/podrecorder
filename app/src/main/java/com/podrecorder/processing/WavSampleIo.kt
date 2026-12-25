package com.podrecorder.processing

import com.podrecorder.capture.WavWriter
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Streaming 48 kHz 24-bit mono PCM WAV reader producing bounded Float32 chunks. */
class WavFloatReader(file: File) : Closeable {
    private val raf = RandomAccessFile(file, "r")
    val sampleRate: Int
    val channels: Int
    val bitsPerSample: Int
    val dataOffset: Long
    val dataSize: Long
    private var bytesRead: Long = 0L

    init {
        val header = ByteArray(WavWriter.HEADER_SIZE)
        raf.readFully(header)
        val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        require(String(header, 0, 4, Charsets.US_ASCII) == "RIFF" && String(header, 8, 4, Charsets.US_ASCII) == "WAVE") {
            "Not a valid RIFF/WAVE file: ${file.name}"
        }
        channels = bb.getShort(22).toInt()
        sampleRate = bb.getInt(24)
        bitsPerSample = bb.getShort(34).toInt()
        dataOffset = WavWriter.HEADER_SIZE.toLong()
        dataSize = (raf.length() - dataOffset).coerceAtLeast(0L)
        require(bitsPerSample == 24 || bitsPerSample == 16) { "Unsupported bit depth: $bitsPerSample" }
    }

    fun readChunk(out: FloatArray): Int {
        val bytesPerSample = bitsPerSample / 8
        val maxSamples = minOf(out.size.toLong(), (dataSize - bytesRead) / bytesPerSample).toInt()
        if (maxSamples <= 0) return 0
        val raw = ByteArray(maxSamples * bytesPerSample)
        raf.readFully(raw)
        bytesRead += raw.size

        if (bitsPerSample == 24) {
            var r = 0
            for (i in 0 until maxSamples) {
                val v = (raw[r].toInt() and 0xFF) or
                    ((raw[r + 1].toInt() and 0xFF) shl 8) or
                    (raw[r + 2].toInt() shl 16)
                out[i] = v / 8_388_608f
                r += 3
            }
        } else {
            var r = 0
            for (i in 0 until maxSamples) {
                val v = ((raw[r].toInt() and 0xFF) or (raw[r + 1].toInt() shl 8)).toShort()
                out[i] = v / 32_768f
                r += 2
            }
        }
        return maxSamples
    }

    override fun close() = raf.close()
}

/** Streaming 48 kHz 24-bit mono PCM WAV writer accepting bounded Float32 chunks. */
class WavFloatWriter(file: File, sampleRate: Int = 48_000, channels: Int = 1) : Closeable {
    private val writer = WavWriter(file, sampleRate, channels, 24)

    fun writeChunk(samples: FloatArray, count: Int = samples.size) {
        if (count <= 0) return
        val bytes = ByteArray(count * 3)
        var d = 0
        for (i in 0 until count) {
            val clamped = samples[i].coerceIn(-1f, 0.9999999f)
            val v = (clamped * 8_388_607f).toInt()
            bytes[d] = (v and 0xFF).toByte()
            bytes[d + 1] = ((v shr 8) and 0xFF).toByte()
            bytes[d + 2] = ((v shr 16) and 0xFF).toByte()
            d += 3
        }
        writer.writePcm(bytes, bytes.size)
    }

    override fun close() = writer.close()
}
