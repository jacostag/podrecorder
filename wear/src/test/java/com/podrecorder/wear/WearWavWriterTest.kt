package com.podrecorder.wear

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WearWavWriterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun writesValidHeaderAndComputesDurationMeta() {
        val file = File(tempFolder.root, "wear_test.wav")
        // 1 second of 48 kHz mono 24-bit PCM = 144,000 bytes
        WearWavWriter(file, sampleRate = 48_000, channels = 1, bitsPerSample = 24).use { writer ->
            writer.writePcm(ByteArray(48_000 * 3))
        }
        assertEquals(44L + 144_000L, file.length())
        val meta = WearRecordingsStore.readWavMeta(file)
        assertEquals(1_000L, meta.durationMs)
        assertEquals("48kHz/24b", meta.formatLabel)
    }

    @Test
    fun handles16Bit44_1kHzFormat() {
        val file = File(tempFolder.root, "wear_44k.wav")
        // 2 seconds of 44.1 kHz mono 16-bit PCM = 176,400 bytes
        WearWavWriter(file, sampleRate = 44_100, channels = 1, bitsPerSample = 16).use { writer ->
            writer.writePcm(ByteArray(44_100 * 2 * 2))
        }
        val meta = WearRecordingsStore.readWavMeta(file)
        assertEquals(2_000L, meta.durationMs)
        assertEquals("44.1kHz/16b", meta.formatLabel)
    }

    @Test
    fun encodesFlacSmallerThanWavFor24BitAnd16Bit() {
        val wav24 = File(tempFolder.root, "tone24.wav")
        val flac24 = File(tempFolder.root, "tone24.flac")
        // 1 second of 48 kHz 24-bit mono sine wave
        val n = 48_000
        val pcm24 = ByteArray(n * 3)
        for (i in 0 until n) {
            val v = (kotlin.math.sin(2.0 * Math.PI * 440.0 * i / 48_000.0) * 1_500_000.0).toInt()
            pcm24[i * 3] = (v and 0xFF).toByte()
            pcm24[i * 3 + 1] = ((v shr 8) and 0xFF).toByte()
            pcm24[i * 3 + 2] = ((v shr 16) and 0xFF).toByte()
        }
        WearWavWriter(wav24, sampleRate = 48_000, channels = 1, bitsPerSample = 24).use { it.writePcm(pcm24) }
        val ok24 = WearFlacEncoder.encodeWavToFlac(wav24, flac24)
        org.junit.Assert.assertTrue("24-bit FLAC encode failed", ok24)
        org.junit.Assert.assertTrue("24-bit FLAC should start with fLaC", flac24.readBytes().copyOfRange(0, 4).contentEquals("fLaC".toByteArray()))
        org.junit.Assert.assertTrue("24-bit FLAC (${flac24.length()}) should be smaller than WAV (${wav24.length()})", flac24.length() < wav24.length())

        // Also write a copy for optional ffmpeg bit-exact check if needed
        val wav16 = File(tempFolder.root, "tone16.wav")
        val flac16 = File(tempFolder.root, "tone16.flac")
        val pcm16 = ByteArray(n * 2)
        for (i in 0 until n) {
            val v = (kotlin.math.sin(2.0 * Math.PI * 440.0 * i / 48_000.0) * 12_000.0).toInt()
            pcm16[i * 2] = (v and 0xFF).toByte()
            pcm16[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        WearWavWriter(wav16, sampleRate = 48_000, channels = 1, bitsPerSample = 16).use { it.writePcm(pcm16) }
        val ok16 = WearFlacEncoder.encodeWavToFlac(wav16, flac16)
        org.junit.Assert.assertTrue("16-bit FLAC encode failed", ok16)
        org.junit.Assert.assertTrue("16-bit FLAC (${flac16.length()}) should be smaller than WAV (${wav16.length()})", flac16.length() < wav16.length())
    }
}
