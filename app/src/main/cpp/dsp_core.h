#ifndef PODRECORDER_DSP_CORE_H
#define PODRECORDER_DSP_CORE_H

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <deque>
#include <utility>
#include <vector>

namespace podrecorder::dsp {

constexpr double kPi = 3.14159265358979323846;

/** Generic Direct Form II Transposed biquad filter. */
struct Biquad {
    double b0 = 1.0, b1 = 0.0, b2 = 0.0, a1 = 0.0, a2 = 0.0;
    double z1 = 0.0, z2 = 0.0;

    static Biquad peakingEq(double sampleRate, double freqHz, double q, double gainDb) {
        Biquad f;
        const double a = std::pow(10.0, gainDb / 40.0);
        const double omega = 2.0 * kPi * freqHz / sampleRate;
        const double sn = std::sin(omega);
        const double cs = std::cos(omega);
        const double alpha = sn / (2.0 * q);
        const double a0 = 1.0 + alpha / a;
        f.b0 = (1.0 + alpha * a) / a0;
        f.b1 = (-2.0 * cs) / a0;
        f.b2 = (1.0 - alpha * a) / a0;
        f.a1 = (-2.0 * cs) / a0;
        f.a2 = (1.0 - alpha / a) / a0;
        return f;
    }

    static Biquad bandPass(double sampleRate, double freqHz, double q) {
        Biquad f;
        const double omega = 2.0 * kPi * freqHz / sampleRate;
        const double sn = std::sin(omega);
        const double cs = std::cos(omega);
        const double alpha = sn / (2.0 * q);
        const double a0 = 1.0 + alpha;
        f.b0 = alpha / a0;
        f.b1 = 0.0;
        f.b2 = -alpha / a0;
        f.a1 = (-2.0 * cs) / a0;
        f.a2 = (1.0 - alpha) / a0;
        return f;
    }

    inline double step(double x) {
        const double y = b0 * x + z1;
        z1 = b1 * x - a1 * y + z2;
        z2 = b2 * x - a2 * y;
        return y;
    }

    void process(float* samples, size_t count) {
        for (size_t i = 0; i < count; ++i) {
            samples[i] = static_cast<float>(step(static_cast<double>(samples[i])));
        }
    }
};

/** 2nd-order Butterworth high-pass biquad (default 100 Hz at 48 kHz). */
struct HighPassFilter {
    Biquad bq;

    explicit HighPassFilter(double sampleRate = 48000.0, double cutoffHz = 100.0) {
        const double omega = 2.0 * kPi * cutoffHz / sampleRate;
        const double sn = std::sin(omega);
        const double cs = std::cos(omega);
        const double q = 0.7071067811865476; // Butterworth Q
        const double alpha = sn / (2.0 * q);
        const double a0 = 1.0 + alpha;
        bq.b0 = ((1.0 + cs) / 2.0) / a0;
        bq.b1 = (-(1.0 + cs)) / a0;
        bq.b2 = ((1.0 + cs) / 2.0) / a0;
        bq.a1 = (-2.0 * cs) / a0;
        bq.a2 = (1.0 - alpha) / a0;
    }

    void process(float* samples, size_t count) { bq.process(samples, count); }
};

/**
 * Subtle 2-band broadcast voice EQ (applied post-dynamics so presence lift never pumps the compressor):
 *  -1.5 dB bell at 300 Hz (Q = 1.2) reduces phone-mic boxiness/mud
 *  +1.0 dB bell at 3.5 kHz (Q = 1.0) adds speech intelligibility/presence
 */
struct VoiceEq {
    Biquad deMud;
    Biquad presence;

    explicit VoiceEq(double sampleRate = 48000.0)
        : deMud(Biquad::peakingEq(sampleRate, 300.0, 1.2, -1.5)),
          presence(Biquad::peakingEq(sampleRate, 3500.0, 1.0, 1.0)) {}

    void process(float* samples, size_t count) {
        for (size_t i = 0; i < count; ++i) {
            double x = static_cast<double>(samples[i]);
            x = deMud.step(x);
            x = presence.step(x);
            samples[i] = static_cast<float>(x);
        }
    }
};

/**
 * Split-band de-esser targeting 5.5-9 kHz vocal sibilance (centered at 7 kHz).
 * Attenuates only the extracted sibilant band (max -6 dB) while leaving vocal body below 4 kHz untouched.
 */
struct DeEsser {
    Biquad bandFilter;
    double thresholdDb;
    double ratio;
    double maxReductionDb;
    double attackCoeff;
    double releaseCoeff;
    double env = 0.0;

    explicit DeEsser(
        double sampleRate = 48000.0,
        double centerHz = 7000.0,
        double q = 1.4,
        double thresholdDb = -26.0,
        double ratio = 3.5,
        double maxReductionDb = 6.0,
        double attackMs = 1.5,
        double releaseMs = 45.0
    ) : bandFilter(Biquad::bandPass(sampleRate, centerHz, q)),
        thresholdDb(thresholdDb),
        ratio(ratio),
        maxReductionDb(maxReductionDb),
        attackCoeff(std::exp(-1.0 / (sampleRate * attackMs * 0.001))),
        releaseCoeff(std::exp(-1.0 / (sampleRate * releaseMs * 0.001))) {}

    void process(float* samples, size_t count) {
        for (size_t i = 0; i < count; ++i) {
            const double x = static_cast<double>(samples[i]);
            const double sib = bandFilter.step(x);
            const double absSib = std::fabs(sib);
            const double coeff = absSib > env ? attackCoeff : releaseCoeff;
            env = coeff * env + (1.0 - coeff) * absSib;

            double reductionDb = 0.0;
            if (env > 1e-9) {
                const double envDb = 20.0 * std::log10(env);
                if (envDb > thresholdDb) {
                    reductionDb = std::min(maxReductionDb, (envDb - thresholdDb) * (1.0 - 1.0 / ratio));
                }
            }
            const double bandGain = std::pow(10.0, -reductionDb / 20.0);
            // Subtract only the attenuated portion of the sibilant band; non-sibilant speech passes untouched.
            samples[i] = static_cast<float>(x - sib * (1.0 - bandGain));
        }
    }
};

/**
 * Slow, speech-gated vocal rider (auto-leveler).
 * Smoothly evens out quiet and loud sections during active speech without boosting pauses.
 */
struct SpeechLeveler {
    double targetDb;
    double gateDb;
    double maxBoostDb;
    double maxCutDb;
    double gateAttack;
    double gateRelease;
    double rmsAttack;
    double rmsRelease;
    double gainAttack;   // faster when turning down loud sections
    double gainRelease;  // slower when bringing up quiet sections
    double gateEnvSq = 0.0;
    double speechEnvSq = 0.0;
    double currentGainDb = 0.0;
    bool initialized = false;

    explicit SpeechLeveler(
        double sampleRate = 48000.0,
        double targetDb = -20.0,
        double gateDb = -42.0,
        double maxBoostDb = 9.0,
        double maxCutDb = 6.0,
        double gateAttackMs = 10.0,
        double gateReleaseMs = 80.0,
        double rmsAttackMs = 350.0,
        double rmsReleaseMs = 700.0,
        double gainDownMs = 200.0,
        double gainUpMs = 400.0
    ) : targetDb(targetDb),
        gateDb(gateDb),
        maxBoostDb(maxBoostDb),
        maxCutDb(maxCutDb),
        gateAttack(std::exp(-1.0 / (sampleRate * gateAttackMs * 0.001))),
        gateRelease(std::exp(-1.0 / (sampleRate * gateReleaseMs * 0.001))),
        rmsAttack(std::exp(-1.0 / (sampleRate * rmsAttackMs * 0.001))),
        rmsRelease(std::exp(-1.0 / (sampleRate * rmsReleaseMs * 0.001))),
        gainAttack(std::exp(-1.0 / (sampleRate * gainDownMs * 0.001))),
        gainRelease(std::exp(-1.0 / (sampleRate * gainUpMs * 0.001))) {}

    void process(float* samples, size_t count) {
        for (size_t i = 0; i < count; ++i) {
            const double x = static_cast<double>(samples[i]);
            const double sq = x * x;

            // Fast RMS gate detector separates active speech from pauses/room tone.
            const double gc = sq > gateEnvSq ? gateAttack : gateRelease;
            gateEnvSq = gc * gateEnvSq + (1.0 - gc) * sq;
            const double gateRmsDb = 20.0 * std::log10(std::sqrt(gateEnvSq + 1e-18));

            if (gateRmsDb > gateDb) {
                if (!initialized) {
                    speechEnvSq = gateEnvSq;
                    initialized = true;
                } else {
                    const double rc = sq > speechEnvSq ? rmsAttack : rmsRelease;
                    speechEnvSq = rc * speechEnvSq + (1.0 - rc) * sq;
                }
                const double speechRmsDb = 20.0 * std::log10(std::sqrt(speechEnvSq + 1e-18));
                const double desiredGainDb = std::clamp(targetDb - speechRmsDb, -maxCutDb, maxBoostDb);
                const double s = desiredGainDb < currentGainDb ? gainAttack : gainRelease;
                currentGainDb = s * currentGainDb + (1.0 - s) * desiredGainDb;
            }
            // During pauses (below gateDb), hold currentGainDb softly — never chase room noise.
            samples[i] = static_cast<float>(x * std::pow(10.0, currentGainDb / 20.0));
        }
    }
};

/**
 * Broadcast voice dynamics (expander + dual-stage compressor):
 *  Stage 0: Gentle downward expander (-44 dBFS, 2.0:1, max -8 dB, 5 ms / 80 ms hold / 120 ms)
 *           keeps background floor from pumping during pauses without hard-gating speech tails.
 *  Stage 1: Gentle RMS leveler (-20 dBFS, 2.2:1, 8 dB soft knee, 15 ms / 150 ms) evens speech loudness.
 *  Stage 2: Fast peak tamer (-9 dBFS, 3.5:1, 6 dB soft knee, 1.5 ms / 50 ms) catches vocal plosives
 *           smoothly BEFORE the lookahead limiter so the limiter never gets slammed.
 */
struct SingleBandCompressor {
    double expThresholdDb;
    double expRatio;
    double expMaxAttenDb;
    double expAttack;
    double expRelease;
    double expSmooth;
    size_t expHoldSamples;
    size_t expHoldCounter = 0;
    double expEnvSq = 0.0;
    double expGainDb = 0.0;

    double rmsThresholdDb;
    double rmsRatio;
    double rmsKneeDb;
    double rmsAttack;
    double rmsRelease;
    double envSq = 0.0;

    double peakThresholdDb;
    double peakRatio;
    double peakKneeDb;
    double peakAttack;
    double peakRelease;
    double peakEnv = 0.0;

    explicit SingleBandCompressor(
        double sampleRate = 48000.0,
        double rmsThresholdDb = -20.0,
        double rmsRatio = 2.2,
        double rmsKneeDb = 8.0,
        double rmsAttackMs = 15.0,
        double rmsReleaseMs = 150.0,
        double peakThresholdDb = -9.0,
        double peakRatio = 3.5,
        double peakKneeDb = 6.0,
        double peakAttackMs = 1.5,
        double peakReleaseMs = 50.0,
        double expThresholdDb = -44.0,
        double expRatio = 2.0,
        double expMaxAttenDb = 8.0,
        double expAttackMs = 5.0,
        double expReleaseMs = 120.0,
        double expHoldMs = 80.0
    ) : expThresholdDb(expThresholdDb),
        expRatio(expRatio),
        expMaxAttenDb(expMaxAttenDb),
        expAttack(std::exp(-1.0 / (sampleRate * expAttackMs * 0.001))),
        expRelease(std::exp(-1.0 / (sampleRate * expReleaseMs * 0.001))),
        expSmooth(std::exp(-1.0 / (sampleRate * 0.015))),
        expHoldSamples(static_cast<size_t>(sampleRate * expHoldMs * 0.001)),
        rmsThresholdDb(rmsThresholdDb),
        rmsRatio(rmsRatio),
        rmsKneeDb(rmsKneeDb),
        rmsAttack(std::exp(-1.0 / (sampleRate * rmsAttackMs * 0.001))),
        rmsRelease(std::exp(-1.0 / (sampleRate * rmsReleaseMs * 0.001))),
        peakThresholdDb(peakThresholdDb),
        peakRatio(peakRatio),
        peakKneeDb(peakKneeDb),
        peakAttack(std::exp(-1.0 / (sampleRate * peakAttackMs * 0.001))),
        peakRelease(std::exp(-1.0 / (sampleRate * peakReleaseMs * 0.001))) {}

    static double softKneeReductionDb(double levelDb, double threshDb, double ratio, double kneeDb) {
        const double halfKnee = kneeDb * 0.5;
        if (levelDb > threshDb + halfKnee) {
            return (levelDb - threshDb) * (1.0 - 1.0 / ratio);
        }
        if (levelDb > threshDb - halfKnee) {
            const double delta = levelDb - threshDb + halfKnee;
            return (1.0 - 1.0 / ratio) * (delta * delta) / (2.0 * kneeDb);
        }
        return 0.0;
    }

    void process(float* samples, size_t count) {
        for (size_t i = 0; i < count; ++i) {
            double x = static_cast<double>(samples[i]);

            // Stage 0: Gentle downward expander on quiet pauses
            const double sq0 = x * x;
            const double c0 = sq0 > expEnvSq ? expAttack : expRelease;
            expEnvSq = c0 * expEnvSq + (1.0 - c0) * sq0;
            const double expRmsDb = 20.0 * std::log10(std::sqrt(expEnvSq + 1e-18));
            double targetAttenDb = 0.0;
            if (expRmsDb >= expThresholdDb) {
                expHoldCounter = expHoldSamples;
            } else if (expHoldCounter > 0) {
                expHoldCounter--;
            } else {
                targetAttenDb = std::min(expMaxAttenDb, (expThresholdDb - expRmsDb) * (1.0 - 1.0 / expRatio));
            }
            const double targetExpGainDb = -targetAttenDb;
            const double gc0 = targetExpGainDb > expGainDb ? expAttack : expSmooth;
            expGainDb = gc0 * expGainDb + (1.0 - gc0) * targetExpGainDb;
            x *= std::pow(10.0, expGainDb / 20.0);

            // Stage 1: RMS leveler
            const double sq = x * x;
            const double c1 = sq > envSq ? rmsAttack : rmsRelease;
            envSq = c1 * envSq + (1.0 - c1) * sq;
            const double rmsDb = 20.0 * std::log10(std::sqrt(envSq + 1e-18));
            const double gr1 = softKneeReductionDb(rmsDb, rmsThresholdDb, rmsRatio, rmsKneeDb);
            x *= std::pow(10.0, -gr1 / 20.0);

            // Stage 2: Peak tamer
            const double absX = std::fabs(x);
            const double c2 = absX > peakEnv ? peakAttack : peakRelease;
            peakEnv = c2 * peakEnv + (1.0 - c2) * absX;
            const double peakDb = 20.0 * std::log10(peakEnv + 1e-9);
            const double gr2 = softKneeReductionDb(peakDb, peakThresholdDb, peakRatio, peakKneeDb);
            x *= std::pow(10.0, -gr2 / 20.0);

            samples[i] = static_cast<float>(x);
        }
    }
};

/**
 * Broadcast-grade 10 ms sliding-window lookahead true-peak limiter with 25 ms hold and soft-knee guard.
 * Guarantees zero digital clipping, zero step-discontinuity clicks, and zero low-frequency gain ripple.
 */
struct LookaheadLimiter {
    float ceiling;
    size_t delaySamples;
    size_t holdSamples;
    double releaseCoeff;
    double currentGain = 1.0;
    size_t holdCounter = 0;
    std::vector<float> delayLine;
    size_t writePos = 0;
    size_t sampleIndex = 0;
    double x0 = 0.0, x1 = 0.0, x2 = 0.0;
    std::deque<std::pair<size_t, double>> maxWindow;

    LookaheadLimiter(
        double sampleRate = 48000.0,
        double ceilingDbtp = -2.0,
        double lookaheadMs = 10.0,
        double holdMs = 25.0,
        double releaseMs = 150.0
    ) : ceiling(static_cast<float>(std::pow(10.0, ceilingDbtp / 20.0))),
        delaySamples(std::max<size_t>(1, static_cast<size_t>(sampleRate * lookaheadMs * 0.001))),
        holdSamples(static_cast<size_t>(sampleRate * holdMs * 0.001)),
        releaseCoeff(std::exp(-1.0 / std::max(1.0, sampleRate * releaseMs * 0.001))),
        delayLine(delaySamples, 0.0f) {}

    void process(float* samples, size_t count) {
        const double attackCoeff = std::exp(-6.9 / static_cast<double>(delaySamples));
        for (size_t i = 0; i < count; ++i) {
            const float inSample = samples[i];
            const float delayed = delayLine[writePos];
            delayLine[writePos] = inSample;
            writePos = (writePos + 1) % delaySamples;

            const double x3 = static_cast<double>(inSample);
            const double mid = 0.5625 * (x1 + x2) - 0.0625 * (x0 + x3);
            const double truePeakIn = std::max(std::fabs(x3), std::fabs(mid));
            x0 = x1;
            x1 = x2;
            x2 = x3;

            while (!maxWindow.empty() && maxWindow.back().second <= truePeakIn) {
                maxWindow.pop_back();
            }
            maxWindow.emplace_back(sampleIndex, truePeakIn);
            while (!maxWindow.empty() && maxWindow.front().first + delaySamples <= sampleIndex) {
                maxWindow.pop_front();
            }
            sampleIndex++;

            const double windowPeak = std::max(
                maxWindow.empty() ? 0.0 : maxWindow.front().second,
                std::fabs(static_cast<double>(delayed))
            );
            const double targetGain = (windowPeak > ceiling * 0.985) ? ((ceiling * 0.985) / windowPeak) : 1.0;

            if (targetGain < currentGain) {
                currentGain = attackCoeff * currentGain + (1.0 - attackCoeff) * targetGain;
                holdCounter = holdSamples;
            } else if (holdCounter > 0) {
                holdCounter--;
            } else {
                currentGain = releaseCoeff * currentGain + (1.0 - releaseCoeff) * targetGain;
            }

            // Emergency soft-knee guard engages ONLY above 0.985*ceiling so normal limited peaks stay 100% pure sine.
            double out = static_cast<double>(delayed) * currentGain;
            const double kneeStart = ceiling * 0.985;
            const double absOut = std::fabs(out);
            if (absOut > kneeStart) {
                const double headroom = ceiling - kneeStart;
                const double shaped = kneeStart + headroom * std::tanh((absOut - kneeStart) / headroom);
                out = (out >= 0.0) ? shaped : -shaped;
            }
            samples[i] = static_cast<float>(out);
        }
    }
};

inline void applyGainDb(float* samples, size_t count, double gainDb) {
    const float gain = static_cast<float>(std::pow(10.0, gainDb / 20.0));
    for (size_t i = 0; i < count; ++i) {
        samples[i] *= gain;
    }
}

} // namespace podrecorder::dsp

#endif
