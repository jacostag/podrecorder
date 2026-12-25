package com.podrecorder.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class VuMeterMathTest {

    @Test
    fun dbfsToVuCalibratesZeroVuAtMinus14Dbfs() {
        assertEquals(0f, RecordingService.dbfsToVu(-14f), 0.001f)
        assertEquals(-6f, RecordingService.dbfsToVu(-20f), 0.001f)
        assertEquals(3f, RecordingService.dbfsToVu(-11f), 0.001f)
        assertEquals(3f, RecordingService.dbfsToVu(0f), 0.001f) // clamped at +3 VU
        assertEquals(-20f, RecordingService.dbfsToVu(-60f), 0.001f) // clamped at -20 VU
    }

    @Test
    fun computePeakAndRms24MatchesSineWaveTheory() {
        val sampleCount = 4800 // 100 ms @ 48 kHz
        val amp = 0.5
        val pcm24 = ByteArray(sampleCount * 3)
        for (i in 0 until sampleCount) {
            val v = (sin(2.0 * PI * 1000.0 * i / 48_000.0) * amp * 8_388_607.0).roundToInt()
            pcm24[i * 3] = (v and 0xFF).toByte()
            pcm24[i * 3 + 1] = ((v ushr 8) and 0xFF).toByte()
            pcm24[i * 3 + 2] = ((v ushr 16) and 0xFF).toByte()
        }
        val (peak, rms) = RecordingService.computePeakAndRms24(pcm24)
        assertEquals(0.5f, peak, 0.002f)
        assertEquals((0.5 / sqrt(2.0)).toFloat(), rms, 0.002f)
    }

    @Test
    fun integrateVuMeanSquareApproaches63PercentAt300ms() {
        var ms = 0f
        // 30 chunks of 10 ms = 300 ms = 1 time constant
        repeat(30) {
            ms = RecordingService.integrateVuMeanSquare(ms, chunkRms = 1f, dtSec = 0.01f)
        }
        assertTrue("Expected ~0.632 after 300ms, got $ms", ms in 0.61f..0.65f)
    }
}
