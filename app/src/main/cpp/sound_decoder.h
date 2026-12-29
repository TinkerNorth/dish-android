// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <memory>

#include "audio_resampler.h"
#include "playback_buffer.h"
#include "viewer_link.h"

struct OpusDecoder;
struct OpusMSDecoder;

namespace dish_screen {

struct OpusDecoderFree {
    void operator()(::OpusDecoder* decoder) const noexcept;
};

struct OpusMsDecoderFree {
    void operator()(::OpusMSDecoder* decoder) const noexcept;
};

// Turns the lane's sound packets into samples in the playback buffer: supports 2.0 stereo
// elementary Opus, 5.1 / 7.1 surround Opus Multistream (RFC 7845 Mapping Family 1), and optional
// PCM16, with adaptive PI fractional clock-drift resampling. One thread owns it, and it allocates
// nothing after it is made.
class SoundDecoder {
  public:
    explicit SoundDecoder(PlaybackBuffer& buffer);
    ~SoundDecoder();
    SoundDecoder(const SoundDecoder&) = delete;
    SoundDecoder& operator=(const SoundDecoder&) = delete;

    bool isReady() const noexcept;

    void take(const SoundPacket& packet) noexcept;

    // Playing stops here and may begin anywhere later, so the next packet follows nothing.
    void forget() noexcept;

    // Switches active channel layout (2, 6, or 8) in O(1) using pre-allocated OpusDecoderBank
    // instances with zero heap allocations and zero /proc/cpuinfo reads.
    void setChannels(size_t channels) noexcept;
    size_t channels() const noexcept { return channels_; }

    // The callback takes this many frames at a time, so the buffer is never shallower.
    void setLeastDepth(uint32_t frames) noexcept;

    uint64_t concealed() const noexcept { return concealed_; }
    uint64_t skipped() const noexcept { return skipped_; }
    double driftRatio() const noexcept { return resampler_.currentRatio(); }

  private:
    // Beyond this the sound is not patched up: it starts again after the hole.
    static constexpr uint32_t MOST_CONCEALED = 6;
    static constexpr uint32_t SPARE_FRAMES = SOUND_PACKET_FRAMES * 2;
    static constexpr uint32_t STEADY_PACKETS = 6000; // 30 s
    static constexpr uint32_t PAUSE_US = 20'000;
    static constexpr size_t MAX_RESAMPLED_FRAMES = SOUND_PACKET_FRAMES + 8;

    using Samples = std::array<int16_t, SOUND_PACKET_FRAMES * MAX_SOUND_CHANNELS>;
    using ResampledSamples = std::array<int16_t, MAX_RESAMPLED_FRAMES * MAX_SOUND_CHANNELS>;

    void decode(const uint8_t* packet, size_t len) noexcept;
    void decodePcm16(const uint8_t* packet, size_t len) noexcept;
    void startOver() noexcept;
    void add(Samples& samples) noexcept;
    void adapt(const SoundPacket& packet) noexcept;
    void setDepth(uint32_t frames) noexcept;

    PlaybackBuffer& buffer_;
    size_t channels_ = SOUND_CHANNELS;
    // Pre-allocated OpusDecoderBank (2.0, 5.1, 7.1) + fresh reset snapshots so live mid-stream
    // layout switches execute with 0 heap allocations and 0 /proc/cpuinfo reads on ARM.
    std::unique_ptr<::OpusDecoder, OpusDecoderFree> decoder20_;
    std::unique_ptr<::OpusDecoder, OpusDecoderFree> fresh20_;
    std::unique_ptr<::OpusMSDecoder, OpusMsDecoderFree> msDecoder51_;
    std::unique_ptr<::OpusMSDecoder, OpusMsDecoderFree> msFresh51_;
    size_t msStateBytes51_ = 0;
    std::unique_ptr<::OpusMSDecoder, OpusMsDecoderFree> msDecoder71_;
    std::unique_ptr<::OpusMSDecoder, OpusMsDecoderFree> msFresh71_;
    size_t msStateBytes71_ = 0;
    DriftResampler resampler_;
    Samples samples_{};
    ResampledSamples resampled_{};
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
