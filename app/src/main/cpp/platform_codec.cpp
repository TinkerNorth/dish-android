// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "platform_codec.h"

#include <cstring>
#include <ctime>
#include <memory>
#include <utility>

#include <android/native_window.h>
#include <dlfcn.h>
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
constexpr const char* KEY_COLOR_STANDARD = "color-standard";
constexpr const char* KEY_COLOR_RANGE = "color-range";
constexpr const char* KEY_COLOR_TRANSFER = "color-transfer";
constexpr int32_t REALTIME = 0;
constexpr int LOW_LATENCY_API = 30;

constexpr int64_t NS_PER_SECOND = 1'000'000'000;

using SetFrameRate = int32_t (*)(ANativeWindow*, float, int8_t);

SetFrameRate findSetFrameRate() {
    static const auto found =
        reinterpret_cast<SetFrameRate>(dlsym(RTLD_DEFAULT, "ANativeWindow_setFrameRate"));
    return found;
}

void applyFrameRate(ANativeWindow* window, const int32_t framesPerSecond, const int apiLevel) {
    if (window == nullptr || framesPerSecond <= 0 || apiLevel < LOW_LATENCY_API) return;
    const SetFrameRate setFrameRate = findSetFrameRate();
    if (setFrameRate == nullptr) return;
    setFrameRate(window, static_cast<float>(framesPerSecond),
                 ANATIVEWINDOW_FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
}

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
    AMediaFormat_setInt32(f, KEY_COLOR_STANDARD, COLOR_STANDARD_BT709);
    AMediaFormat_setInt32(f, KEY_COLOR_RANGE, COLOR_RANGE_LIMITED);
    AMediaFormat_setInt32(f, KEY_COLOR_TRANSFER, COLOR_TRANSFER_SDR_VIDEO);
    const EagernessFlags flags = flagsOf(eagerness);
    // Omitted in Eagerness::Plain so constrained 32-bit devices can fall back to their own buffer
    // sizing when allocating the full maxFrameBytes pool fails.
    if (flags.maxInputSize && picture.maxFrameBytes > 0) {
        AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_MAX_INPUT_SIZE,
                              static_cast<int32_t>(picture.maxFrameBytes));
    }
    if (flags.platformLowLatency) {
        AMediaFormat_setInt32(f, KEY_PRIORITY, REALTIME);
        if (apiLevel >= LOW_LATENCY_API && takesLowLatency(picture.decoderName)) {
            AMediaFormat_setInt32(f, KEY_LOW_LATENCY, 1);
        }
    }
    if (flags.operatingRate) {
        const int32_t rate = operatingRateFor(picture.framesPerSecond);
        if (rate > 0) AMediaFormat_setInt32(f, KEY_OPERATING_RATE, rate);
    }
    if (flags.vendorKeys) {
        for (const VendorKey& key : VENDOR_KEYS) {
            if (isGivenTo(key, picture.decoderName, apiLevel)) {
                AMediaFormat_setInt32(f, key.key, key.value);
            }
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
    const bool started =
        AMediaCodec_configure(codec_, format.get(), window, nullptr, 0) == AMEDIA_OK &&
        AMediaCodec_start(codec_) == AMEDIA_OK;
    if (started) applyFrameRate(window, format_.framesPerSecond, apiLevel_);
    return started;
}

bool PlatformCodec::say(const uint32_t step, const bool isFine) const {
    dish_log::info("picture decoder: %s %s, eagerness %d", format_.decoderName.c_str(),
                   isFine ? "started" : "would not start",
                   static_cast<int>(eagernessAt(format_.decoderName, step, apiLevel_)));
    return isFine;
}

bool PlatformCodec::moveTo(ANativeWindow* window) {
    const bool moved = AMediaCodec_setOutputSurface(codec_, window) == AMEDIA_OK;
    if (moved) applyFrameRate(window, format_.framesPerSecond, apiLevel_);
    return moved;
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
