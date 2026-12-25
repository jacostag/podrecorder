package com.podrecorder.processing

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class DeepFilterNet3Test {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun extractsOfficialTarGzLayoutAndDeletesArchive() {
        val manager = DeepFilterNet3ModelManager(tempFolder.root)
        assertFalse(manager.isInstalled())

        val archive = File(tempFolder.root, "DeepFilterNet3_onnx.tar.gz")
        val entries = listOf(
            "tmp/export/enc.onnx" to ByteArray(16) { 1 },
            "tmp/export/erb_dec.onnx" to ByteArray(24) { 2 },
            "tmp/export/df_dec.onnx" to ByteArray(32) { 3 },
            "tmp/export/config.ini" to "[df]\nsr = 48000\n".toByteArray(),
            "tmp/export/ignored.txt" to "ignore".toByteArray(),
        )
        TarArchiveOutputStream(GzipCompressorOutputStream(archive.outputStream())).use { tos ->
            for ((name, bytes) in entries) {
                val entry = TarArchiveEntry(name).apply { size = bytes.size.toLong() }
                tos.putArchiveEntry(entry)
                tos.write(bytes)
                tos.closeArchiveEntry()
            }
        }

        val res = manager.extractModelArchive(archive)
        assertTrue("Extraction failed: ${res.exceptionOrNull()}", res.isSuccess)
        assertTrue(manager.isInstalled())
        assertEquals(16L, manager.encFile().length())
        assertEquals(24L, manager.erbDecFile().length())
        assertEquals(32L, manager.dfDecFile().length())
        assertTrue(manager.configFile().exists())
        assertFalse("Archive should be deleted after extraction", archive.exists())
        assertTrue(manager.deleteModel())
        assertFalse(manager.isInstalled())
    }

    @Test
    fun erbWidthsSumTo481Bins() {
        val widths = DeepFilterNet3Denoiser.computeErbWidths(48_000, 960, 32, 2)
        assertEquals(32, widths.size)
        assertEquals(481, widths.sum())
        assertTrue(widths.all { it >= 2 })
    }

    @Test
    fun stft960ReconstructsSineWaveWithHighFidelityIncludingEdges() {
        val n = 4800 // 100 ms at 48 kHz
        val input = FloatArray(n) { i -> (0.5 * sin(2.0 * PI * 1000.0 * i / 48_000.0)).toFloat() }
        val (re, im) = Stft960.analyze(input)
        val output = Stft960.synthesize(re, im, n)

        var maxErr = 0f
        for (i in 0 until n) {
            val err = kotlin.math.abs(input[i] - output[i])
            if (err > maxErr) maxErr = err
        }
        assertTrue("STFT edge/interior spike detected: maxErr=$maxErr", maxErr < 1e-3f)
    }
}
