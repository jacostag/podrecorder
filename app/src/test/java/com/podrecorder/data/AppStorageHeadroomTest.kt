package com.podrecorder.data

import org.junit.Assert.assertEquals
import org.junit.Test

class AppStorageHeadroomTest {
    @Test
    fun formatsHoursForNormalFreeSpace() {
        // 48 kHz * 3 bytes = 144,000 B/s => 518,400,000 B/hr
        val bytes = 518_400_000L * 14L
        assertEquals("48 kHz · 24-bit WAV · ~14h free", AppStorage.formatHeadroomLabel(bytes))
    }

    @Test
    fun formatsDecimalHoursBetweenOneAndTwoHours() {
        val bytes = (518_400_000L * 1.5).toLong()
        assertEquals("48 kHz · 24-bit WAV · ~1.5h free", AppStorage.formatHeadroomLabel(bytes))
    }

    @Test
    fun formatsMinutesWhenUnderOneHour() {
        val bytes = 144_000L * 60L * 25L
        assertEquals("48 kHz · 24-bit WAV · ~25m free", AppStorage.formatHeadroomLabel(bytes))
    }

    @Test
    fun omitsTimeWhenFreeBytesUnavailable() {
        assertEquals("48 kHz · 24-bit WAV", AppStorage.formatHeadroomLabel(0L))
    }

    @Test
    fun formatsLowResBluetoothLabel() {
        val bytes = 32_000L * 3600L * 10L
        assertEquals("8–16 kHz · BT Mono · ~10h free", AppStorage.formatHeadroomLabel(bytes, isLowResBt = true))
    }
}
