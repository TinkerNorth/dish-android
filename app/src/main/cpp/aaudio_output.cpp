// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "aaudio_output.h"

#include <aaudio/AAudio.h>
#include <algorithm>
#include <chrono>
#include <dlfcn.h>

#include "aaudio_sizing.h"
#include "log_port.h"
#include "sound_callbacks.h"
#include "tracked_mutex.h"

namespace dish_screen {

namespace {

// AAudio is newer than the oldest Android the app runs on, so it is opened rather than linked.
struct AAudio {
    aaudio_result_t (*createStreamBuilder)(AAudioStreamBuilder**) = nullptr;
    void (*setFormat)(AAudioStreamBuilder*, aaudio_format_t) = nullptr;
    void (*setChannelCount)(AAudioStreamBuilder*, int32_t) = nullptr;
    void (*setSampleRate)(AAudioStreamBuilder*, int32_t) = nullptr;
    void (*setPerformanceMode)(AAudioStreamBuilder*, aaudio_performance_mode_t) = nullptr;
    void (*setSharingMode)(AAudioStreamBuilder*, aaudio_sharing_mode_t) = nullptr;
    void (*setUsage)(AAudioStreamBuilder*, aaudio_usage_t) = nullptr;
    void (*setDataCallback)(AAudioStreamBuilder*, AAudioStream_dataCallback, void*) = nullptr;
    void (*setErrorCallback)(AAudioStreamBuilder*, AAudioStream_errorCallback, void*) = nullptr;
    aaudio_result_t (*openStream)(AAudioStreamBuilder*, AAudioStream**) = nullptr;
    aaudio_result_t (*deleteBuilder)(AAudioStreamBuilder*) = nullptr;
    aaudio_result_t (*requestStart)(AAudioStream*) = nullptr;
    aaudio_result_t (*requestStop)(AAudioStream*) = nullptr;
    aaudio_result_t (*waitForStateChange)(AAudioStream*, aaudio_stream_state_t,
                                          aaudio_stream_state_t*, int64_t) = nullptr;
    aaudio_result_t (*close)(AAudioStream*) = nullptr;
    int32_t (*getFramesPerBurst)(AAudioStream*) = nullptr;
    aaudio_result_t (*setBufferSizeInFrames)(AAudioStream*, int32_t) = nullptr;
    int32_t (*getXRunCount)(AAudioStream*) = nullptr;
    int32_t (*getBufferSizeInFrames)(AAudioStream*) = nullptr;
    int32_t (*getBufferCapacityInFrames)(AAudioStream*) = nullptr;
    aaudio_performance_mode_t (*getPerformanceMode)(AAudioStream*) = nullptr;
    void (*setBufferCapacityInFrames)(AAudioStreamBuilder*, int32_t) = nullptr;
    void (*setChannelMask)(AAudioStreamBuilder*, uint32_t) = nullptr;
    bool isWhole = true;
};

template <typename F> void find(void* library, const char* name, F& into, bool& isWhole) {
    into = library == nullptr ? nullptr : reinterpret_cast<F>(dlsym(library, name));
    isWhole = isWhole && into != nullptr;
}

template <typename F> void findOptional(void* library, const char* name, F& into) {
    into = library == nullptr ? nullptr : reinterpret_cast<F>(dlsym(library, name));
}

AAudio load() {
    void* const library = dlopen("libaaudio.so", RTLD_NOW | RTLD_LOCAL);
    AAudio a;
    find(library, "AAudio_createStreamBuilder", a.createStreamBuilder, a.isWhole);
    find(library, "AAudioStreamBuilder_setFormat", a.setFormat, a.isWhole);
    find(library, "AAudioStreamBuilder_setChannelCount", a.setChannelCount, a.isWhole);
    find(library, "AAudioStreamBuilder_setSampleRate", a.setSampleRate, a.isWhole);
    find(library, "AAudioStreamBuilder_setPerformanceMode", a.setPerformanceMode, a.isWhole);
    find(library, "AAudioStreamBuilder_setSharingMode", a.setSharingMode, a.isWhole);
    find(library, "AAudioStreamBuilder_setUsage", a.setUsage, a.isWhole);
    find(library, "AAudioStreamBuilder_setDataCallback", a.setDataCallback, a.isWhole);
    find(library, "AAudioStreamBuilder_setErrorCallback", a.setErrorCallback, a.isWhole);
    find(library, "AAudioStreamBuilder_openStream", a.openStream, a.isWhole);
    find(library, "AAudioStreamBuilder_delete", a.deleteBuilder, a.isWhole);
    find(library, "AAudioStream_requestStart", a.requestStart, a.isWhole);
    find(library, "AAudioStream_requestStop", a.requestStop, a.isWhole);
    find(library, "AAudioStream_waitForStateChange", a.waitForStateChange, a.isWhole);
    find(library, "AAudioStream_close", a.close, a.isWhole);
    find(library, "AAudioStream_getFramesPerBurst", a.getFramesPerBurst, a.isWhole);
    find(library, "AAudioStream_setBufferSizeInFrames", a.setBufferSizeInFrames, a.isWhole);
    findOptional(library, "AAudioStream_getXRunCount", a.getXRunCount);
    findOptional(library, "AAudioStream_getBufferSizeInFrames", a.getBufferSizeInFrames);
    findOptional(library, "AAudioStream_getBufferCapacityInFrames", a.getBufferCapacityInFrames);
    findOptional(library, "AAudioStream_getPerformanceMode", a.getPerformanceMode);
    findOptional(library, "AAudioStreamBuilder_setBufferCapacityInFrames",
                 a.setBufferCapacityInFrames);
    findOptional(library, "AAudioStreamBuilder_setChannelMask", a.setChannelMask);
    return a;
}

const AAudio& aaudio() {
    static const AAudio loaded = load();
    return loaded;
}

constexpr int64_t STOP_WAIT_NS = 200'000'000;
constexpr int32_t DEVICE_BURSTS = 2;
constexpr int32_t MAX_DEVICE_BURSTS = 6;
constexpr auto XRUN_POLL_INTERVAL = std::chrono::milliseconds(100);
// API 32 AAudio channel masks for 5.1 (FL|FR|FC|LFE|BL|BR) and 7.1 (5.1|SL|SR).
constexpr uint32_t AAUDIO_MASK_5POINT1 = 0x0000003FU;
constexpr uint32_t AAUDIO_MASK_7POINT1 = 0x0000063FU;

aaudio_sharing_mode_t platformSharing(const AAudioSharing sharing) {
    return sharing == AAudioSharing::Exclusive ? AAUDIO_SHARING_MODE_EXCLUSIVE
                                               : AAUDIO_SHARING_MODE_SHARED;
}

aaudio_performance_mode_t platformPerformance(const AAudioPerformance performance) {
    return performance == AAudioPerformance::LowLatency ? AAUDIO_PERFORMANCE_MODE_LOW_LATENCY
                                                        : AAUDIO_PERFORMANCE_MODE_NONE;
}

// Never destroyed, as what it lends is not: a callback may come after everything else has gone.
SoundCallbackPool& callbackPool() {
    static auto* const pool = new SoundCallbackPool();
    return *pool;
}

class AAudioOutput final : public SoundOutput {
  public:
    explicit AAudioOutput(const uint32_t channels)
        : channels_(channels == 6 || channels == 8 ? channels : SOUND_CHANNELS) {}

    ~AAudioOutput() override {
        stop();
        callbackPool().giveBack(callbacks_);
    }

    bool start(PlaybackBuffer& buffer, dish_hot::WorkerWake& onLost) override {
        // Hard invariant guard: never leave an older AAudioStream open (Shield maxOpenCount = 1).
        if (stream_ != nullptr) stop();
        const AAudio& a = aaudio();
        const size_t desiredCh = buffer.channels();
        channels_ = desiredCh == 6 || desiredCh == 8 ? static_cast<uint32_t>(desiredCh)
                                                     : static_cast<uint32_t>(SOUND_CHANNELS);
        activeChannels_ = channels_;
        openedLowLatency_ = false;
        callbacks_.attach(buffer, onLost, false);
        aaudio_result_t lastError = AAUDIO_OK;
        bool opened = openAAudioWithFallback([this, &a, &lastError](const AAudioMode mode) {
            return openInMode(a, mode, activeChannels_, lastError);
        });
        // If surround open fails across all 3 modes (e.g. Bluetooth headphones), fall back cleanly
        // to stereo output with real-time 5.1/7.1 -> 2.0 fold-down instead of going silent.
        if (!opened && channels_ > SOUND_CHANNELS) {
            dish_log::info("sound output: %u-ch AAudio open failed (%d); falling back to stereo",
                           channels_, static_cast<int>(lastError));
            activeChannels_ = static_cast<uint32_t>(SOUND_CHANNELS);
            callbacks_.attach(buffer, onLost, true);
            opened = openAAudioWithFallback([this, &a, &lastError](const AAudioMode mode) {
                return openInMode(a, mode, activeChannels_, lastError);
            });
        }
        if (!opened) {
            dish_log::error("sound output: open failed: %d", static_cast<int>(lastError));
            stream_ = nullptr;
            callbacks_.detach();
            return false;
        }
        const int32_t burst = a.getFramesPerBurst(stream_);
        const int32_t cap =
            a.getBufferCapacityInFrames != nullptr ? a.getBufferCapacityInFrames(stream_) : 0;
        const AAudioBufferPlan plan =
            planAAudioBuffer(burst, cap, activeChannels_, openedLowLatency_);
        burstFrames_ = burst > 0 ? static_cast<uint32_t>(burst) : 0;
        currentBursts_ = plan.initialBursts;
        maxBursts_ = plan.maxBursts;
        lastXRuns_ = a.getXRunCount != nullptr ? a.getXRunCount(stream_) : 0;
        lastTimesDry_ = buffer.timesDry();
        lastXRunCheck_ = std::chrono::steady_clock::now();
        if (plan.initialBufferFrames > 0) {
            a.setBufferSizeInFrames(stream_, plan.initialBufferFrames);
        }
        if (a.requestStart(stream_) == AAUDIO_OK) return true;
        stop();
        return false;
    }

  private:
    bool openInMode(const AAudio& a, const AAudioMode mode, const uint32_t ch,
                    aaudio_result_t& lastError) {
        AAudioStreamBuilder* builder = nullptr;
        lastError = a.createStreamBuilder(&builder);
        if (lastError != AAUDIO_OK) return false;
        const bool isLowLatency = mode.performance == AAudioPerformance::LowLatency;
        const AAudioBufferPlan prePlan = planAAudioBuffer(0, 0, ch, isLowLatency);
        if (prePlan.requestedCapacityFrames > 0 && a.setBufferCapacityInFrames != nullptr) {
            a.setBufferCapacityInFrames(builder, prePlan.requestedCapacityFrames);
        }
        a.setFormat(builder, AAUDIO_FORMAT_PCM_I16);
        if (a.setChannelMask != nullptr && (ch == 6U || ch == 8U)) {
            a.setChannelMask(builder, ch == 8U ? AAUDIO_MASK_7POINT1 : AAUDIO_MASK_5POINT1);
        } else {
            a.setChannelCount(builder, static_cast<int32_t>(ch));
        }
        a.setSampleRate(builder, static_cast<int32_t>(SOUND_RATE_HZ));
        a.setPerformanceMode(builder, platformPerformance(mode.performance));
        a.setSharingMode(builder, platformSharing(mode.sharing));
        a.setUsage(builder, AAUDIO_USAGE_GAME);
        a.setDataCallback(builder, &onData, &callbacks_);
        a.setErrorCallback(builder, &onError, &callbacks_);
        lastError = a.openStream(builder, &stream_);
        a.deleteBuilder(builder);
        if (lastError == AAUDIO_OK) {
            const bool hasQuery = a.getPerformanceMode != nullptr;
            const int32_t grantedMode = hasQuery
                                            ? static_cast<int32_t>(a.getPerformanceMode(stream_))
                                            : static_cast<int32_t>(AAUDIO_PERFORMANCE_MODE_NONE);
            openedLowLatency_ = resolveGrantedAAudioLowLatency(
                grantedMode, static_cast<int32_t>(AAUDIO_PERFORMANCE_MODE_LOW_LATENCY), hasQuery);
            return true;
        }
        stream_ = nullptr;
        return false;
    }

  public:
    void stop() override {
        if (stream_ == nullptr) return;
        const AAudio& a = aaudio();
        if (a.requestStop(stream_) == AAUDIO_OK) {
            // Closed only once it is silent, so the sound does not end in a click.
            aaudio_stream_state_t next = AAUDIO_STREAM_STATE_UNINITIALIZED;
            a.waitForStateChange(stream_, AAUDIO_STREAM_STATE_STOPPING, &next, STOP_WAIT_NS);
        }
        a.close(stream_);
        stream_ = nullptr;
        callbacks_.detach();
    }

    // Tunes AAudio's internal buffer up by one burst (capped at maxBursts_) if hardware xruns or
    // PlaybackBuffer dry underruns occur, throttled to 10 Hz off the RT audio callback thread.
    void tuneBufferForXRuns(const uint32_t bufferTimesDry) noexcept {
        if (stream_ == nullptr || burstFrames_ == 0) return;
        const AAudio& a = aaudio();
        if (currentBursts_ >= maxBursts_) return;
        const auto now = std::chrono::steady_clock::now();
        if (now - lastXRunCheck_ < XRUN_POLL_INTERVAL) return;
        lastXRunCheck_ = now;
        const int32_t xruns = a.getXRunCount != nullptr ? a.getXRunCount(stream_) : lastXRuns_;
        const bool hadXRun = xruns > lastXRuns_;
        const bool hadDry = bufferTimesDry > lastTimesDry_;
        if (hadXRun || hadDry) {
            if (hadXRun) lastXRuns_ = xruns;
            if (hadDry) lastTimesDry_ = bufferTimesDry;
            ++currentBursts_;
            const int32_t target = static_cast<int32_t>(burstFrames_) * currentBursts_;
            const int32_t cap = a.getBufferCapacityInFrames != nullptr
                                    ? a.getBufferCapacityInFrames(stream_)
                                    : target;
            a.setBufferSizeInFrames(stream_, std::min(target, cap));
        }
    }

    void tuneForXRuns(const uint32_t bufferTimesDry) noexcept override {
        tuneBufferForXRuns(bufferTimesDry);
    }

    bool isLost() const override { return callbacks_.isLost(); }
    uint32_t burstFrames() const override { return burstFrames_; }

  private:
    static aaudio_data_callback_result_t onData(AAudioStream*, void* callbacks, void* samples,
                                                const int32_t frames) {
        if (frames <= 0) return AAUDIO_CALLBACK_RESULT_CONTINUE;
        setThreadRole(ThreadRole::SoundPlay);
        static_cast<SoundCallbacks*>(callbacks)->onData(static_cast<int16_t*>(samples),
                                                        static_cast<size_t>(frames));
        return AAUDIO_CALLBACK_RESULT_CONTINUE;
    }

    // The device went away: headphones pulled out, Bluetooth gone. A stream may not be closed from
    // here, so the sound thread is told and opens one on the device that is left.
    static void onError(AAudioStream*, void* callbacks, aaudio_result_t) {
        static_cast<SoundCallbacks*>(callbacks)->onError();
    }

    uint32_t channels_ = SOUND_CHANNELS;
    uint32_t activeChannels_ = SOUND_CHANNELS;
    bool openedLowLatency_ = false;
    SoundCallbacks& callbacks_ = callbackPool().borrow();
    AAudioStream* stream_ = nullptr;
    uint32_t burstFrames_ = 0;
    int32_t currentBursts_ = DEVICE_BURSTS;
    int32_t maxBursts_ = MAX_DEVICE_BURSTS;
    int32_t lastXRuns_ = 0;
    uint32_t lastTimesDry_ = 0;
    std::chrono::steady_clock::time_point lastXRunCheck_{};
};

} // namespace

std::unique_ptr<SoundOutput> makeAAudioOutput(const uint32_t channels) {
    if (!aaudio().isWhole) return nullptr;
    return std::make_unique<AAudioOutput>(channels);
}

} // namespace dish_screen
