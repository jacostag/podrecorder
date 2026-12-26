# Preserve JNI entrypoints called from libflame.so and libpodrecorder_dsp.so
-keepclassmembers class com.podrecorder.processing.FlameEncoder {
    native <methods>;
}
-keepclassmembers class com.podrecorder.processing.NativeDsp {
    native <methods>;
}

# Preserve ONNX Runtime JNI classes
-keep class ai.onnxruntime.** { *; }

# Preserve Sherpa-ONNX JNI config/result classes (C++ looks up fields like decodingMethod by name)
-keep class com.k2fsa.sherpa.onnx.** { *; }

# Preserve ML Kit GenAI / AICore classes from R8 stripping in release builds
-keep class com.google.mlkit.genai.** { *; }
-keep class com.google.mlkit.common.** { *; }
-keep class com.google.android.apps.aicore.** { *; }

# Preserve Wear OS Data Layer receiver service from R8 stripping
-keep class com.podrecorder.wear.** { *; }

# Silence optional warnings from OkHttp / Commons Compress
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.apache.commons.compress.**

# Strip verbose/debug Android log calls in release builds
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
}
