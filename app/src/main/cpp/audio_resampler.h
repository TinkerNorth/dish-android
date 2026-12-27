// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstddef>
#include <cstdint>

namespace dish_screen {

inline constexpr size_t MAX_SOUND_CHANNELS = 8;

// Lock-free, zero-allocation PI-controlled 4-tap Hermite/cubic fractional resampler for adaptive
// audio clock-drift compensation (D-101 L-4). Holds playback buffer depth tightly centered at the
// target cushion (ratio clamped to [0.995, 1.005]) without hard 5 ms packet drops or re-priming
// silences. Retains a 2-sample lookahead tail across packets so 4-tap cubic interpolation never
// introduces a zero-order-hold slope discontinuity at 200 Hz packet edges. Supports 2 (stereo),
// 6 (5.1), and 8 (7.1) interleaved int16 PCM channels.
class DriftResampler {
  public:
    static constexpr double MIN_RATIO = 0.995;
    static constexpr double MAX_RATIO = 1.005;
    static constexpr double KP = 1.2e-5;
    static constexpr double KI = 4.0e-8;
    static constexpr double MAX_INTEGRAL = 60'000.0;

    explicit DriftResampler(const size_t channels = 2) noexcept
        : channels_(clampChannels(channels)) {
        reset();
    }

    void setChannels(const size_t channels) noexcept {
        channels_ = clampChannels(channels);
        reset();
    }

    size_t channels() const noexcept { return channels_; }

    void reset() noexcept {
        history_.fill(0);
        hasHistory_ = false;
        hasLookahead_ = false;
        phase_ = 0.0;
        integral_ = 0.0;
        ratio_ = 1.0;
    }

    double currentRatio() const noexcept { return ratio_; }

    // Updates the PI controller from the current waiting frame depth and target depth.
    // Positive error (buffer fuller than target) increases ratio > 1.0 (consumes input slightly
    // faster -> fewer output frames); negative error decreases ratio < 1.0 (more output frames).
    void updateServo(const double waitingFrames, const double targetFrames) noexcept {
        const double err = waitingFrames - targetFrames;
        integral_ = std::clamp(integral_ + err, -MAX_INTEGRAL, MAX_INTEGRAL);
        const double raw = 1.0 + KP * err + KI * integral_;
        ratio_ = std::clamp(raw, MIN_RATIO, MAX_RATIO);
    }

    // Resamples `inFrames` interleaved frames into `out` (capacity `maxOutFrames * channels_`).
    // Returns number of output frames written. When ratio is effectively 1.0 and no lookahead tail
    // is pending, copies input verbatim with zero rounding error.
    size_t process(const int16_t* in, const size_t inFrames, int16_t* out,
                   const size_t maxOutFrames) noexcept {
        if (inFrames == 0 || maxOutFrames == 0) return 0;
        const size_t ch = channels_;
        if (!hasHistory_) {
            for (size_t k = 0; k < HISTORY_FRAMES; ++k) {
                for (size_t c = 0; c < ch; ++c) history_[k * MAX_SOUND_CHANNELS + c] = in[c];
            }
            hasHistory_ = true;
        }
        // Fast exact passthrough when rate is unity, phase is zero, and no lookahead is buffered.
        if (!hasLookahead_ && std::abs(ratio_ - 1.0) < 1e-6 && std::abs(phase_) < 1e-6 &&
            inFrames <= maxOutFrames) {
            for (size_t i = 0; i < inFrames * ch; ++i) out[i] = in[i];
            saveTail(in, inFrames);
            return inFrames;
        }

        // Virtual stream spans [-HISTORY_FRAMES .. inFrames) where [-LOOKAHEAD_FRAMES .. 0) holds
        // the 2 lookahead frames retained from the previous packet so idx+1 and idx+2 are always
        // real samples up to `inFrames - LOOKAHEAD_FRAMES`.
        const double startPhase =
            hasLookahead_ ? (phase_ - static_cast<double>(LOOKAHEAD_FRAMES)) : phase_;
        const auto stopLimit =
            inFrames > LOOKAHEAD_FRAMES ? static_cast<double>(inFrames - LOOKAHEAD_FRAMES) : 0.0;
        double p = startPhase;
        size_t outCount = 0;
        while (p < stopLimit && outCount < maxOutFrames) {
            const auto idx = static_cast<int64_t>(std::floor(p));
            const double frac = p - static_cast<double>(idx);
            for (size_t c = 0; c < ch; ++c) {
                const double y0 = sampleAt(in, inFrames, idx - 1, c);
                const double y1 = sampleAt(in, inFrames, idx, c);
                const double y2 = sampleAt(in, inFrames, idx + 1, c);
                const double y3 = sampleAt(in, inFrames, idx + 2, c);
                out[outCount * ch + c] = clampPcm16(hermite4(y0, y1, y2, y3, frac));
            }
            ++outCount;
            p += ratio_;
        }
        phase_ = p - stopLimit;
        if (phase_ < 0.0) phase_ = 0.0;
        hasLookahead_ = inFrames >= LOOKAHEAD_FRAMES;
        saveTail(in, inFrames);
        return outCount;
    }

  private:
    static constexpr size_t LOOKAHEAD_FRAMES = 2;
    static constexpr size_t HISTORY_FRAMES = 4;

    static constexpr size_t clampChannels(const size_t ch) noexcept {
        return ch == 6 || ch == 8 ? ch : 2;
    }

    static double hermite4(const double y0, const double y1, const double y2, const double y3,
                           const double t) noexcept {
        const double c0 = y1;
        const double c1 = 0.5 * (y2 - y0);
        const double c2 = y0 - 2.5 * y1 + 2.0 * y2 - 0.5 * y3;
        const double c3 = 0.5 * (y3 - y0) + 1.5 * (y1 - y2);
        return ((c3 * t + c2) * t + c1) * t + c0;
    }

    static int16_t clampPcm16(const double v) noexcept {
        const double rounded = std::round(v);
        if (rounded >= 32767.0) return INT16_MAX;
        if (rounded <= -32768.0) return INT16_MIN;
        return static_cast<int16_t>(rounded);
    }

    double sampleAt(const int16_t* in, const size_t inFrames, const int64_t frameIdx,
                    const size_t ch) const noexcept {
        if (frameIdx < 0) {
            const int64_t hIdx = static_cast<int64_t>(HISTORY_FRAMES) + frameIdx;
            const size_t clamped =
                hIdx < 0 ? 0 : static_cast<size_t>(std::min<int64_t>(hIdx, HISTORY_FRAMES - 1));
            return static_cast<double>(history_[clamped * MAX_SOUND_CHANNELS + ch]);
        }
        const auto clamped =
            static_cast<size_t>(std::min<int64_t>(frameIdx, static_cast<int64_t>(inFrames - 1)));
        return static_cast<double>(in[clamped * channels_ + ch]);
    }

    void saveTail(const int16_t* in, const size_t inFrames) noexcept {
        const size_t ch = channels_;
        if (inFrames >= HISTORY_FRAMES) {
            for (size_t k = 0; k < HISTORY_FRAMES; ++k) {
                const size_t srcFrame = inFrames - HISTORY_FRAMES + k;
                for (size_t c = 0; c < ch; ++c) {
                    history_[k * MAX_SOUND_CHANNELS + c] = in[srcFrame * ch + c];
                }
            }
            return;
        }
        // Shift existing history left by `inFrames` and append the short packet at the tail.
        const size_t keep = HISTORY_FRAMES - inFrames;
        for (size_t k = 0; k < keep; ++k) {
            for (size_t c = 0; c < ch; ++c) {
                history_[k * MAX_SOUND_CHANNELS + c] =
                    history_[(k + inFrames) * MAX_SOUND_CHANNELS + c];
            }
        }
        for (size_t k = 0; k < inFrames; ++k) {
            for (size_t c = 0; c < ch; ++c) {
                history_[(keep + k) * MAX_SOUND_CHANNELS + c] = in[k * ch + c];
            }
        }
    }

    size_t channels_ = 2;
    std::array<int16_t, HISTORY_FRAMES * MAX_SOUND_CHANNELS> history_{};
    bool hasHistory_ = false;
    bool hasLookahead_ = false;
    double phase_ = 0.0;
    double integral_ = 0.0;
    double ratio_ = 1.0;
};

// In-place Vorbis/Opus Mapping Family 1 -> Android/MPEG surround channel layout remapping.
// 5.1 Vorbis: [FL, FC, FR, RL, RR, LFE] -> Android/MPEG: [FL, FR, FC, LFE, RL, RR]
// 7.1 Vorbis: [FL, FC, FR, SL, SR, RL, RR, LFE] -> Android/MPEG: [FL, FR, FC, LFE, RL, RR, SL, SR]
inline void remapVorbisSurroundToAndroid(int16_t* pcm, const size_t frames,
                                         const size_t channels) noexcept {
    if (channels == 6) {
        for (size_t i = 0; i < frames; ++i) {
            int16_t* const f = pcm + i * 6;
            const int16_t fl = f[0];
            const int16_t fc = f[1];
            const int16_t fr = f[2];
            const int16_t rl = f[3];
            const int16_t rr = f[4];
            const int16_t lfe = f[5];
            f[0] = fl;
            f[1] = fr;
            f[2] = fc;
            f[3] = lfe;
            f[4] = rl;
            f[5] = rr;
        }
    } else if (channels == 8) {
        for (size_t i = 0; i < frames; ++i) {
            int16_t* const f = pcm + i * 8;
            const int16_t fl = f[0];
            const int16_t fc = f[1];
            const int16_t fr = f[2];
            const int16_t sl = f[3];
            const int16_t sr = f[4];
            const int16_t rl = f[5];
            const int16_t rr = f[6];
            const int16_t lfe = f[7];
            f[0] = fl;
            f[1] = fr;
            f[2] = fc;
            f[3] = lfe;
            f[4] = rl;
            f[5] = rr;
            f[6] = sl;
            f[7] = sr;
        }
    }
}

} // namespace dish_screen
