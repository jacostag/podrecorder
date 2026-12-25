package com.podrecorder.processing

import java.io.File

/**
 * JNI wrapper over shared libflame.so (marcoarment/flame speech-optimized LAME fork).
 * Produces standard CBR MP3 files at 64, 80, 96, or 128 kbps.
 */
object FlameEncoder {
    val SUPPORTED_BITRATES_KBPS: Set<Int> = setOf(64, 80, 96, 128)

    private val loaded: Boolean by lazy {
        runCatching {
            System.loadLibrary("flame")
            true
        }.getOrDefault(false)
    }

    fun isAvailable(): Boolean = loaded

    fun encodeWavToMp3(
        inputWav: File,
        outputMp3: File,
        bitrateKbps: Int = 96,
        targetSampleRate: Int = 48_000,
    ): Boolean {
        require(bitrateKbps in SUPPORTED_BITRATES_KBPS) {
            "Unsupported FLAME bitrate: $bitrateKbps (allowed: $SUPPORTED_BITRATES_KBPS)"
        }
        if (!loaded || !inputWav.exists()) return false
        outputMp3.parentFile?.mkdirs()
        return nativeEncodeWavToMp3(inputWav.absolutePath, outputMp3.absolutePath, bitrateKbps, targetSampleRate)
    }

    private external fun nativeEncodeWavToMp3(
        inputPath: String,
        outputPath: String,
        bitrateKbps: Int,
        targetSampleRate: Int,
    ): Boolean
}
