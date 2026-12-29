// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <atomic>
#include <chrono>
#include <cstdint>
#include <memory>
#include <thread>

#include "playback_buffer.h"
#include "sound_decoder.h"
#include "viewer_link.h"
#include "worker_wake.h"

namespace dish_screen {

// Something that plays the buffer: AAudio on a device, a test's own on a host.
class SoundOutput {
  public:
    virtual ~SoundOutput() = default;
    // Begins to pull from the buffer. `onLost` is told, from any thread, that the device went away.
    // False when nothing can play now.
    virtual bool start(PlaybackBuffer& buffer, dish_hot::WorkerWake& onLost) = 0;
    virtual void stop() = 0;
    virtual bool isLost() const = 0;
    // The most frames it takes at once.
    virtual uint32_t burstFrames() const = 0;
    // Best-effort hardware xrun/underrun buffer tuning called off the RT audio callback thread.
    virtual void tuneForXRuns(uint32_t /*bufferTimesDry*/) noexcept {}
};

// Lock-free instant snapshot of local audio playback health for the Audio stream UI.
struct SoundReading {
    bool playing = false;
    uint32_t channels = 0;
    uint32_t waitingFrames = 0;
    uint32_t wantedFrames = 0;
    uint32_t burstFrames = 0;
    uint32_t timesDry = 0;
};

// The thread that decodes the PC's sound and minds the device that plays it: it opens the device
// for the first packet, opens another when that one goes away, and closes it when the PC has been
// quiet for a minute or the sound is turned off.
class SoundThread {
  public:
    SoundThread(SoundLink& link, std::unique_ptr<SoundOutput> output,
                size_t channels = SOUND_CHANNELS);
    ~SoundThread();
    SoundThread(const SoundThread&) = delete;
    SoundThread& operator=(const SoundThread&) = delete;

    bool start(bool isOn);
    void stop();

    void setOn(bool isOn) noexcept;
    void setChannels(uint32_t channels) noexcept;
    void wake() noexcept { wake_.notify(); }
    SoundReading read() const noexcept;

  private:
    using Clock = std::chrono::steady_clock;
    static constexpr std::chrono::milliseconds RETRY_AFTER{500};
    // Brief cooldown after an output disconnect so ACTION_AUDIO_BECOMING_NOISY can mute playback
    // before AAudio reopens on the phone loudspeaker.
    static constexpr std::chrono::milliseconds LOST_REOPEN_DELAY{200};
    static constexpr std::chrono::milliseconds QUIET_AFTER{60'000};

    void run() noexcept;
    void takePackets() noexcept;
    void mindTheDevice() noexcept;
    void reconfigureChannels(size_t targetCh) noexcept;
    void play() noexcept;
    void quit() noexcept;
    bool hasWork() const noexcept;

    SoundLink& link_;
    PlaybackBuffer buffer_;
    SoundDecoder decoder_{buffer_};
    std::unique_ptr<SoundOutput> output_;
    dish_hot::WorkerWake wake_;
    std::atomic<bool> on_{false};
    std::atomic<uint32_t> desiredChannels_{static_cast<uint32_t>(SOUND_CHANNELS)};
    std::atomic<bool> stopping_{false};
    std::atomic<bool> playingAtomic_{false};
    std::atomic<uint32_t> burstFramesAtomic_{0};
    // The thread's own.
    bool playing_ = false;
    Clock::time_point nextTry_{};
    Clock::time_point lastPacket_{};
    std::thread thread_;
};

} // namespace dish_screen
