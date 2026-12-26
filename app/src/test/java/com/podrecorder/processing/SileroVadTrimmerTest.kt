package com.podrecorder.processing

import org.junit.Assert.assertEquals
import org.junit.Test

class SileroVadTrimmerTest {

    @Test
    fun downsamples48kTo16kThreeToOne() {
        val src = FloatArray(12) { idx -> idx.toFloat() }
        val dst = SileroVadTrimmer.downsample48kTo16k(src)
        assertEquals(4, dst.size)
        assertEquals(1f, dst[0], 1e-5f) // avg(0,1,2)
        assertEquals(4f, dst[1], 1e-5f) // avg(3,4,5)
    }

    @Test
    fun padsClampsAndMergesSpeechIntervals() {
        val total = 48_000L * 10 // 10 seconds
        val intervals = listOf(
            SampleInterval(48_000L, 96_000L),      // 1s..2s
            SampleInterval(105_600L, 144_000L),    // 2.2s..3s (overlaps after 200 ms pad)
            SampleInterval(384_000L, 479_000L),    // 8s..9.979s (clamps at 10s)
        )
        val merged = SileroVadTrimmer.padAndMergeIntervals(intervals, total, paddingMs = 200, sampleRate = 48_000)
        assertEquals(2, merged.size)
        assertEquals(SampleInterval(38_400L, 153_600L), merged[0]) // 0.8s..3.2s
        assertEquals(SampleInterval(374_400L, 480_000L), merged[1]) // 7.8s..10.0s
    }

    @Test
    fun bridgesNaturalPausesShorterThanMinSilenceAcrossChunkBoundaries() {
        val total = 48_000L * 4
        // 300 ms pause straddling the 1.000s mark (0.85s..1.15s) must stay intact when minSilenceMs = 750.
        val intervals = listOf(
            SampleInterval(0L, 40_800L),          // 0.00s..0.85s
            SampleInterval(55_200L, 96_000L),     // 1.15s..2.00s
            SampleInterval(168_000L, 192_000L),   // 3.50s..4.00s (1.5s gap -> trimmed)
        )
        val merged = SileroVadTrimmer.padAndMergeIntervals(
            intervals = intervals,
            totalSamples = total,
            paddingMs = 250,
            sampleRate = 48_000,
            minSilenceMs = 750,
        )
        assertEquals(2, merged.size)
        assertEquals(0L, merged[0].startSample)
        assertEquals(108_000L, merged[0].endSample) // 2.25s (bridged across 1.0s mark!)
        assertEquals(156_000L, merged[1].startSample) // 3.25s
    }

    @Test
    fun doesNotStackPaddingOntoMinSilenceThreshold() {
        val total = 48_000L * 5
        // Raw gap is 1.0s (1.0s..2.0s), which is > 750 ms minSilenceMs -> MUST be cut even with 250 ms padding.
        val intervals = listOf(
            SampleInterval(0L, 48_000L),          // 0.00s..1.00s
            SampleInterval(96_000L, 144_000L),    // 2.00s..3.00s
        )
        val merged = SileroVadTrimmer.padAndMergeIntervals(
            intervals = intervals,
            totalSamples = total,
            paddingMs = 250,
            sampleRate = 48_000,
            minSilenceMs = 750,
        )
        assertEquals(2, merged.size)
        assertEquals(SampleInterval(0L, 60_000L), merged[0])      // 0.00s..1.25s
        assertEquals(SampleInterval(84_000L, 156_000L), merged[1]) // 1.75s..3.25s
    }
}
