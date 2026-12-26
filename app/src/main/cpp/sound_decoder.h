// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <memory>

#include "playback_buffer.h"
#include "viewer_link.h"

struct OpusDecoder;

namespace dish_screen {

struct OpusDecoderFree {
    void operator()(::OpusDecoder* decoder) const noexcept;
};

// Turns the lane's sound packets into samples in the playback buffer: the copy a packet carries
// stands in for the one before it, a jump in the numbers is concealed, a pause is only a pause. It
// also keeps the buffer as shallow as the network allows. One thread owns it, and it allocates
// nothing after it is made.
class SoundDecoder {
  public:
    explicit SoundDecoder(PlaybackBuffer& buffer);
    ~SoundDecoder();
    SoundDecoder(const SoundDecoder&) = delete;
    SoundDecoder& operator=(const SoundDecoder&) = delete;

    bool isReady() const noexcept { return decoder_ != nullptr && fresh_ != nullptr; }

    void take(const SoundPacket& packet) noexcept;

    // Playing stops here and may begin anywhere later, so the next packet follows nothing.
    void forget() noexcept;

    // The callback takes this many frames at a time, so the buffer is never shallower.
    void setLeastDepth(uint32_t frames) noexcept;

    uint64_t concealed() const noexcept { return concealed_; }
    uint64_t skipped() const noexcept { return skipped_; }

  private:
    // Beyond this the sound is not patched up: it starts again after the hole.
    static constexpr uint32_t MOST_CONCEALED = 6;
    static constexpr uint32_t SPARE_FRAMES = SOUND_PACKET_FRAMES * 2;
    static constexpr uint32_t STEADY_PACKETS = 6000; // 30 s
    static constexpr uint32_t PAUSE_US = 20'000;

    using Samples = std::array<int16_t, SOUND_PACKET_FRAMES * SOUND_CHANNELS>;

    void decode(const uint8_t* packet, size_t len) noexcept;
    void startOver() noexcept;
    void add(Samples& samples) noexcept;
    void adapt(const SoundPacket& packet) noexcept;
    void setDepth(uint32_t frames) noexcept;

    PlaybackBuffer& buffer_;
    std::unique_ptr<::OpusDecoder, OpusDecoderFree> decoder_;
    // The decoder as it was made. Opus's own reset reads /proc/cpuinfo on ARM, which takes from the
    // heap and may wait.
    std::unique_ptr<::OpusDecoder, OpusDecoderFree> fresh_;
    Samples samples_{};
    // The packet left out last, whose beginning leads into the next one played.
    Samples skippedSamples_{};
    bool hasSkipped_ = false;

    uint32_t next_ = 0;
    uint32_t lastSendUs_ = 0;
    uint32_t dryBefore_ = 0;
    uint32_t steady_ = 0;
    uint32_t depth_ = PlaybackBuffer::MIN_DEPTH_FRAMES;
    uint32_t leastDepth_ = PlaybackBuffer::MIN_DEPTH_FRAMES;
    uint64_t concealed_ = 0;
    uint64_t skipped_ = 0;
};

} // namespace dish_screen
