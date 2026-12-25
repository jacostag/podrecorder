package com.podrecorder.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavWriterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun writesValid48k24BitMonoHeader() {
        val wavFile = File(tempFolder.root, "take.wav")
        val pcm = ByteArray(3 * 480) { 0x11 } // 10 ms at 48 kHz 24-bit mono

        WavWriter(wavFile).use { writer ->
            writer.writePcm(pcm)
            assertEquals(pcm.size.toLong(), writer.totalDataBytes())
        }

        val bytes = wavFile.readBytes()
        assertEquals(WavWriter.HEADER_SIZE + pcm.size, bytes.size)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals(36 + pcm.size, bb.getInt(4))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))
        assertEquals(1.toShort(), bb.getShort(20)) // PCM
        assertEquals(1.toShort(), bb.getShort(22)) // mono
        assertEquals(48_000, bb.getInt(24))
        assertEquals(24.toShort(), bb.getShort(34))
        assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))
        assertEquals(pcm.size, bb.getInt(40))
    }

    @Test
    fun repairsTruncatedOrZeroSizeHeaderAfterCrash() {
        val wavFile = File(tempFolder.root, "crashed.wav")
        val pcm = ByteArray(900) { 0x2A }
        RandomAccessFile(wavFile, "rw").use { raf ->
            raf.write(WavWriter.buildHeader(0L, 48_000, 1, 24))
            raf.write(pcm)
        }

        assertTrue(WavWriter.repairHeader(wavFile))
        val bb = ByteBuffer.wrap(wavFile.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + pcm.size, bb.getInt(4))
        assertEquals(pcm.size, bb.getInt(40))

        // Running repair a second time is a no-op.
        assertFalse(WavWriter.repairHeader(wavFile))
    }
}
