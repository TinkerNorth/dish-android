// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "platform_codec.h"

#include <cstring>
#include <ctime>
#include <memory>
#include <utility>

#include <media/NdkMediaFormat.h>

#include "codec_keys.h"
#include "codec_output.h"
#include "log_port.h"

namespace dish_screen {

namespace {

// The keys NdkMediaFormat.h names only from Android 9 or 11 on, as the strings they stand for.
constexpr const char* KEY_PRIORITY = "priority";
constexpr const char* KEY_OPERATING_RATE = "operating-rate";
constexpr const char* KEY_LOW_LATENCY = "low-latency";
constexpr int32_t REALTIME = 0;
constexpr int LOW_LATENCY_API = 30;

constexpr int64_t NS_PER_SECOND = 1'000'000'000;

struct FormatDelete {
    void operator()(AMediaFormat* format) const noexcept { AMediaFormat_delete(format); }
};
using Format = std::unique_ptr<AMediaFormat, FormatDelete>;

// The clock a render time is given on, System.nanoTime's.
int64_t monotonicNs() noexcept {
    timespec now{};
    clock_gettime(CLOCK_MONOTONIC, &now);
    return static_cast<int64_t>(now.tv_sec) * NS_PER_SECOND + now.tv_nsec;
}

Format formatFor(const PictureFormat& picture, const Eagerness eagerness, const int apiLevel) {
    Format format(AMediaFormat_new());
    AMediaFormat* const f = format.get();
    AMediaFormat_setString(f, AMEDIAFORMAT_KEY_MIME, picture.mime.c_str());
    AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_WIDTH, picture.width);
    AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_HEIGHT, picture.height);
    // The PC's own bound and nothing smaller. Without the key Android's buffers hold 1 MiB, and
    // a frame that does not fit its buffer can only fail the decoder. No smaller size is safe:
    // what a level allows depends on the level the PC chose and on filler and side data the
    // limits leave out, so the bound the stream was opened with is the only one that is
    // promised.
    AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_MAX_INPUT_SIZE,
                          static_cast<int32_t>(picture.maxFrameBytes));
    if (eagerness == Eagerness::Plain) return format;
    AMediaFormat_setInt32(f, KEY_PRIORITY, REALTIME);
    // Twice the stream's rate: a decoder clocked for the rate itself may take a whole interval
    // over each frame.
    AMediaFormat_setInt32(f, KEY_OPERATING_RATE, picture.framesPerSecond * 2);
    if (apiLevel >= LOW_LATENCY_API && takesLowLatency(picture.decoderName)) {
        AMediaFormat_setInt32(f, KEY_LOW_LATENCY, 1);
    }
    if (eagerness == Eagerness::Platform) return format;
    for (const VendorKey& key : VENDOR_KEYS) {
        if (isGivenTo(key, picture.decoderName, apiLevel)) {
            AMediaFormat_setInt32(f, key.key, key.value);
        }
    }
    return format;
}

} // namespace

PlatformCodec::PlatformCodec(PictureFormat format, const int apiLevel)
    : format_(std::move(format)), apiLevel_(apiLevel) {}

PlatformCodec::~PlatformCodec() {
    halt();
    discard();
}

uint32_t PlatformCodec::steps() const { return startsOf(format_.decoderName, apiLevel_); }

bool PlatformCodec::create() {
    codec_ = AMediaCodec_createCodecByName(format_.decoderName.c_str());
    return codec_ != nullptr;
}

bool PlatformCodec::run(const uint32_t step, ANativeWindow* window) {
    const Format format =
        formatFor(format_, eagernessAt(format_.decoderName, step, apiLevel_), apiLevel_);
    return AMediaCodec_configure(codec_, format.get(), window, nullptr, 0) == AMEDIA_OK &&
           AMediaCodec_start(codec_) == AMEDIA_OK;
}

bool PlatformCodec::say(const uint32_t step, const bool isFine) const {
    dish_log::info("picture decoder: %s %s, eagerness %d", format_.decoderName.c_str(),
                   isFine ? "started" : "would not start",
                   static_cast<int>(eagernessAt(format_.decoderName, step, apiLevel_)));
    return isFine;
}

bool PlatformCodec::moveTo(ANativeWindow* window) {
    return AMediaCodec_setOutputSurface(codec_, window) == AMEDIA_OK;
}

bool PlatformCodec::decode(const int32_t input, const ReadyFrame& frame) {
    size_t room = 0;
    uint8_t* buffer = AMediaCodec_getInputBuffer(codec_, static_cast<size_t>(input), &room);
    if (buffer == nullptr || room < frame.len) return false;
    std::memcpy(buffer, frame.bytes, frame.len);
    return AMediaCodec_queueInputBuffer(codec_, static_cast<size_t>(input), 0, frame.len,
                                        timeOfFrame(frame.frame), 0) == AMEDIA_OK;
}

// The render time is now, so the compositor takes the newest picture at its next turn and drops one
// it has not shown yet.
bool PlatformCodec::release(const int32_t output, const bool show) {
    const auto index = static_cast<size_t>(output);
    const media_status_t status =
        show ? AMediaCodec_releaseOutputBufferAtTime(codec_, index, monotonicNs())
             : AMediaCodec_releaseOutputBuffer(codec_, index, false);
    return status == AMEDIA_OK;
}

void PlatformCodec::halt() {
    if (codec_ != nullptr) AMediaCodec_stop(codec_);
}

void PlatformCodec::discard() {
    if (codec_ != nullptr) AMediaCodec_delete(codec_);
    codec_ = nullptr;
}

} // namespace dish_screen
