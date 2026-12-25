---
name: android-build-verify
description: >-
  Build, unit-test, run native C++ DSP host checks, execute emulator instrumentation tests,
  and produce verified signed release APKs for PodRecorder using the local Java 21, NDK 29,
  CMake 3.31.6, and medium_phone emulator toolchain.
---

# PodRecorder Build & Verification Runbook

## Environment
- `JAVA_HOME=/usr/lib/jvm/java-21-openjdk` (system default is Java 27; Gradle requires Java 21)
- `ANDROID_HOME=/home/gosz/Android/Sdk`, `ANDROID_SDK_ROOT=/home/gosz/Android/Sdk`
- NDK `29.0.14206865`, CMake `3.31.6`, AVD `medium_phone`

## 1. Host C++ DSP + libebur128 Purity Check
Run after any edit to `app/src/main/cpp/dsp_core.h`:
```bash
gcc -O2 -pthread -I app/src/main/cpp/third_party/libebur128/ebur128 -I app/src/main/cpp/third_party/libebur128/ebur128/queue -c app/src/main/cpp/third_party/libebur128/ebur128/ebur128.c -o /tmp/ebur128.o \
&& gcc -O2 -pthread -I app/src/main/cpp/third_party/libebur128/ebur128 -c app/src/main/cpp/third_party/libebur128/ebur128/ebur128/once.pthread.c -o /tmp/ebur128_once.o \
&& g++ -std=c++17 -O2 -pthread -I app/src/main/cpp -I app/src/main/cpp/third_party/libebur128/ebur128 -I app/src/main/cpp/third_party/libebur128/ebur128/queue app/src/main/cpp/dsp_core_host_test.cpp /tmp/ebur128.o /tmp/ebur128_once.o -lm -o /tmp/dsp_core_host_test \
&& /tmp/dsp_core_host_test
```

## 2. Unit & Emulator Instrumentation Tests
```bash
ANDROID_HOME=/home/gosz/Android/Sdk ANDROID_SDK_ROOT=/home/gosz/Android/Sdk \
PATH=/home/gosz/Android/Sdk/platform-tools:$PATH \
JAVA_HOME=/usr/lib/jvm/java-21-openjdk \
./gradlew testDebugUnitTest connectedDebugAndroidTest --console=plain
```

## 3. Signed Release APK & Verification
Requires gitignored `podrecorder-release.jks` and `keystore.properties` in repo root:
```bash
JAVA_HOME=/usr/lib/jvm/java-21-openjdk ./gradlew assembleRelease --console=plain
/home/gosz/Android/Sdk/build-tools/36.0.0/apksigner verify --print-certs app/build/outputs/apk/release/app-release.apk
```
