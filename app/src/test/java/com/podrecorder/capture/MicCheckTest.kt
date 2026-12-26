package com.podrecorder.capture

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MicCheckTest {

    @Test
    fun classifiesCleanNoisyAndClippingNoiseFloors() {
        val clean = MicTester.classifyNoiseFloor(rmsDbfs = -58f, peakDbfs = -35f)
        assertFalse(clean.isClipping)
        assertTrue(clean.verdict.startsWith("Good"))

        val noisy = MicTester.classifyNoiseFloor(rmsDbfs = -38f, peakDbfs = -18f)
        assertFalse(noisy.isClipping)
        assertTrue(noisy.verdict.startsWith("Noisy"))

        val clipping = MicTester.classifyNoiseFloor(rmsDbfs = -30f, peakDbfs = -0.5f)
        assertTrue(clipping.isClipping)
        assertTrue(clipping.verdict.startsWith("Too hot"))
    }
}
