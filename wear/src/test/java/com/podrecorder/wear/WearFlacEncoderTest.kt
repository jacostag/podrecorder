package com.podrecorder.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin

class WearFlacEncoderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun cancellationReturnsFalseAndDeletesPartialOutput() {
        val wav = writeToneWav("cancel.wav", sampleRate = 48_000, bitsPerSample = 16, sampleCount = 48_000)
        val flac = File(tempFolder.root, "cancel.flac")
        var checks = 0
        val ok = WearFlacEncoder.encodeWavToFlac(
            wavFile = wav,
            outFlac = flac,
            isCancelled = { ++checks >= 2 },
        )
        assertFalse(ok)
        assertFalse("Partial FLAC file should be deleted on cancel", flac.exists())
    }

    @Test
    fun progressIsMonotonicAndEndsAtOneAndWritesValidStreamInfo() {
        val totalSamples = 48_000
        val wav = writeToneWav("meta.wav", sampleRate = 48_000, bitsPerSample = 24, sampleCount = totalSamples)
        val flac = File(tempFolder.root, "meta.flac")
        val progress = mutableListOf<Float>()

        val ok = WearFlacEncoder.encodeWavToFlac(
            wavFile = wav,
            outFlac = flac,
            onProgress = { progress += it },
        )
        assertTrue(ok)
        assertTrue(progress.isNotEmpty())
        for (i in 1 until progress.size) {
            assertTrue("Progress regressed at $i", progress[i] >= progress[i - 1])
        }
        assertEquals(1.0f, progress.last(), 1e-5f)

        val bytes = flac.readBytes()
        assertEquals("fLaC", String(bytes, 0, 4))
        // STREAMINFO packed 64-bit field at bytes 18..25 (8-byte header + 10-byte offset)
        val packed = ByteBuffer.wrap(bytes, 18, 8).order(ByteOrder.BIG_ENDIAN).long
        val sampleRate = ((packed ushr 44) and 0xFFFFFL).toInt()
        val channels = (((packed ushr 41) and 0x7L).toInt()) + 1
        val bitsPerSample = (((packed ushr 36) and 0x1FL).toInt()) + 1
        val samples = packed and 0xFFFFFFFFFL
        assertEquals(48_000, sampleRate)
        assertEquals(1, channels)
        assertEquals(24, bitsPerSample)
        assertEquals(totalSamples.toLong(), samples)
    }

    @Test
    fun encodesPureSilenceCleanly() {
        val wav = File(tempFolder.root, "silence.wav")
        val flac = File(tempFolder.root, "silence.flac")
        WearWavWriter(wav, sampleRate = 48_000, channels = 1, bitsPerSample = 16).use {
            it.writePcm(ByteArray(48_000 * 2))
        }
        assertTrue(WearFlacEncoder.encodeWavToFlac(wav, flac))
        assertTrue(flac.length() < wav.length() / 10)
    }

    @Test
    fun rejectsInvalidStereoTruncatedAndUnsupportedBitDepthWavs() {
        val headerOnly = File(tempFolder.root, "empty.wav")
        WearWavWriter(headerOnly, sampleRate = 48_000, channels = 1, bitsPerSample = 16).use {}
        assertFalse(WearFlacEncoder.encodeWavToFlac(headerOnly, File(tempFolder.root, "empty.flac")))

        val stereo = File(tempFolder.root, "stereo.wav")
        WearWavWriter(stereo, sampleRate = 48_000, channels = 2, bitsPerSample = 16).use {
            it.writePcm(ByteArray(4096))
        }
        assertFalse(WearFlacEncoder.encodeWavToFlac(stereo, File(tempFolder.root, "stereo.flac")))

        val bit8 = File(tempFolder.root, "8bit.wav")
        WearWavWriter(bit8, sampleRate = 48_000, channels = 1, bitsPerSample = 8).use {
            it.writePcm(ByteArray(4096))
        }
        assertFalse(WearFlacEncoder.encodeWavToFlac(bit8, File(tempFolder.root, "8bit.flac")))
    }

    @Test
    fun recordingsStoreHandlesMissingFilesAndFormatsStem() {
        val missing = File(tempFolder.root, "does_not_exist.wav")
        val meta = WearRecordingsStore.readWavMeta(missing)
        assertEquals(0L, meta.durationMs)
        assertEquals("WAV", meta.formatLabel)

        val stem = WearRecordingsStore.newStem(nowMs = 1_700_000_000_000L)
        assertTrue(stem.startsWith("wear_"))
        assertEquals(20, stem.length)
    }

    private fun writeToneWav(name: String, sampleRate: Int, bitsPerSample: Int, sampleCount: Int): File {
        val file = File(tempFolder.root, name)
        val bytesPerSample = bitsPerSample / 8
        val pcm = ByteArray(sampleCount * bytesPerSample)
        for (i in 0 until sampleCount) {
            val s = sin(2.0 * Math.PI * 440.0 * i / sampleRate)
            if (bitsPerSample == 16) {
                val v = (s * 12_000.0).toInt()
                pcm[i * 2] = (v and 0xFF).toByte()
                pcm[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
            } else {
                val v = (s * 1_500_000.0).toInt()
                pcm[i * 3] = (v and 0xFF).toByte()
                pcm[i * 3 + 1] = ((v shr 8) and 0xFF).toByte()
                pcm[i * 3 + 2] = ((v shr 16) and 0xFF).toByte()
            }
        }
        WearWavWriter(file, sampleRate = sampleRate, channels = 1, bitsPerSample = bitsPerSample).use {
            it.writePcm(pcm)
        }
        return file
    }
}
