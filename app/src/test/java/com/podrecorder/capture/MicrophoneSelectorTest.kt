package com.podrecorder.capture

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MicrophoneSelectorTest {

    @Test
    fun classifiesInputDevicesFiltersVirtualAndFlagsBluetoothLowRes() {
        assertEquals(MicCategory.INTERNAL, MicrophoneSelector.classifyDeviceType(AudioDeviceInfo.TYPE_BUILTIN_MIC))
        assertEquals(MicCategory.USB_OR_WIRED, MicrophoneSelector.classifyDeviceType(AudioDeviceInfo.TYPE_USB_DEVICE))
        assertEquals(MicCategory.USB_OR_WIRED, MicrophoneSelector.classifyDeviceType(AudioDeviceInfo.TYPE_USB_HEADSET))
        assertEquals(MicCategory.USB_OR_WIRED, MicrophoneSelector.classifyDeviceType(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertEquals(MicCategory.BLUETOOTH, MicrophoneSelector.classifyDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertEquals(MicCategory.BLUETOOTH, MicrophoneSelector.classifyDeviceType(26)) // TYPE_BLE_HEADSET
        assertEquals(MicCategory.OTHER, MicrophoneSelector.classifyDeviceType(AudioDeviceInfo.TYPE_TELEPHONY))

        assertTrue(MicrophoneSelector.isSupportedMicCategory(MicCategory.INTERNAL))
        assertTrue(MicrophoneSelector.isSupportedMicCategory(MicCategory.USB_OR_WIRED))
        assertTrue(MicrophoneSelector.isSupportedMicCategory(MicCategory.BLUETOOTH))
        assertFalse(MicrophoneSelector.isSupportedMicCategory(MicCategory.OTHER))

        assertTrue(MicrophoneSelector.isLowResCategory(MicCategory.BLUETOOTH))
        assertFalse(MicrophoneSelector.isLowResCategory(MicCategory.INTERNAL))
        assertFalse(MicrophoneSelector.isLowResCategory(MicCategory.USB_OR_WIRED))
    }

    @Test
    fun producesUniqueReadableLabelsInsteadOfRepeatedPhoneModel() {
        val raw = listOf(
            MicrophoneSelector.buildBaseLabel(MicCategory.INTERNAL, "Pixel 11 Pro", "bottom", "Body", "Omni"),
            MicrophoneSelector.buildBaseLabel(MicCategory.INTERNAL, "Pixel 11 Pro", "back", "Body", "Cardioid"),
            MicrophoneSelector.buildBaseLabel(MicCategory.INTERNAL, "Pixel 11 Pro", "", null, null),
            MicrophoneSelector.buildBaseLabel(MicCategory.INTERNAL, "Pixel 11 Pro", "", null, null),
        )
        val unique = MicrophoneSelector.deduplicateLabels(raw)
        assertEquals(unique.size, unique.toSet().size)
        assertEquals("Internal Mic (Bottom • Omni)", unique[0])
        assertEquals("Internal Mic (Back • Cardioid)", unique[1])
        assertEquals("Internal Mic #1", unique[2])
        assertEquals("Internal Mic #2", unique[3])
    }
}
