# Preserve JNI entrypoints called from libflame.so and libpodrecorder_dsp.so
-keepclassmembers class com.podrecorder.processing.FlameEncoder {
    native <methods>;
}
-keepclassmembers class com.podrecorder.processing.NativeDsp {
    native <methods>;
}

# Preserve ONNX Runtime JNI classes
-keep class ai.onnxruntime.** { *; }

# Silence optional warnings from OkHttp / Commons Compress
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.apache.commons.compress.**
