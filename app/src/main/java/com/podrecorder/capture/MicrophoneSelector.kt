package com.podrecorder.capture

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MicrophoneInfo
import android.os.Build

enum class MicCategory {
    INTERNAL,
    USB_OR_WIRED,
    BLUETOOTH,
    OTHER,
}

data class MicOption(
    val id: Int,
    val label: String,
    val category: MicCategory,
    val isLowResWarning: Boolean,
)

class MicrophoneSelector(private val audioManager: AudioManager) {

    fun listInputDevices(): List<MicOption> {
        val micInfos = readMicrophoneInfos()
        val raw = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .filter { it.isSource }
            .mapNotNull { device ->
                val category = classifyDeviceType(device.type)
                if (!isSupportedMicCategory(category)) return@mapNotNull null

                val address = device.address.orEmpty()
                val info = micInfos.firstOrNull { it.id == device.id }
                    ?: micInfos.firstOrNull { address.isNotBlank() && it.address == address }
                val baseLabel = buildBaseLabel(
                    category = category,
                    productName = device.productName?.toString().orEmpty(),
                    address = address,
                    locationLabel = info?.let { formatLocation(it.location) },
                    directionLabel = info?.let { formatDirection(it.directionality) },
                )
                Triple(device.id, baseLabel, category)
            }

        val uniqueLabels = deduplicateLabels(raw.map { it.second })
        return raw.mapIndexed { idx, (id, _, category) ->
            MicOption(
                id = id,
                label = uniqueLabels[idx],
                category = category,
                isLowResWarning = isLowResCategory(category),
            )
        }
    }

    fun findDeviceById(id: Int): AudioDeviceInfo? =
        audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.id == id }

    private fun readMicrophoneInfos(): List<MicrophoneInfo> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return emptyList()
        return runCatching { audioManager.microphones }.getOrDefault(emptyList())
    }

    companion object {
        // Constant value for AudioDeviceInfo.TYPE_BLE_HEADSET (API 31) so JVM unit tests run cleanly.
        private const val TYPE_BLE_HEADSET_COMPAT = 26

        fun classifyDeviceType(type: Int): MicCategory = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> MicCategory.INTERNAL
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_AUX_LINE,
            -> MicCategory.USB_OR_WIRED
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            TYPE_BLE_HEADSET_COMPAT,
            -> MicCategory.BLUETOOTH
            else -> MicCategory.OTHER
        }

        /** Hide phantom/virtual Android sources (telephony, remote submix, FM tuner, etc.). */
        fun isSupportedMicCategory(category: MicCategory): Boolean = category != MicCategory.OTHER

        fun isLowResCategory(category: MicCategory): Boolean = category == MicCategory.BLUETOOTH

        fun buildBaseLabel(
            category: MicCategory,
            productName: String,
            address: String,
            locationLabel: String? = null,
            directionLabel: String? = null,
        ): String = when (category) {
            MicCategory.INTERNAL -> {
                val cleanAddr = address.trim().takeIf { it.isNotBlank() && it != "0" }
                    ?.replace('_', ' ')
                    ?.replaceFirstChar { it.uppercase() }
                val parts = listOfNotNull(
                    cleanAddr ?: locationLabel,
                    directionLabel,
                ).distinct()
                if (parts.isNotEmpty()) {
                    "Internal Mic (${parts.joinToString(" • ")})"
                } else {
                    "Internal Mic"
                }
            }
            MicCategory.USB_OR_WIRED -> productName.trim().ifBlank { "External Mic (USB/Wired)" }
            MicCategory.BLUETOOTH -> productName.trim().ifBlank { "Bluetooth Mic" }
            MicCategory.OTHER -> "Audio Input"
        }

        /** Ensures every label in the list is distinct by appending ` #1`, ` #2`, ... to collisions. */
        fun deduplicateLabels(labels: List<String>): List<String> {
            val totals = labels.groupingBy { it }.eachCount()
            val seen = mutableMapOf<String, Int>()
            return labels.map { label ->
                if ((totals[label] ?: 0) <= 1) {
                    label
                } else {
                    val idx = (seen[label] ?: 0) + 1
                    seen[label] = idx
                    "$label #$idx"
                }
            }
        }

        private fun formatLocation(location: Int): String? = when (location) {
            MicrophoneInfo.LOCATION_MAINBODY -> "Body"
            MicrophoneInfo.LOCATION_MAINBODY_MOVABLE -> "Movable"
            MicrophoneInfo.LOCATION_PERIPHERAL -> "Peripheral"
            else -> null
        }

        private fun formatDirection(directionality: Int): String? = when (directionality) {
            MicrophoneInfo.DIRECTIONALITY_OMNI -> "Omni"
            MicrophoneInfo.DIRECTIONALITY_BI_DIRECTIONAL -> "Bi-dir"
            MicrophoneInfo.DIRECTIONALITY_CARDIOID -> "Cardioid"
            MicrophoneInfo.DIRECTIONALITY_HYPER_CARDIOID -> "Hyper"
            MicrophoneInfo.DIRECTIONALITY_SUPER_CARDIOID -> "Super"
            else -> null
        }
    }
}
