// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "sound_decoder.h"

#include <algorithm>
#include <cstring>

#include <opus.h>

namespace dish_screen {

namespace {

constexpr size_t JOIN_FRAMES = 48; // 1 ms

// Null when there is no memory for one.
::OpusDecoder* makeOpusDecoder() noexcept {
    int error = OPUS_OK;
    return opus_decoder_create(static_cast<opus_int32>(SOUND_RATE_HZ),
                               static_cast<int>(SOUND_CHANNELS), &error);
}

} // namespace

void OpusDecoderFree::operator()(::OpusDecoder* decoder) const noexcept {
    opus_decoder_destroy(decoder);
}

SoundDecoder::SoundDecoder(PlaybackBuffer& buffer)
    : buffer_(buffer), decoder_(makeOpusDecoder()), fresh_(makeOpusDecoder()) {}

SoundDecoder::~SoundDecoder() = default;

void SoundDecoder::take(const SoundPacket& packet) noexcept {
    if (next_ != 0 && packet.seq != next_ && !isNewer32(packet.seq, next_)) return;
    // A device may take more at once than it said, and never plays from a buffer shallower than
    // that.
    const uint32_t asked = buffer_.mostAskedFrames() + SOUND_PACKET_FRAMES;
    if (asked > leastDepth_) setLeastDepth(asked);
    adapt(packet);
    const uint32_t missing = next_ == 0 ? 0 : packet.seq - next_;
    const uint8_t* primary = packet.bytes.data();
    if (missing > MOST_CONCEALED) {
        startOver();
    } else if (missing != 0) {
        const uint32_t copied = packet.previousBytes != 0 ? 1 : 0;
        for (uint32_t i = copied; i < missing; ++i) {
            decode(nullptr, 0);
            ++concealed_;
        }
        if (copied != 0) decode(primary + packet.primaryBytes, packet.previousBytes);
    }
    decode(primary, packet.primaryBytes);
    next_ = packet.seq + 1;
}

void SoundDecoder::forget() noexcept {
    next_ = 0;
    hasSkipped_ = false;
    dryBefore_ = buffer_.timesDry();
    startOver();
}

// A copy of an Opus decoder is a decoder: its state is one piece that points at nothing in itself.
void SoundDecoder::startOver() noexcept {
    std::memcpy(decoder_.get(), fresh_.get(),
                static_cast<size_t>(opus_decoder_get_size(static_cast<int>(SOUND_CHANNELS))));
}

// No bytes means a packet that never came: the decoder carries the sound on by itself.
void SoundDecoder::decode(const uint8_t* packet, const size_t len) noexcept {
    const int frames = opus_decode(decoder_.get(), packet, static_cast<opus_int32>(len),
                                   samples_.data(), static_cast<int>(SOUND_PACKET_FRAMES), 0);
    if (frames == static_cast<int>(SOUND_PACKET_FRAMES)) add(samples_);
}

// More waiting than wanted, as after a burst or when the PC's clock runs ahead, is delay for
// nothing: a packet is left out, and the next one played fades in over what it left out.
void SoundDecoder::add(Samples& samples) noexcept {
    if (buffer_.waitingFrames() >= depth_ + SPARE_FRAMES) {
        if (!hasSkipped_) skippedSamples_ = samples;
        hasSkipped_ = true;
        ++skipped_;
        return;
    }
    if (hasSkipped_) {
        hasSkipped_ = false;
        for (size_t i = 0; i < JOIN_FRAMES * SOUND_CHANNELS; ++i) {
            const auto in = static_cast<int32_t>(i / SOUND_CHANNELS);
            const auto whole = static_cast<int32_t>(JOIN_FRAMES);
            const int32_t mixed = samples[i] * in + skippedSamples_[i] * (whole - in);
            samples[i] = static_cast<int16_t>(mixed / whole);
        }
    }
    buffer_.add(samples.data(), SOUND_PACKET_FRAMES);
}

// Running dry while the PC kept sending means packets come too unevenly for the depth; running dry
// because it paused means nothing.
void SoundDecoder::adapt(const SoundPacket& packet) noexcept {
    const uint32_t dry = buffer_.timesDry();
    const bool ranDry = dry != dryBefore_;
    const bool paused = next_ == 0 || packet.sendTimeUs - lastSendUs_ >= PAUSE_US;
    dryBefore_ = dry;
    lastSendUs_ = packet.sendTimeUs;
    if (ranDry && !paused) {
        steady_ = 0;
        setDepth(depth_ + SOUND_PACKET_FRAMES);
        return;
    }
    if (++steady_ < STEADY_PACKETS) return;
    steady_ = 0;
    setDepth(depth_ - SOUND_PACKET_FRAMES);
}

void SoundDecoder::setDepth(const uint32_t frames) noexcept {
    depth_ =
        std::clamp(frames, leastDepth_, std::max(leastDepth_, PlaybackBuffer::MAX_DEPTH_FRAMES));
    buffer_.want(depth_);
}

void SoundDecoder::setLeastDepth(const uint32_t frames) noexcept {
    leastDepth_ = std::max(frames, PlaybackBuffer::MIN_DEPTH_FRAMES);
    setDepth(std::max(depth_, leastDepth_));
}

} // namespace dish_screen
