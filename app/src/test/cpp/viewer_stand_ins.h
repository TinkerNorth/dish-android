// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// Stand-ins for what only a device has: a window, a decoder and a sound output.

#pragma once

#include <atomic>
#include <cstdint>

#include "picture_thread.h"
#include "sound_thread.h"

namespace stand_ins {

using namespace dish_screen;

inline ANativeWindow* windowAt(const uintptr_t n) { return reinterpret_cast<ANativeWindow*>(n * 16); }

struct Seen {
    std::atomic<ANativeWindow*> window{nullptr};
    std::atomic<int> decoders{0};
    std::atomic<int> soundStarts{0};
};

// Decodes at once: every frame that goes in comes out.
class InstantDecoder : public PictureDecoder {
  public:
    explicit InstantDecoder(Seen& seen) : seen_(seen) {}
    ~InstantDecoder() override { stop(); }
    bool start(ANativeWindow* window, DecoderEvents& events) override {
        events_ = &events;
        ++seen_.decoders;
        seen_.window = window;
        events.inputFree(0);
        return true;
    }
    bool moveTo(ANativeWindow* window) override {
        seen_.window = window;
        return true;
    }
    bool decode(const int32_t input, const ReadyFrame& frame) override {
        events_->outputReady(DecoderOutput{0, frame.frame, true});
        events_->inputFree(input);
        return true;
    }
    bool release(int32_t, bool) override { return true; }
    void stop() override { seen_.window = nullptr; }

  private:
    Seen& seen_;
    DecoderEvents* events_ = nullptr;
};

class NoSound : public SoundOutput {
  public:
    explicit NoSound(Seen& seen) : seen_(seen) {}
    bool start(PlaybackBuffer&, dish_hot::WorkerWake&) override {
        ++seen_.soundStarts;
        return true;
    }
    void stop() override {}
    bool isLost() const override { return false; }
    uint32_t burstFrames() const override { return 96; }

  private:
    Seen& seen_;
};

} // namespace stand_ins
