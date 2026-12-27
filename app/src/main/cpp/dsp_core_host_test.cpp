#include <cassert>
#include <cmath>
#include <cstdio>
#include <vector>
#include "dsp_core.h"
#include "ebur128.h"

static float rms(const std::vector<float>& buf, size_t start = 0) {
    double sum = 0.0;
    size_t n = buf.size() - start;
    for (size_t i = start; i < buf.size(); ++i) sum += static_cast<double>(buf[i]) * buf[i];
    return static_cast<float>(std::sqrt(sum / static_cast<double>(n)));
}

int main() {
    constexpr double sr = 48000.0;
    constexpr size_t n = 48000 * 2;

    // 1. 100 Hz HPF strongly attenuates 30 Hz rumble.
    std::vector<float> rumble(n);
    for (size_t i = 0; i < n; ++i) rumble[i] = 0.5f * std::sin(2.0 * podrecorder::dsp::kPi * 30.0 * i / sr);
    const float rumbleBefore = rms(rumble, 24000);
    podrecorder::dsp::HighPassFilter hpf(sr, 100.0);
    hpf.process(rumble.data(), rumble.size());
    const float rumbleAfter = rms(rumble, 24000);
    assert(rumbleAfter < rumbleBefore * 0.2f);

    // 2. Soft-knee RMS compressor gently controls loud signal.
    std::vector<float> loud(n, 0.0f);
    for (size_t i = 0; i < n; ++i) loud[i] = 0.8f * std::sin(2.0 * podrecorder::dsp::kPi * 1000.0 * i / sr);
    const float loudBefore = rms(loud, 24000);
    podrecorder::dsp::SingleBandCompressor comp(sr);
    comp.process(loud.data(), loud.size());
    const float loudAfter = rms(loud, 24000);
    assert(loudAfter < loudBefore);

    // 3. libebur128 measures loudness & normalizes to -19.0 LUFS, lookahead limiter enforces -1.0 dBTP smoothly.
    std::vector<float> tone(n);
    for (size_t i = 0; i < n; ++i) tone[i] = 0.25f * std::sin(2.0 * podrecorder::dsp::kPi * 1000.0 * i / sr);
    ebur128_state* st = ebur128_init(1, 48000, EBUR128_MODE_I | EBUR128_MODE_TRUE_PEAK);
    assert(st != nullptr);
    ebur128_add_frames_float(st, tone.data(), tone.size());
    double lufs = 0.0;
    assert(ebur128_loudness_global(st, &lufs) == EBUR128_SUCCESS);
    const double gainDb = -19.0 - lufs;
    podrecorder::dsp::applyGainDb(tone.data(), tone.size(), gainDb);

    podrecorder::dsp::LookaheadLimiter limiter(sr, -1.0);
    limiter.process(tone.data(), tone.size());

    const float ceiling = static_cast<float>(std::pow(10.0, -1.0 / 20.0));
    for (float s : tone) assert(std::fabs(s) <= ceiling + 1e-5f);

    ebur128_state* st2 = ebur128_init(1, 48000, EBUR128_MODE_I);
    ebur128_add_frames_float(st2, tone.data(), tone.size());
    double lufsAfter = 0.0;
    assert(ebur128_loudness_global(st2, &lufsAfter) == EBUR128_SUCCESS);
    assert(std::fabs(lufsAfter - (-19.0)) < 0.5);

    // 4. Verify sliding-window lookahead limiter ducks a sudden +10 dB vocal plosive smoothly with zero clicks.
    std::vector<float> burst(48000, 0.0f);
    for (size_t i = 0; i < burst.size(); ++i) {
        const float amp = (i >= 12000 && i < 16800) ? 2.8f : 0.15f;
        burst[i] = amp * std::sin(2.0 * podrecorder::dsp::kPi * 440.0 * i / sr);
    }
    const float ceil15 = static_cast<float>(std::pow(10.0, -1.5 / 20.0));
    podrecorder::dsp::LookaheadLimiter burstLimiter(sr, -1.5);
    burstLimiter.process(burst.data(), burst.size());
    float maxOut = 0.0f;
    float maxDiff = 0.0f;
    for (size_t i = 1; i < burst.size(); ++i) {
        maxOut = std::max(maxOut, std::fabs(burst[i]));
        maxDiff = std::max(maxDiff, std::fabs(burst[i] - burst[i - 1]));
    }
    assert(maxOut <= ceil15 + 1e-5f);
    // Smooth 440 Hz sine max per-sample delta is <= 2*pi*440/48000 * ceil15 ~= 0.049; a click would jump > 0.3!
    assert(maxDiff < 0.12f);

    // 5. Verify deep 95 Hz voice fundamental (+8 dB) stays completely ripple-free with 10 ms lookahead + 25 ms hold.
    std::vector<float> deepVoice(48000);
    for (size_t i = 0; i < deepVoice.size(); ++i) {
        deepVoice[i] = 2.0f * std::sin(2.0 * podrecorder::dsp::kPi * 95.0 * i / sr);
    }
    podrecorder::dsp::LookaheadLimiter voiceLimiter(sr, -2.0);
    voiceLimiter.process(deepVoice.data(), deepVoice.size());
    const float ceil20 = static_cast<float>(std::pow(10.0, -2.0 / 20.0));
    // Check steady-state 2nd half (24000..47999): gain must be flat, so peak == ceiling and RMS == peak / sqrt(2) (pure sine!).
    double sumSq = 0.0;
    float maxVoice = 0.0f;
    for (size_t i = 24000; i < deepVoice.size(); ++i) {
        sumSq += static_cast<double>(deepVoice[i]) * deepVoice[i];
        maxVoice = std::max(maxVoice, std::fabs(deepVoice[i]));
    }
    const double voiceRms = std::sqrt(sumSq / 24000.0);
    const double crestRatio = maxVoice / voiceRms; // pure sine = sqrt(2) = 1.4142; clipped/rippled sine < 1.38 or > 1.45!
    assert(maxVoice <= ceil20 + 1e-5f);
    assert(std::fabs(crestRatio - 1.4142) < 0.015);
    std::printf("95Hz voice limiter purity: max=%.4f crest=%.4f (pure sine=1.4142)\n", maxVoice, crestRatio);

    // 6. VoiceEq: gently cuts 300 Hz mud (-1.5 dB) and boosts 3.5 kHz presence (+1.0 dB).
    std::vector<float> mud(n), pres(n);
    for (size_t i = 0; i < n; ++i) {
        mud[i] = 0.3f * std::sin(2.0 * podrecorder::dsp::kPi * 300.0 * i / sr);
        pres[i] = 0.3f * std::sin(2.0 * podrecorder::dsp::kPi * 3500.0 * i / sr);
    }
    const float mudBefore = rms(mud, 24000);
    const float presBefore = rms(pres, 24000);
    podrecorder::dsp::VoiceEq eq1(sr), eq2(sr);
    eq1.process(mud.data(), mud.size());
    eq2.process(pres.data(), pres.size());
    assert(rms(mud, 24000) < mudBefore * 0.88f);
    assert(rms(pres, 24000) > presBefore * 1.09f);

    // 7. Split-band DeEsser: attenuates loud 7 kHz sibilance while leaving 400 Hz speech untouched.
    std::vector<float> sib(n), body(n);
    for (size_t i = 0; i < n; ++i) {
        sib[i] = 0.35f * std::sin(2.0 * podrecorder::dsp::kPi * 7000.0 * i / sr);
        body[i] = 0.35f * std::sin(2.0 * podrecorder::dsp::kPi * 400.0 * i / sr);
    }
    const float sibBefore = rms(sib, 24000);
    const float bodyBefore = rms(body, 24000);
    podrecorder::dsp::DeEsser ds1(sr), ds2(sr);
    ds1.process(sib.data(), sib.size());
    ds2.process(body.data(), body.size());
    assert(rms(sib, 24000) < sibBefore * 0.72f);
    assert(std::fabs(rms(body, 24000) - bodyBefore) < bodyBefore * 0.02f);

    // 8. Downward expander inside SingleBandCompressor attenuates -56 dBFS pause floor while leaving -26 dBFS speech untouched.
    std::vector<float> floorNoise(n), normalVoice(n);
    const float floorAmp = static_cast<float>(std::pow(10.0, -56.0 / 20.0));
    const float voiceAmp = static_cast<float>(std::pow(10.0, -26.0 / 20.0));
    for (size_t i = 0; i < n; ++i) {
        floorNoise[i] = floorAmp * std::sin(2.0 * podrecorder::dsp::kPi * 500.0 * i / sr);
        normalVoice[i] = voiceAmp * std::sin(2.0 * podrecorder::dsp::kPi * 500.0 * i / sr);
    }
    const float floorBefore = rms(floorNoise, 24000);
    const float nvBefore = rms(normalVoice, 24000);
    podrecorder::dsp::SingleBandCompressor exp1(sr), exp2(sr);
    exp1.process(floorNoise.data(), floorNoise.size());
    exp2.process(normalVoice.data(), normalVoice.size());
    assert(rms(floorNoise, 24000) < floorBefore * 0.65f);
    assert(std::fabs(rms(normalVoice, 24000) - nvBefore) < nvBefore * 0.03f);

    // 9. SpeechLeveler narrows a 12 dB quiet/loud speech swing without chasing -56 dBFS silence.
    std::vector<float> swing(48000 * 6);
    const float quietAmp = static_cast<float>(std::pow(10.0, -30.0 / 20.0));
    const float loudAmp = static_cast<float>(std::pow(10.0, -18.0 / 20.0));
    const float pauseAmp = static_cast<float>(std::pow(10.0, -56.0 / 20.0));
    for (size_t i = 0; i < swing.size(); ++i) {
        const float a = (i < 48000 * 2) ? quietAmp : (i < 48000 * 4 ? loudAmp : pauseAmp);
        swing[i] = a * std::sin(2.0 * podrecorder::dsp::kPi * 440.0 * i / sr);
    }
    podrecorder::dsp::SpeechLeveler lvl(sr);
    lvl.process(swing.data(), swing.size());
    auto segRms = [&](size_t s, size_t e) {
        double sum = 0.0;
        for (size_t i = s; i < e; ++i) sum += static_cast<double>(swing[i]) * swing[i];
        return 20.0 * std::log10(std::sqrt(sum / static_cast<double>(e - s)) + 1e-18);
    };
    const double qDb = segRms(48000 * 1, 48000 * 2);
    const double lDb = segRms(48000 * 3, 48000 * 4);
    assert(std::fabs(lDb - qDb) < 5.0); // 12 dB gap narrowed to < 5 dB!

    ebur128_destroy(&st);
    ebur128_destroy(&st2);
    std::printf("dsp_core_host_test PASSED (rumble %.3f->%.3f, loud %.3f->%.3f, lufs %.2f->%.2f)\n",
                rumbleBefore, rumbleAfter, loudBefore, loudAfter, lufs, lufsAfter);
    return 0;
}
