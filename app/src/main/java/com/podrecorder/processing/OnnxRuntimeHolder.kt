package com.podrecorder.processing

import ai.onnxruntime.OrtEnvironment

/** Single shared ONNX Runtime environment reused across DeepFilterNet3, Silero VAD, and Sherpa-ONNX. */
object OnnxRuntimeHolder {
    val environment: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
}
