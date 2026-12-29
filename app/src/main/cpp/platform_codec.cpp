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
constexpr const char* KEY_HDR_STATIC_INFO = "hdr-static-info";
constexpr const char* KEY_MAX_WIDTH = "max-width";
constexpr const char* KEY_MAX_HEIGHT = "max-height";
constexpr int32_t REALTIME = 0;
constexpr int LOW_LATENCY_API = 30;
constexpr int CHANGE_FRAME_RATE_STRATEGY_API = 31;
constexpr int8_t CHANGE_FRAME_RATE_ALWAYS = 1;

constexpr int64_t NS_PER_SECOND = 1'000'000'000;

using SetFrameRate = int32_t (*)(ANativeWindow*, float, int8_t);
using SetFrameRateWithChangeStrategy = int32_t (*)(ANativeWindow*, float, int8_t, int8_t);
using SetBuffersDataSpace = int32_t (*)(ANativeWindow*, int32_t);
using GetRect = bool (*)(AMediaFormat*, const char*, int32_t*, int32_t*, int32_t*, int32_t*);

GetRect findGetRect() {
    static const auto found =
        reinterpret_cast<GetRect>(dlsym(RTLD_DEFAULT, "AMediaFormat_getRect"));
    return found;
}

SetFrameRate findSetFrameRate() {
    static const auto found =
        reinterpret_cast<SetFrameRate>(dlsym(RTLD_DEFAULT, "ANativeWindow_setFrameRate"));
    return found;
}

SetFrameRateWithChangeStrategy findSetFrameRateWithChangeStrategy() {
    static const auto found = reinterpret_cast<SetFrameRateWithChangeStrategy>(
        dlsym(RTLD_DEFAULT, "ANativeWindow_setFrameRateWithChangeStrategy"));
    return found;
}

SetBuffersDataSpace findSetBuffersDataSpace() {
    static const auto found = reinterpret_cast<SetBuffersDataSpace>(
        dlsym(RTLD_DEFAULT, "ANativeWindow_setBuffersDataSpace"));
    return found;
}

void applyFrameRate(ANativeWindow* window, const int32_t framesPerSecond, const int apiLevel) {
    if (window == nullptr || framesPerSecond <= 0 || apiLevel < LOW_LATENCY_API) return;
    if (apiLevel >= CHANGE_FRAME_RATE_STRATEGY_API) {
        if (const SetFrameRateWithChangeStrategy setStrategy = findSetFrameRateWithChangeStrategy();
            setStrategy != nullptr) {
            setStrategy(window, static_cast<float>(framesPerSecond),
                        ANATIVEWINDOW_FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                        CHANGE_FRAME_RATE_ALWAYS);
            return;
        }
    }
    const SetFrameRate setFrameRate = findSetFrameRate();
    if (setFrameRate == nullptr) return;
    setFrameRate(window, static_cast<float>(framesPerSecond),
                 ANATIVEWINDOW_FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
}

void applyDataSpace(ANativeWindow* window, const int32_t dataSpace, const int apiLevel) {
    if (window == nullptr || apiLevel < FIRST_API_WITH_DATASPACE) return;
    const SetBuffersDataSpace setDataSpace = findSetBuffersDataSpace();
    if (setDataSpace == nullptr) return;
    setDataSpace(window, dataSpace);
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
    const ColorFormatKeys color = colorFormatFor(picture.hdr10, apiLevel);
    AMediaFormat_setInt32(f, KEY_COLOR_STANDARD, color.standard);
    AMediaFormat_setInt32(f, KEY_COLOR_RANGE, color.range);
    AMediaFormat_setInt32(f, KEY_COLOR_TRANSFER, color.transfer);
    if (picture.hdr10 && picture.hasHdrStaticInfo && apiLevel >= FIRST_API_WITH_HDR10_FORMAT) {
        AMediaFormat_setBuffer(f, KEY_HDR_STATIC_INFO, picture.hdrStaticInfo.data(),
                               picture.hdrStaticInfo.size());
    }
    const EagernessFlags flags = flagsOf(eagerness);
    // Omitted in Eagerness::Plain so constrained 32-bit devices can fall back to their own buffer
    // sizing when allocating the full maxFrameBytes / Adaptive Playback pool fails.
    if (flags.maxInputSize) {
        if (picture.maxFrameBytes > 0) {
            AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_MAX_INPUT_SIZE,
                                  static_cast<int32_t>(picture.maxFrameBytes));
        }
        const int32_t maxW = picture.maxWidth > picture.width ? picture.maxWidth : picture.width;
        const int32_t maxH =
            picture.maxHeight > picture.height ? picture.maxHeight : picture.height;
        if (maxW > 0 && maxH > 0) {
            AMediaFormat_setInt32(f, KEY_MAX_WIDTH, maxW);
            AMediaFormat_setInt32(f, KEY_MAX_HEIGHT, maxH);
        }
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

ParsedOutputFormat extractOutputFormat(AMediaFormat* format) noexcept {
    ParsedOutputFormat parsed;
    if (format == nullptr) return parsed;
    int32_t cropLeft = 0;
    int32_t cropRight = 0;
    int32_t cropTop = 0;
    int32_t cropBottom = 0;
    bool hasCropRect = false;
    if (const GetRect getRect = findGetRect(); getRect != nullptr) {
        hasCropRect = getRect(format, "crop", &cropLeft, &cropTop, &cropRight, &cropBottom) &&
                      cropRight >= cropLeft && cropBottom >= cropTop;
    }
    if (hasCropRect) {
        parsed.width = cropRight - cropLeft + 1;
        parsed.height = cropBottom - cropTop + 1;
    } else {
        if (AMediaFormat_getInt32(format, "crop-left", &cropLeft) &&
            AMediaFormat_getInt32(format, "crop-right", &cropRight) && cropRight >= cropLeft) {
            parsed.width = cropRight - cropLeft + 1;
        } else {
            AMediaFormat_getInt32(format, AMEDIAFORMAT_KEY_WIDTH, &parsed.width);
        }
        if (AMediaFormat_getInt32(format, "crop-top", &cropTop) &&
            AMediaFormat_getInt32(format, "crop-bottom", &cropBottom) && cropBottom >= cropTop) {
            parsed.height = cropBottom - cropTop + 1;
        } else {
            AMediaFormat_getInt32(format, AMEDIAFORMAT_KEY_HEIGHT, &parsed.height);
        }
    }
    int32_t transfer = 0;
    parsed.hasTransfer = AMediaFormat_getInt32(format, KEY_COLOR_TRANSFER, &transfer);
    parsed.isHdr10 = parsed.hasTransfer && transfer == COLOR_TRANSFER_ST2084;
    return parsed;
}

PlatformCodec::PlatformCodec(PictureFormat format, const int apiLevel)
    : format_(std::move(format)), apiLevel_(apiLevel) {
    format_.hdr10 = format_.hdr10 && format_.allowHdr10 && apiLevel_ >= FIRST_API_WITH_HDR10_FORMAT;
}

PlatformCodec::~PlatformCodec() {
    halt();
    discard();
}

uint32_t PlatformCodec::steps() const { return startsOf(format_.decoderName, apiLevel_); }

bool PlatformCodec::setHdr10(const bool hdr10) noexcept {
    const bool target = hdr10 && format_.allowHdr10 && apiLevel_ >= FIRST_API_WITH_HDR10_FORMAT;
    if (!target) {
        format_.hasHdrStaticInfo = false;
        format_.hdrStaticInfo.fill(0);
    }
    if (target == format_.hdr10) return false;
    format_.hdr10 = target;
    return true;
}

bool PlatformCodec::setHdrStaticInfo(const uint8_t* const data, const size_t len) noexcept {
    bool nextHasInfo = false;
    std::array<uint8_t, HDR_STATIC_INFO_BYTES> nextInfo{};
    copyHdrStaticInfo(data, len, nextHasInfo, nextInfo);
    if (nextHasInfo == format_.hasHdrStaticInfo &&
        (!nextHasInfo || nextInfo == format_.hdrStaticInfo)) {
        return false;
    }
    format_.hasHdrStaticInfo = nextHasInfo;
    format_.hdrStaticInfo = nextInfo;
    return format_.hdr10;
}

void PlatformCodec::setFrameRate(const int32_t framesPerSecond) noexcept {
    if (framesPerSecond <= 0) return;
    format_.framesPerSecond = framesPerSecond;
}

void PlatformCodec::applyWindowFrameRate(ANativeWindow* window) noexcept {
    applyFrameRate(window, format_.framesPerSecond, apiLevel_);
}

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
    if (started) {
        applyFrameRate(window, format_.framesPerSecond, apiLevel_);
        applyDataSpace(window, colorFormatFor(format_.hdr10, apiLevel_).dataSpace, apiLevel_);
    }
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
    if (moved) {
        applyFrameRate(window, format_.framesPerSecond, apiLevel_);
        applyDataSpace(window, colorFormatFor(format_.hdr10, apiLevel_).dataSpace, apiLevel_);
    }
    return moved;
}

bool PlatformCodec::decode(const int32_t input, const ReadyFrame& frame) {
    size_t room = 0;
    uint8_t* buffer = AMediaCodec_getInputBuffer(codec_, static_cast<size_t>(input), &room);
    if (buffer == nullptr || room < frame.len) return false;
    std::memcpy(buffer, frame.bytes, frame.len);
    return AMediaCodec_queueInputBuffer(codec_, static_cast<size_t>(input), 0, frame.len,
                                        timeOfFrame(frame.frame, runPtsStepUs_), 0) == AMEDIA_OK;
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
