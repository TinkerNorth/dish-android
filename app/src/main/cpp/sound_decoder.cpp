// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "sound_decoder.h"

#include <algorithm>
#include <cstring>

#include <opus.h>
#include <opus_multistream.h>

namespace dish_screen {

namespace {

constexpr size_t JOIN_FRAMES = 48; // 1 ms

// RFC 7845 Mapping Family 1 channel mappings for 5.1 (6 ch) and 7.1 (8 ch) surround.
constexpr std::array<unsigned char, 6> MAP_51 = {0, 4, 1, 2, 3, 5};
constexpr std::array<unsigned char, 8> MAP_71 = {0, 6, 1, 2, 3, 4, 5, 7};

// Null when there is no memory for one.
::OpusDecoder* makeOpusDecoder() noexcept {
    int error = OPUS_OK;
    return opus_decoder_create(static_cast<opus_int32>(SOUND_RATE_HZ),
                               static_cast<int>(SOUND_CHANNELS), &error);
}

::OpusMSDecoder* makeOpusMsDecoder(const size_t channels, size_t& stateBytes) noexcept {
    int error = OPUS_OK;
    const int streams = channels == 8 ? 5 : 4;
    const int coupled = channels == 8 ? 3 : 2;
    const unsigned char* mapping = channels == 8 ? MAP_71.data() : MAP_51.data();
    stateBytes = static_cast<size_t>(opus_multistream_decoder_get_size(streams, coupled));
    return opus_multistream_decoder_create(static_cast<opus_int32>(SOUND_RATE_HZ),
                                           static_cast<int>(channels), streams, coupled, mapping,
                                           &error);
}

} // namespace

void OpusDecoderFree::operator()(::OpusDecoder* decoder) const noexcept {
    opus_decoder_destroy(decoder);
}

void OpusMsDecoderFree::operator()(::OpusMSDecoder* decoder) const noexcept {
    opus_multistream_decoder_destroy(decoder);
}

SoundDecoder::SoundDecoder(PlaybackBuffer& buffer)
    : buffer_(buffer), channels_(buffer.channels()), resampler_(buffer.channels()) {
    // Pre-allocate all three decoder+fresh banks (2.0, 5.1, 7.1) on the cold open path so live
    // mid-stream channel switches allocate zero bytes on ThreadRole::SoundDecode.
    decoder20_.reset(makeOpusDecoder());
    fresh20_.reset(makeOpusDecoder());
    size_t bytes51 = 0;
    msDecoder51_.reset(makeOpusMsDecoder(6, bytes51));
    msFresh51_.reset(makeOpusMsDecoder(6, msStateBytes51_));
    size_t bytes71 = 0;
    msDecoder71_.reset(makeOpusMsDecoder(8, bytes71));
    msFresh71_.reset(makeOpusMsDecoder(8, msStateBytes71_));
}

SoundDecoder::~SoundDecoder() = default;

bool SoundDecoder::isReady() const noexcept {
    return decoder20_ != nullptr && fresh20_ != nullptr && msDecoder51_ != nullptr &&
           msFresh51_ != nullptr && msDecoder71_ != nullptr && msFresh71_ != nullptr;
}

void SoundDecoder::setChannels(const size_t channels) noexcept {
    channels_ = channels == 6 || channels == 8 ? channels : SOUND_CHANNELS;
    resampler_.setChannels(channels_);
    forget();
}

void SoundDecoder::take(const SoundPacket& packet) noexcept {
    if (next_ != 0 && packet.seq != next_ && !isNewer32(packet.seq, next_)) return;
    // A device may take more at once than it said, and never plays from a buffer shallower than
    // that.
    const uint32_t asked = buffer_.mostAskedFrames() + SOUND_PACKET_FRAMES;
    if (asked > leastDepth_) setLeastDepth(asked);
    adapt(packet);
    if (packet.pcm16) {
        decodePcm16(packet.bytes.data(), packet.primaryBytes);
        next_ = packet.seq + 1;
        return;
    }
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
    resampler_.reset();
    startOver();
}

// A copy of an Opus decoder is a decoder: its state is one piece that points at nothing in itself.
void SoundDecoder::startOver() noexcept {
    if (channels_ == 8) {
        if (msDecoder71_ && msFresh71_ && msStateBytes71_ > 0) {
            std::memcpy(msDecoder71_.get(), msFresh71_.get(), msStateBytes71_);
        }
        return;
    }
    if (channels_ == 6) {
        if (msDecoder51_ && msFresh51_ && msStateBytes51_ > 0) {
            std::memcpy(msDecoder51_.get(), msFresh51_.get(), msStateBytes51_);
        }
        return;
    }
    if (decoder20_ && fresh20_) {
        std::memcpy(decoder20_.get(), fresh20_.get(),
                    static_cast<size_t>(opus_decoder_get_size(static_cast<int>(SOUND_CHANNELS))));
    }
}

// No bytes means a packet that never came: the decoder carries the sound on by itself.
void SoundDecoder::decode(const uint8_t* packet, const size_t len) noexcept {
    int frames = 0;
    if (channels_ == 8) {
        frames = opus_multistream_decode(msDecoder71_.get(), packet, static_cast<opus_int32>(len),
                                         samples_.data(), static_cast<int>(SOUND_PACKET_FRAMES), 0);
        if (frames == static_cast<int>(SOUND_PACKET_FRAMES)) {
            remapVorbisSurroundToAndroid(samples_.data(), SOUND_PACKET_FRAMES, channels_);
            add(samples_);
        }
        return;
    }
    if (channels_ == 6) {
        frames = opus_multistream_decode(msDecoder51_.get(), packet, static_cast<opus_int32>(len),
                                         samples_.data(), static_cast<int>(SOUND_PACKET_FRAMES), 0);
        if (frames == static_cast<int>(SOUND_PACKET_FRAMES)) {
            remapVorbisSurroundToAndroid(samples_.data(), SOUND_PACKET_FRAMES, channels_);
            add(samples_);
        }
        return;
    }
    frames = opus_decode(decoder20_.get(), packet, static_cast<opus_int32>(len), samples_.data(),
                         static_cast<int>(SOUND_PACKET_FRAMES), 0);
    if (frames == static_cast<int>(SOUND_PACKET_FRAMES)) add(samples_);
}

void SoundDecoder::decodePcm16(const uint8_t* packet, const size_t len) noexcept {
    const size_t expectedBytes = SOUND_PACKET_FRAMES * channels_ * sizeof(int16_t);
    if (len < expectedBytes) return;
    std::memcpy(samples_.data(), packet, expectedBytes);
    // AUDIO_PCM16 wire order is RFC 7845 Vorbis; remap 5.1/7.1 to Android/MPEG order (ERR-WIRE-02).
    if (channels_ == 6 || channels_ == 8) {
        remapVorbisSurroundToAndroid(samples_.data(), SOUND_PACKET_FRAMES, channels_);
    }
    add(samples_);
}

// More waiting than wanted, as after a burst or when the PC's clock runs ahead, is delay for
// nothing: in steady-state playback the PI fractional resampler smoothly absorbs clock drift
// without hard drops, while severe bursts still shed excess packets cleanly.
void SoundDecoder::add(Samples& samples) noexcept {
    const size_t waiting = buffer_.waitingFrames();
    if (waiting >= depth_ + SPARE_FRAMES) {
        if (!hasSkipped_) skippedSamples_ = samples;
        hasSkipped_ = true;
        ++skipped_;
        return;
    }
    if (hasSkipped_) {
        hasSkipped_ = false;
        for (size_t i = 0; i < JOIN_FRAMES * channels_; ++i) {
            const auto in = static_cast<int32_t>(i / channels_);
            const auto whole = static_cast<int32_t>(JOIN_FRAMES);
            const int32_t mixed = samples[i] * in + skippedSamples_[i] * (whole - in);
            samples[i] = static_cast<int16_t>(mixed / whole);
        }
    }
    if (buffer_.playedCallbacks() > 0) {
        resampler_.updateServo(static_cast<double>(waiting), static_cast<double>(depth_));
        const size_t outFrames = resampler_.process(samples.data(), SOUND_PACKET_FRAMES,
                                                    resampled_.data(), MAX_RESAMPLED_FRAMES);
        buffer_.add(resampled_.data(), outFrames);
        return;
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
