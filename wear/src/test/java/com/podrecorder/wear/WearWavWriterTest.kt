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
}
