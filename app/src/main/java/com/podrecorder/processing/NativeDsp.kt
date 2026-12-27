package com.podrecorder.processing

/** JNI bridge to libpodrecorder_dsp.so (80 Hz Butterworth HPF, soft-knee RMS compressor, lookahead limiter, libebur128). */
object NativeDsp {
    init {
        System.loadLibrary("podrecorder_dsp")
    }

    external fun nativeCreateHpf(sampleRate: Double, cutoffHz: Double): Long
    external fun nativeProcessHpf(handle: Long, samples: FloatArray, count: Int)
    external fun nativeDestroyHpf(handle: Long)

    external fun nativeCreateVoiceEq(sampleRate: Double): Long
    external fun nativeProcessVoiceEq(handle: Long, samples: FloatArray, count: Int)
    external fun nativeDestroyVoiceEq(handle: Long)

    external fun nativeCreateDeEsser(sampleRate: Double): Long
    external fun nativeProcessDeEsser(handle: Long, samples: FloatArray, count: Int)
    external fun nativeDestroyDeEsser(handle: Long)

    external fun nativeCreateSpeechLeveler(sampleRate: Double): Long
    external fun nativeProcessSpeechLeveler(handle: Long, samples: FloatArray, count: Int)
    external fun nativeDestroySpeechLeveler(handle: Long)

    external fun nativeCreateCompressor(sampleRate: Double): Long
    external fun nativeProcessCompressor(handle: Long, samples: FloatArray, count: Int)
    external fun nativeDestroyCompressor(handle: Long)

    external fun nativeApplyGain(samples: FloatArray, count: Int, gainDb: Double)

    external fun nativeCreateLimiter(sampleRate: Double, ceilingDbtp: Double): Long
    external fun nativeProcessLimiter(handle: Long, samples: FloatArray, count: Int)
    external fun nativeDestroyLimiter(handle: Long)

    external fun nativeCreateEbur128(channels: Int, sampleRate: Int): Long
    external fun nativeAddFramesEbur128(handle: Long, samples: FloatArray, frames: Int)
    external fun nativeGetLoudnessEbur128(handle: Long): Double
    external fun nativeDestroyEbur128(handle: Long)
}
