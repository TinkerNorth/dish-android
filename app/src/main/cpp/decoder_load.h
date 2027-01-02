// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <algorithm>
#include <array>
#include <cstddef>
#include <cstdint>

#include "screen_wire.h"

namespace dish_screen {

// How much a decoder holds, and so whether it keeps up with the stream, by the contract's rules
// ("A viewer that is behind is sent fewer frames"). Frames wait when the decoder holds more of them
// than it holds when it keeps up. What that is nobody says, so it is learnt: the smallest number
// seen just after a picture left. It is told what happened and when, and never asks for the time.
class DecoderLoad {
  public:
    static constexpr uint64_t NEVER = UINT64_MAX;
    static constexpr uint32_t WAITING_AT_A_PICTURE = 2;
    static constexpr uint32_t WAITING_AT_ANY_TIME = 4;
    static constexpr uint64_t LONGEST_BEHIND_US = 100'000;
    static constexpr uint64_t STOPPED_AFTER_US = 2'000'000;
    static constexpr uint64_t DECODE_SAMPLE_LIVE_US = 2'000'000;
    // The most a decoder is taken to hold by its nature when its first picture leaves. Frames also
    // pile up behind a slow first picture, and those wait.
    static constexpr uint32_t MOST_HELD_AT_FIRST = 3;

    // A decoder has just been made: it holds nothing and nothing is known of it.
    void startOver() noexcept { *this = DecoderLoad{}; }

    void given(const uint32_t frame, const uint64_t nowUs) noexcept {
        if (count_ == MOST_FOLLOWED) forgetOldest();
        frames_[(first_ + count_) % MOST_FOLLOWED] = frame;
        ++count_;
        if (givenAtUs_ == NEVER) givenAtUs_ = nowUs;
        lastGivenUs_ = nowUs;
        givenSinceTaught_ = true;
    }

    // The picture of this frame left the decoder, and with it every frame before it: one the
    // decoder swallowed is not waited for.
    void left(const uint32_t frame) noexcept {
        size_t at = 0;
        while (at < count_ && frames_[(first_ + at) % MOST_FOLLOWED] != frame) ++at;
        const size_t gone = at == count_ ? std::min<size_t>(count_, 1) : at + 1;
        for (size_t i = 0; i < gone; ++i) forgetOldest();
        ++leftCount_;
    }

    // Judges once everything that happened has been told. `atTheDoor` is how many more frames
    // could be decoded and have not been given yet.
    void judge(const size_t atTheDoor, const uint64_t nowUs) noexcept {
        const bool wasWaitingAtDoor = waitingAtDoor_;
        waitingAtDoor_ = atTheDoor > 0;
        const auto held = static_cast<uint32_t>(count_ + atTheDoor);
        if (leftCount_ > 0) {
            const uint32_t picturesLeft = leftCount_;
            leftCount_ = 0;
            if (hasPrevLeft_ && prevWaiting_ >= 1 && nowUs >= prevLeftUs_) {
                recordDecodeSample(nowUs, (nowUs - prevLeftUs_) / picturesLeft);
            }
            learnFrom(held, nowUs);
            const uint32_t waiting = held - keepsUpWith_;
            prevLeftUs_ = nowUs;
            prevWaiting_ = waiting;
            hasPrevLeft_ = true;
            givenAtUs_ = atTheDoor == 0 ? NEVER : nowUs;
            behindSinceUs_ = nowUs;
            behind_ = waiting >= WAITING_AT_A_PICTURE;
            return;
        }
        if (givenAtUs_ == NEVER && atTheDoor != 0) givenAtUs_ = nowUs;
        if (!behind_ && returnsPictures_ && held >= keepsUpWith_ + WAITING_AT_ANY_TIME) {
            behind_ = true;
            behindSinceUs_ = nowUs;
        }
        // A decoder whose input queue is already full (atTheDoor > 0) is not holding frames back
        // waiting for one more to spur output; teaching keepsUpWith_ while frames sit unfed at the
        // door releases the host to overflow FrameStore's slots during a long software-decode
        // stall.
        if (behind_ && wasWaitingAtDoor && atTheDoor == 0) behindSinceUs_ = nowUs;
        if (behind_ && atTheDoor == 0 && nowUs - behindSinceUs_ >= LONGEST_BEHIND_US) teach(held);
    }

    // Mean time one picture takes in units of 10 us, over the last four samples within 2 s; 0 when
    // none, saturated at 65,535.
    uint16_t decode10us(const uint64_t nowUs) const noexcept {
        uint64_t sum = 0;
        uint64_t count = 0;
        for (const DecodeSample& sample : decodeSamples_) {
            if (!isLiveSample(sample, nowUs)) continue;
            sum += sample.tookUs;
            ++count;
        }
        if (count == 0) return 0;
        const uint64_t meanUs = sum / count;
        return saturate16((meanUs + 5U) / 10U);
    }

    // When the oldest live decode sample next expires, or NEVER when none is live.
    uint64_t decodeExpiryUs(const uint64_t nowUs) const noexcept {
        uint64_t earliest = NEVER;
        for (const DecodeSample& sample : decodeSamples_) {
            if (!isLiveSample(sample, nowUs)) continue;
            const uint64_t expiry = sample.atUs + DECODE_SAMPLE_LIVE_US + 1U;
            earliest = std::min(earliest, expiry);
        }
        return earliest;
    }

    bool isBehind() const noexcept { return behind_; }
    // How many frames waiting in the ready queue mean the decoder is already behind by the
    // WAITING_AT_ANY_TIME rule, without waiting for the picture thread to wake up. SIZE_MAX while
    // starting or already behind.
    size_t behindAtReady() const noexcept {
        if (!returnsPictures_ || behind_) return SIZE_MAX;
        const size_t limit = static_cast<size_t>(keepsUpWith_) + WAITING_AT_ANY_TIME;
        return limit > count_ ? limit - count_ : 1;
    }
    // Whether this decoder has returned a picture at all.
    bool returnsPictures() const noexcept { return returnsPictures_; }
    // Frames went in and no picture has come out since, for longer than any decoder takes.
    bool hasStopped(const uint64_t nowUs) const noexcept {
        return givenAtUs_ != NEVER && nowUs - givenAtUs_ >= STOPPED_AFTER_US;
    }
    // When judge or hasStopped next has something new to say if nothing happens until then.
    uint64_t nextUs() const noexcept {
        const uint64_t stopped = givenAtUs_ == NEVER ? NEVER : givenAtUs_ + STOPPED_AFTER_US;
        return (behind_ && !waitingAtDoor_) ? std::min(stopped, behindSinceUs_ + LONGEST_BEHIND_US)
                                            : stopped;
    }

  private:
    // More than any decoder holds.
    static constexpr size_t MOST_FOLLOWED = 128;
    static constexpr size_t DECODE_SAMPLES = 4;
    // Caps any single sample well above 655,350 us so summing four can never overflow uint64_t.
    static constexpr uint64_t MAX_SAMPLE_US = 1'000'000'000;

    struct DecodeSample {
        uint64_t atUs = 0;
        uint64_t tookUs = 0;
        bool valid = false;
    };

    static bool isLiveSample(const DecodeSample& sample, const uint64_t nowUs) noexcept {
        return sample.valid && nowUs >= sample.atUs && nowUs - sample.atUs <= DECODE_SAMPLE_LIVE_US;
    }

    void recordDecodeSample(const uint64_t nowUs, const uint64_t tookUs) noexcept {
        decodeSamples_[nextDecodeSample_] =
            DecodeSample{nowUs, std::min(tookUs, MAX_SAMPLE_US), true};
        nextDecodeSample_ = (nextDecodeSample_ + 1) % DECODE_SAMPLES;
    }

    void forgetOldest() noexcept {
        first_ = (first_ + 1) % MOST_FOLLOWED;
        --count_;
    }

    void learnFrom(const uint32_t held, const uint64_t nowUs) noexcept {
        if (!returnsPictures_) {
            returnsPictures_ = true;
            keepsUpWith_ = std::min(held, MOST_HELD_AT_FIRST);
            return;
        }
        // A decoder that holds pictures back returns one when it is given a frame. This one
        // returned one with nothing new to spur it: it is slow, and what was learnt before still
        // stands.
        const bool isSpurred = givenSinceTaught_ && nowUs - lastGivenUs_ < LONGEST_BEHIND_US;
        if (isTaught_ && !isSpurred) keepsUpWith_ = beforeTaught_;
        keepsUpWith_ = std::min(keepsUpWith_, held);
        isTaught_ = isTaught_ && keepsUpWith_ > beforeTaught_;
    }

    // Nothing has left for so long that what it holds is taken for what it holds by its nature.
    void teach(const uint32_t held) noexcept {
        if (!isTaught_) beforeTaught_ = keepsUpWith_;
        keepsUpWith_ = held;
        isTaught_ = true;
        givenSinceTaught_ = false;
        behind_ = false;
    }

    std::array<uint32_t, MOST_FOLLOWED> frames_{};
    size_t first_ = 0;
    size_t count_ = 0;
    uint32_t keepsUpWith_ = 0;
    uint32_t beforeTaught_ = 0;
    // The first frame given since the last picture left.
    uint64_t givenAtUs_ = NEVER;
    uint64_t lastGivenUs_ = 0;
    uint64_t behindSinceUs_ = 0;
    uint64_t prevLeftUs_ = 0;
    uint32_t prevWaiting_ = 0;
    uint32_t leftCount_ = 0;
    bool returnsPictures_ = false;
    bool hasPrevLeft_ = false;
    bool behind_ = false;
    bool waitingAtDoor_ = false;
    bool isTaught_ = false;
    bool givenSinceTaught_ = false;
    std::array<DecodeSample, DECODE_SAMPLES> decodeSamples_{};
    size_t nextDecodeSample_ = 0;
};

} // namespace dish_screen
