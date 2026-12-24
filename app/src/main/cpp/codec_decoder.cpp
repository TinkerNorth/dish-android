// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "codec_decoder.h"

#include <cstring>
#include <ctime>
#include <utility>

#include <android/api-level.h>
#include <dlfcn.h>
#include <media/NdkMediaCodec.h>
#include <media/NdkMediaFormat.h>

#include "codec_keys.h"
#include "log_port.h"

namespace dish_screen {

namespace {

// The keys NdkMediaFormat.h names only from Android 9 or 11 on, as the strings they stand for.
constexpr const char* KEY_PRIORITY = "priority";
constexpr const char* KEY_OPERATING_RATE = "operating-rate";
constexpr const char* KEY_LOW_LATENCY = "low-latency";
constexpr int32_t REALTIME = 0;
constexpr int LOW_LATENCY_API = 30;

// The decoder gives a picture's time back untouched, so the time says which frame it is. A
// millisecond apart, because some decoders take times closer than that for the same picture.
constexpr int64_t US_PER_FRAME_NUMBER = 1000;

constexpr int64_t NS_PER_SECOND = 1'000'000'000;

// AMediaCodec_setAsyncNotifyCallback, new in Android 9 and so not there to link against.
using SetCallback = media_status_t (*)(AMediaCodec*, AMediaCodecOnAsyncNotifyCallback, void*);

SetCallback findSetCallback() {
    static const auto found =
        reinterpret_cast<SetCallback>(dlsym(RTLD_DEFAULT, "AMediaCodec_setAsyncNotifyCallback"));
    return found;
}

struct FormatDelete {
    void operator()(AMediaFormat* format) const noexcept { AMediaFormat_delete(format); }
};

// The clock a render time is given on, System.nanoTime's.
int64_t monotonicNs() noexcept {
    timespec now{};
    clock_gettime(CLOCK_MONOTONIC, &now);
    return static_cast<int64_t>(now.tv_sec) * NS_PER_SECOND + now.tv_nsec;
}

DecoderEvents& eventsOf(void* userdata) { return *static_cast<DecoderEvents*>(userdata); }

void onInput(AMediaCodec*, void* userdata, const int32_t index) {
    eventsOf(userdata).inputFree(index);
}

void onOutput(AMediaCodec*, void* userdata, const int32_t index, AMediaCodecBufferInfo* info) {
    const bool isConfig = (info->flags & AMEDIACODEC_BUFFER_FLAG_CODEC_CONFIG) != 0;
    DecoderOutput output;
    output.index = index;
    output.frame = static_cast<uint32_t>(info->presentationTimeUs / US_PER_FRAME_NUMBER);
    output.isPicture = !isConfig && info->size != 0;
    eventsOf(userdata).outputReady(output);
}

// The picture is scaled to its window by whoever shows it, so a new format changes nothing here.
void onFormat(AMediaCodec*, void*, AMediaFormat*) {}

void onError(AMediaCodec*, void* userdata, const media_status_t error, const int32_t action,
             const char* detail) {
    dish_log::error("picture decoder: error %d, action %d: %s", static_cast<int>(error), action,
                    detail == nullptr ? "" : detail);
    eventsOf(userdata).failed();
}

// How much is asked of the decoder: everything first, and less when it will not start so.
enum class Eagerness : uint8_t { Vendor, Platform, Plain };

class CodecDecoder final : public PictureDecoder {
  public:
    explicit CodecDecoder(PictureFormat format) : format_(std::move(format)) {}
    ~CodecDecoder() override { stop(); }

    bool start(ANativeWindow* window, DecoderEvents& events) override {
        for (const Eagerness eagerness :
             {Eagerness::Vendor, Eagerness::Platform, Eagerness::Plain}) {
            if (startAs(eagerness, window, events)) {
                dish_log::info("picture decoder: %s started, eagerness %d",
                               format_.decoderName.c_str(), static_cast<int>(eagerness));
                return true;
            }
            stop();
        }
        dish_log::error("picture decoder: %s would not start", format_.decoderName.c_str());
        return false;
    }

    bool moveTo(ANativeWindow* window) override {
        return AMediaCodec_setOutputSurface(codec_, window) == AMEDIA_OK;
    }

    bool decode(const int32_t input, const ReadyFrame& frame) override {
        size_t room = 0;
        uint8_t* buffer = AMediaCodec_getInputBuffer(codec_, static_cast<size_t>(input), &room);
        if (buffer == nullptr || room < frame.len) return false;
        std::memcpy(buffer, frame.bytes, frame.len);
        const auto time = static_cast<uint64_t>(frame.frame) * US_PER_FRAME_NUMBER;
        return AMediaCodec_queueInputBuffer(codec_, static_cast<size_t>(input), 0, frame.len, time,
                                            0) == AMEDIA_OK;
    }

    // The render time is now, so the compositor takes the newest picture at its next turn and
    // drops one it has not shown yet.
    bool release(const int32_t output, const bool show) override {
        const auto index = static_cast<size_t>(output);
        const media_status_t status =
            show ? AMediaCodec_releaseOutputBufferAtTime(codec_, index, monotonicNs())
                 : AMediaCodec_releaseOutputBuffer(codec_, index, false);
        return status == AMEDIA_OK;
    }

    void stop() override {
        if (codec_ == nullptr) return;
        AMediaCodec_stop(codec_);
        AMediaCodec_delete(codec_);
        codec_ = nullptr;
    }

  private:
    using Format = std::unique_ptr<AMediaFormat, FormatDelete>;

    bool startAs(const Eagerness eagerness, ANativeWindow* window, DecoderEvents& events) {
        codec_ = AMediaCodec_createCodecByName(format_.decoderName.c_str());
        if (codec_ == nullptr) return false;
        const AMediaCodecOnAsyncNotifyCallback callback = {onInput, onOutput, onFormat, onError};
        if (findSetCallback()(codec_, callback, &events) != AMEDIA_OK) return false;
        const Format format = formatFor(eagerness);
        return AMediaCodec_configure(codec_, format.get(), window, nullptr, 0) == AMEDIA_OK &&
               AMediaCodec_start(codec_) == AMEDIA_OK;
    }

    Format formatFor(const Eagerness eagerness) const {
        Format format(AMediaFormat_new());
        AMediaFormat* const f = format.get();
        AMediaFormat_setString(f, AMEDIAFORMAT_KEY_MIME, format_.mime.c_str());
        AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_WIDTH, format_.width);
        AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_HEIGHT, format_.height);
        // The PC's own bound and nothing smaller. Without the key Android's buffers hold 1 MiB, and
        // a frame that does not fit its buffer can only fail the decoder. No smaller size is safe:
        // what a level allows depends on the level the PC chose and on filler and side data the
        // limits leave out, so the bound the stream was opened with is the only one that is
        // promised.
        AMediaFormat_setInt32(f, AMEDIAFORMAT_KEY_MAX_INPUT_SIZE,
                              static_cast<int32_t>(format_.maxFrameBytes));
        if (eagerness == Eagerness::Plain) return format;
        AMediaFormat_setInt32(f, KEY_PRIORITY, REALTIME);
        // Twice the stream's rate: a decoder clocked for the rate itself may take a whole interval
        // over each frame.
        AMediaFormat_setInt32(f, KEY_OPERATING_RATE, format_.framesPerSecond * 2);
        if (android_get_device_api_level() >= LOW_LATENCY_API &&
            takesLowLatency(format_.decoderName)) {
            AMediaFormat_setInt32(f, KEY_LOW_LATENCY, 1);
        }
        if (eagerness == Eagerness::Platform) return format;
        for (const VendorKey& key : VENDOR_KEYS) {
            if (isKnownTo(key, format_.decoderName)) AMediaFormat_setInt32(f, key.key, key.value);
        }
        return format;
    }

    PictureFormat format_;
    AMediaCodec* codec_ = nullptr;
};

} // namespace

std::unique_ptr<PictureDecoder> makeCodecDecoder(PictureFormat format) {
    if (findSetCallback() == nullptr) return nullptr;
    return std::make_unique<CodecDecoder>(std::move(format));
}

} // namespace dish_screen
