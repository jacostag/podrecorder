#include <jni.h>
#include <vector>
#include "dsp_core.h"
#include "ebur128.h"

extern "C" JNIEXPORT jlong JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeCreateHpf(JNIEnv*, jobject, jdouble sampleRate, jdouble cutoffHz) {
    return reinterpret_cast<jlong>(new podrecorder::dsp::HighPassFilter(sampleRate, cutoffHz));
}

extern "C" JNIEXPORT void JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeProcessHpf(JNIEnv* env, jobject, jlong handle, jfloatArray samplesJ, jint count) {
    if (!handle || count <= 0) return;
    auto* hpf = reinterpret_cast<podrecorder::dsp::HighPassFilter*>(handle);
    jfloat* data = env->GetFloatArrayElements(samplesJ, nullptr);
    hpf->process(data, static_cast<size_t>(count));
    env->ReleaseFloatArrayElements(samplesJ, data, 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeDestroyHpf(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<podrecorder::dsp::HighPassFilter*>(handle);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeCreateVoiceEq(JNIEnv*, jobject, jdouble sampleRate) {
    return reinterpret_cast<jlong>(new podrecorder::dsp::VoiceEq(sampleRate));
}

extern "C" JNIEXPORT void JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeProcessVoiceEq(JNIEnv* env, jobject, jlong handle, jfloatArray samplesJ, jint count) {
    if (!handle || count <= 0) return;
    auto* eq = reinterpret_cast<podrecorder::dsp::VoiceEq*>(handle);
    jfloat* data = env->GetFloatArrayElements(samplesJ, nullptr);
    eq->process(data, static_cast<size_t>(count));
    env->ReleaseFloatArrayElements(samplesJ, data, 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeDestroyVoiceEq(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<podrecorder::dsp::VoiceEq*>(handle);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeCreateDeEsser(JNIEnv*, jobject, jdouble sampleRate) {
    return reinterpret_cast<jlong>(new podrecorder::dsp::DeEsser(sampleRate));
}

extern "C" JNIEXPORT void JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeProcessDeEsser(JNIEnv* env, jobject, jlong handle, jfloatArray samplesJ, jint count) {
    if (!handle || count <= 0) return;
    auto* ds = reinterpret_cast<podrecorder::dsp::DeEsser*>(handle);
    jfloat* data = env->GetFloatArrayElements(samplesJ, nullptr);
    ds->process(data, static_cast<size_t>(count));
    env->ReleaseFloatArrayElements(samplesJ, data, 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeDestroyDeEsser(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<podrecorder::dsp::DeEsser*>(handle);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeCreateSpeechLeveler(JNIEnv*, jobject, jdouble sampleRate) {
    return reinterpret_cast<jlong>(new podrecorder::dsp::SpeechLeveler(sampleRate));
}

extern "C" JNIEXPORT void JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeProcessSpeechLeveler(JNIEnv* env, jobject, jlong handle, jfloatArray samplesJ, jint count) {
    if (!handle || count <= 0) return;
    auto* lvl = reinterpret_cast<podrecorder::dsp::SpeechLeveler*>(handle);
    jfloat* data = env->GetFloatArrayElements(samplesJ, nullptr);
    lvl->process(data, static_cast<size_t>(count));
    env->ReleaseFloatArrayElements(samplesJ, data, 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeDestroySpeechLeveler(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<podrecorder::dsp::SpeechLeveler*>(handle);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeCreateCompressor(JNIEnv*, jobject, jdouble sampleRate) {
    return reinterpret_cast<jlong>(new podrecorder::dsp::SingleBandCompressor(sampleRate));
}

extern "C" JNIEXPORT void JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeProcessCompressor(JNIEnv* env, jobject, jlong handle, jfloatArray samplesJ, jint count) {
    if (!handle || count <= 0) return;
    auto* comp = reinterpret_cast<podrecorder::dsp::SingleBandCompressor*>(handle);
    jfloat* data = env->GetFloatArrayElements(samplesJ, nullptr);
    comp->process(data, static_cast<size_t>(count));
    env->ReleaseFloatArrayElements(samplesJ, data, 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeDestroyCompressor(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<podrecorder::dsp::SingleBandCompressor*>(handle);
}

extern "C" JNIEXPORT void JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeApplyGain(JNIEnv* env, jobject, jfloatArray samplesJ, jint count, jdouble gainDb) {
    if (count <= 0) return;
    jfloat* data = env->GetFloatArrayElements(samplesJ, nullptr);
    podrecorder::dsp::applyGainDb(data, static_cast<size_t>(count), gainDb);
    env->ReleaseFloatArrayElements(samplesJ, data, 0);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeCreateLimiter(JNIEnv*, jobject, jdouble sampleRate, jdouble ceilingDbtp) {
    return reinterpret_cast<jlong>(new podrecorder::dsp::LookaheadLimiter(sampleRate, ceilingDbtp));
}

extern "C" JNIEXPORT void JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeProcessLimiter(JNIEnv* env, jobject, jlong handle, jfloatArray samplesJ, jint count) {
    if (!handle || count <= 0) return;
    auto* lim = reinterpret_cast<podrecorder::dsp::LookaheadLimiter*>(handle);
    jfloat* data = env->GetFloatArrayElements(samplesJ, nullptr);
    lim->process(data, static_cast<size_t>(count));
    env->ReleaseFloatArrayElements(samplesJ, data, 0);
}

extern "C" JNIEXPORT void JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeDestroyLimiter(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<podrecorder::dsp::LookaheadLimiter*>(handle);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeCreateEbur128(JNIEnv*, jobject, jint channels, jint sampleRate) {
    return reinterpret_cast<jlong>(ebur128_init(static_cast<unsigned int>(channels), static_cast<unsigned long>(sampleRate), EBUR128_MODE_I | EBUR128_MODE_TRUE_PEAK));
}

extern "C" JNIEXPORT void JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeAddFramesEbur128(JNIEnv* env, jobject, jlong handle, jfloatArray samplesJ, jint frames) {
    if (!handle || frames <= 0) return;
    auto* st = reinterpret_cast<ebur128_state*>(handle);
    jfloat* data = env->GetFloatArrayElements(samplesJ, nullptr);
    ebur128_add_frames_float(st, data, static_cast<size_t>(frames));
    env->ReleaseFloatArrayElements(samplesJ, data, JNI_ABORT);
}

extern "C" JNIEXPORT jdouble JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeGetLoudnessEbur128(JNIEnv*, jobject, jlong handle) {
    if (!handle) return -70.0;
    auto* st = reinterpret_cast<ebur128_state*>(handle);
    double lufs = -70.0;
    if (ebur128_loudness_global(st, &lufs) != EBUR128_SUCCESS) return -70.0;
    return lufs;
}

extern "C" JNIEXPORT void JNICALL
Java_com_podrecorder_processing_NativeDsp_nativeDestroyEbur128(JNIEnv*, jobject, jlong handle) {
    if (!handle) return;
    auto* st = reinterpret_cast<ebur128_state*>(handle);
    ebur128_destroy(&st);
}
