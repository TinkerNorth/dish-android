// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// How a PC orders frames for a viewer that may be behind, sentence by sentence from the contract
// ("A viewer that is behind", "A decoder that is starting", "No reports, no frames" and "Quiet and
// silence"). It is given the time.

#pragma once

#include <algorithm>
#include <cstdint>
#include <deque>
#include <numeric>

#include "screen_sender.h"

namespace screen_pace {

inline constexpr uint64_t SECOND = 1'000'000;

class Pace {
  public:
    explicit Pace(const uint64_t streamIntervalUs)
        : stream_(streamIntervalUs), apart_(static_cast<double>(streamIntervalUs)) {}

    void onReport(const screen_sender::ReadReport& report, const uint64_t nowUs) {
        lastReport_ = nowUs;
        forgetOldDecodes(nowUs);
        if (report.ackFrame > acked_) {
            acked_ = report.ackFrame;
            if (hasMoved_ && movedBehind_) decodes_.push_back({nowUs, nowUs - movedAt_});
            if (decodes_.size() > 4) decodes_.pop_front();
            hasMoved_ = true;
            movedAt_ = nowUs;
            movedBehind_ = report.behind;
        }
        if (report.behind == behind_) return;
        behind_ = report.behind;
        if (behind_) {
            turnedBehind(nowUs);
        } else {
            turnedOff(nowUs);
        }
    }

    // Whether a frame may be ordered now.
    bool mayOrder(const uint64_t nowUs) {
        forgetOldDecodes(nowUs);
        tryTheStreamsRate(nowUs);
        const bool hears = nowUs - lastReport_ <= SECOND / 4;
        const uint64_t since = nowUs - ordered_;
        if (isStarting() && startOrders_ >= FRAMES_AT_A_START && since < APART_AT_A_START) {
            return false;
        }
        return hears && !behind_ && (!hasOrdered_ || since >= apartUs());
    }
    // `startsADecoder`: the stream's first frame, or a KEYFRAME that answers NEED_KEYFRAME.
    void onOrder(const uint32_t frame, const bool startsADecoder, const uint64_t nowUs) {
        if (startsADecoder) {
            startFrame_ = frame;
            startOrders_ = 0;
        }
        ++startOrders_;
        ordered_ = nowUs;
        hasOrdered_ = true;
    }

    // Whether a still picture is sent once more: until a report says the last change has left the
    // decoder, and 16 times at most.
    static bool repeatsAStillPicture(const uint32_t lastChange, const uint32_t acked,
                                     const int repeats) {
        return acked < lastChange && repeats < 16;
    }

    void proven(const uint64_t nowUs) { lastReport_ = nowUs; }
    bool isBehind() const { return behind_; }
    uint32_t acked() const { return acked_; }
    uint64_t apartUs() const { return static_cast<uint64_t>(apart_); }
    uint64_t waitUs() const { return wait_; }

  private:
    static constexpr uint32_t FRAMES_AT_A_START = 8;
    static constexpr uint64_t APART_AT_A_START = SECOND / 20;
    static constexpr uint64_t KEPT_AFTER = 5 * SECOND;

    struct Decode {
        uint64_t at;
        uint64_t took;
    };

    bool isSlowed() const { return apart_ > static_cast<double>(stream_); }
    bool isStarting() const { return acked_ < startFrame_; }

    void forgetOldDecodes(const uint64_t nowUs) {
        while (!decodes_.empty() && nowUs - decodes_.front().at > 2 * SECOND) decodes_.pop_front();
    }

    void turnedBehind(const uint64_t nowUs) {
        if (hasTried_) {
            const bool isTooSoon = nowUs - triedAt_ < KEPT_AFTER;
            wait_ = isTooSoon ? std::min(wait_ * 2, 32 * SECOND) : SECOND;
        }
        hasTried_ = false;
    }

    void turnedOff(const uint64_t nowUs) {
        if (!decodes_.empty()) {
            const uint64_t sum =
                std::accumulate(decodes_.begin(), decodes_.end(), uint64_t{0},
                                [](const uint64_t s, const Decode& d) { return s + d.took; });
            const double mean = static_cast<double>(sum) / static_cast<double>(decodes_.size());
            apart_ = std::max(mean * 1.1, static_cast<double>(stream_));
        }
        tryAt_ = nowUs + wait_;
    }

    void tryTheStreamsRate(const uint64_t nowUs) {
        if (behind_ || !isSlowed() || nowUs < tryAt_) return;
        apart_ = static_cast<double>(stream_);
        hasTried_ = true;
        triedAt_ = nowUs;
    }

    uint64_t stream_;
    double apart_;
    uint64_t wait_ = SECOND;
    uint64_t tryAt_ = 0;
    bool hasTried_ = false;
    uint64_t triedAt_ = 0;
    uint32_t startFrame_ = 0;
    uint32_t startOrders_ = 0;
    uint64_t ordered_ = 0;
    bool hasOrdered_ = false;
    uint64_t lastReport_ = 0;
    uint32_t acked_ = 0;
    bool behind_ = false;
    bool hasMoved_ = false;
    bool movedBehind_ = false;
    uint64_t movedAt_ = 0;
    std::deque<Decode> decodes_;
};

} // namespace screen_pace
