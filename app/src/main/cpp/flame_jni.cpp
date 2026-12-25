#include <jni.h>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <vector>
#include "lame.h"

namespace {

uint32_t readU32Le(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) |
           (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) |
           (static_cast<uint32_t>(p[3]) << 24);
}

uint16_t readU16Le(const uint8_t* p) {
    return static_cast<uint16_t>(p[0]) | (static_cast<uint16_t>(p[1]) << 8);
}

struct WavInfo {
    uint16_t channels = 0;
    uint32_t sampleRate = 0;
    uint16_t bitsPerSample = 0;
    uint32_t dataSize = 0;
    bool valid = false;
};

WavInfo parseWavHeader(FILE* f) {
    WavInfo info;
    uint8_t riff[12];
    if (std::fread(riff, 1, 12, f) != 12) return info;
    if (std::memcmp(riff, "RIFF", 4) != 0 || std::memcmp(riff + 8, "WAVE", 4) != 0) return info;

    uint8_t chunk[8];
    while (std::fread(chunk, 1, 8, f) == 8) {
        const uint32_t size = readU32Le(chunk + 4);
        if (std::memcmp(chunk, "fmt ", 4) == 0 && size >= 16) {
            std::vector<uint8_t> fmt(size);
            if (std::fread(fmt.data(), 1, size, f) != size) return info;
            const uint16_t audioFormat = readU16Le(fmt.data());
            if (audioFormat != 1) return info; // PCM only
            info.channels = readU16Le(fmt.data() + 2);
            info.sampleRate = readU32Le(fmt.data() + 4);
            info.bitsPerSample = readU16Le(fmt.data() + 14);
        } else if (std::memcmp(chunk, "data", 4) == 0) {
            info.dataSize = size;
            info.valid = (info.channels == 1 || info.channels == 2) &&
                         (info.bitsPerSample == 16 || info.bitsPerSample == 24) &&
                         info.sampleRate > 0;
            return info;
        } else {
            if (std::fseek(f, static_cast<long>(size), SEEK_CUR) != 0) return info;
        }
    }
    return info;
}

float readSampleAsFloat(const uint8_t* p, uint16_t bits) {
    if (bits == 16) {
        const int16_t v = static_cast<int16_t>(readU16Le(p));
        return static_cast<float>(v) / 32768.0f;
    }
    uint32_t u = static_cast<uint32_t>(p[0]) |
                 (static_cast<uint32_t>(p[1]) << 8) |
                 (static_cast<uint32_t>(p[2]) << 16);
    if (u & 0x800000u) u |= 0xFF000000u;
    const int32_t v = static_cast<int32_t>(u);
    return static_cast<float>(v) / 8388608.0f;
}

} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_podrecorder_processing_FlameEncoder_nativeEncodeWavToMp3(
    JNIEnv* env,
    jobject /* thiz */,
    jstring inputPathJ,
    jstring outputPathJ,
    jint bitrateKbps,
    jint targetSampleRate
) {
    if (bitrateKbps != 64 && bitrateKbps != 80 && bitrateKbps != 96 && bitrateKbps != 128) {
        return JNI_FALSE;
    }

    const char* inputPath = env->GetStringUTFChars(inputPathJ, nullptr);
    const char* outputPath = env->GetStringUTFChars(outputPathJ, nullptr);
    if (!inputPath || !outputPath) {
        if (inputPath) env->ReleaseStringUTFChars(inputPathJ, inputPath);
        if (outputPath) env->ReleaseStringUTFChars(outputPathJ, outputPath);
        return JNI_FALSE;
    }

    FILE* in = std::fopen(inputPath, "rb");
    FILE* out = std::fopen(outputPath, "wb");
    env->ReleaseStringUTFChars(inputPathJ, inputPath);
    env->ReleaseStringUTFChars(outputPathJ, outputPath);

    if (!in || !out) {
        if (in) std::fclose(in);
        if (out) std::fclose(out);
        return JNI_FALSE;
    }

    const WavInfo wav = parseWavHeader(in);
    if (!wav.valid) {
        std::fclose(in);
        std::fclose(out);
        return JNI_FALSE;
    }

    lame_t lame = lame_init();
    if (!lame) {
        std::fclose(in);
        std::fclose(out);
        return JNI_FALSE;
    }

    lame_set_in_samplerate(lame, static_cast<int>(wav.sampleRate));
    lame_set_out_samplerate(lame, targetSampleRate > 0 ? targetSampleRate : static_cast<int>(wav.sampleRate));
    lame_set_num_channels(lame, wav.channels);
    lame_set_mode(lame, wav.channels == 1 ? MONO : JOINT_STEREO);
    lame_set_VBR(lame, vbr_off); // FLAME targets standard CBR podcast MP3
    lame_set_brate(lame, bitrateKbps);
    lame_set_quality(lame, 2);

    if (lame_init_params(lame) < 0) {
        lame_close(lame);
        std::fclose(in);
        std::fclose(out);
        return JNI_FALSE;
    }

    constexpr size_t FRAMES_PER_CHUNK = 4096;
    const size_t bytesPerSample = wav.bitsPerSample / 8;
    const size_t bytesPerFrame = bytesPerSample * wav.channels;

    std::vector<uint8_t> rawBuf(FRAMES_PER_CHUNK * bytesPerFrame);
    std::vector<float> left(FRAMES_PER_CHUNK);
    std::vector<float> right(FRAMES_PER_CHUNK);
    // FLAME uses up to 48-64 frames of lookahead; size flush buffer generously so tail frames are never dropped.
    std::vector<unsigned char> mp3Buf(128 * 1024);

    uint32_t remainingBytes = wav.dataSize;
    bool ok = true;

    while (remainingBytes >= bytesPerFrame) {
        const size_t toRead = std::min(rawBuf.size(), static_cast<size_t>(remainingBytes));
        const size_t bytesRead = std::fread(rawBuf.data(), 1, toRead, in);
        const size_t frames = bytesRead / bytesPerFrame;
        if (frames == 0) break;
        remainingBytes -= static_cast<uint32_t>(frames * bytesPerFrame);

        for (size_t i = 0; i < frames; ++i) {
            const uint8_t* frame = rawBuf.data() + i * bytesPerFrame;
            left[i] = readSampleAsFloat(frame, wav.bitsPerSample);
            right[i] = wav.channels == 2
                ? readSampleAsFloat(frame + bytesPerSample, wav.bitsPerSample)
                : left[i];
        }

        const int written = lame_encode_buffer_ieee_float(
            lame,
            left.data(),
            wav.channels == 2 ? right.data() : left.data(),
            static_cast<int>(frames),
            mp3Buf.data(),
            static_cast<int>(mp3Buf.size())
        );
        if (written < 0 || (written > 0 && std::fwrite(mp3Buf.data(), 1, static_cast<size_t>(written), out) != static_cast<size_t>(written))) {
            ok = false;
            break;
        }
    }

    if (ok) {
        const int flushed = lame_encode_flush(lame, mp3Buf.data(), static_cast<int>(mp3Buf.size()));
        if (flushed > 0 && std::fwrite(mp3Buf.data(), 1, static_cast<size_t>(flushed), out) != static_cast<size_t>(flushed)) {
            ok = false;
        }
    }

    lame_close(lame);
    std::fclose(in);
    std::fclose(out);
    return ok ? JNI_TRUE : JNI_FALSE;
}
