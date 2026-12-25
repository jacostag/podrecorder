package com.podrecorder.processing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.abs

class WavSampleIoTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun streamsFloat32RoundTripTo24BitWav() {
        val wav = File(tempFolder.root, "2026-12-24_140000_ep1.wav")
        val input = FloatArray(1000) { i -> ((i % 200) - 100) / 100f * 0.5f }

        WavFloatWriter(wav).use { it.writeChunk(input) }

        val output = FloatArray(1000)
        var total = 0
        val chunk = FloatArray(256)
        WavFloatReader(wav).use { reader ->
            assertEquals(48_000, reader.sampleRate)
            assertEquals(24, reader.bitsPerSample)
            while (true) {
                val n = reader.readChunk(chunk)
                if (n <= 0) break
                System.arraycopy(chunk, 0, output, total, n)
                total += n
            }
        }
        assertEquals(input.size, total)
        for (i in input.indices) {
            assertTrue("Sample mismatch at $i: ${input[i]} vs ${output[i]}", abs(input[i] - output[i]) < 1e-4f)
        }
    }

    @Test
    fun computesDeterministicEnhancedOutputPaths() {
        val raw = File(tempFolder.root, "2026-12-24_140000_ep1.wav")
        assertEquals(
            File(tempFolder.root, "2026-12-24_140000_ep1_enhanced.mp3"),
            AudioProcessingPipeline.enhancedOutputFile(raw, "FLAME_MP3"),
        )
        assertEquals(
            File(tempFolder.root, "2026-12-24_140000_ep1_enhanced.wav"),
            AudioProcessingPipeline.enhancedOutputFile(raw, "WAV"),
        )
    }
}
