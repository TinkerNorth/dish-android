// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "waiting_decoder.h"

#include <utility>

#include "log_port.h"
#include "viewer_thread.h"

namespace dish_screen {

WaitingDecoder::WaitingDecoder(std::unique_ptr<WaitingCodec> codec) : codec_(std::move(codec)) {
    try {
        inputs_.thread =
            std::thread([this] { live("media-input", inputs_, [this] { return takeInput(); }); });
        outputs_.thread = std::thread(
            [this] { live("media-output", outputs_, [this] { return takeOutput(); }); });
    } catch (...) {
        quit();
        throw;
    }
}

WaitingDecoder::~WaitingDecoder() {
    stop();
    quit();
}

bool WaitingDecoder::start(const uint32_t step, ANativeWindow* window, DecoderEvents& events) {
    codec_->attachEvents(&events);
    if (!codec_->start(step, window)) {
        codec_->attachEvents(nullptr);
        return false;
    }
    events_ = &events;
    isFollowed_ = true;
    halted_.store(false, std::memory_order_seq_cst);
    for (Waiter* waiter : {&inputs_, &outputs_}) {
        waiter->asked.fetch_add(1, std::memory_order_seq_cst);
        waiter->wake.notify();
    }
    return true;
}

void WaitingDecoder::stop() {
    halted_.store(true, std::memory_order_seq_cst);
    codec_->halt();
    if (isFollowed_) {
        waitUntilLeft(inputs_);
        waitUntilLeft(outputs_);
        isFollowed_ = false;
    }
    codec_->attachEvents(nullptr);
    codec_->discard();
}

void WaitingDecoder::waitUntilLeft(const Waiter& waiter) noexcept {
    const auto hasLeft = [&waiter] {
        return waiter.left.load(std::memory_order_seq_cst) ==
               waiter.asked.load(std::memory_order_seq_cst);
    };
    while (!hasLeft()) leftWake_.sleepUnless(hasLeft);
}

void WaitingDecoder::quit() noexcept {
    quitting_.store(true, std::memory_order_seq_cst);
    for (Waiter* waiter : {&inputs_, &outputs_}) {
        waiter->wake.notify();
        if (waiter->thread.joinable()) waiter->thread.join();
    }
}

template <typename Follow>
void WaitingDecoder::live(const char* name, Waiter& self, Follow&& follow) noexcept {
    enterViewerThread(name, ThreadRole::PictureWait);
    const auto isWanted = [&] {
        return quitting_.load(std::memory_order_seq_cst) ||
               self.asked.load(std::memory_order_seq_cst) !=
                   self.left.load(std::memory_order_seq_cst);
    };
    while (true) {
        while (!isWanted()) self.wake.sleepUnless(isWanted);
        if (quitting_.load(std::memory_order_seq_cst)) return;
        while (follow()) {}
        // A codec that was halted has not failed.
        if (!halted_.load(std::memory_order_seq_cst)) {
            dish_log::error("picture decoder: %s ended by itself", name);
            events_->failed();
        }
        self.left.fetch_add(1, std::memory_order_seq_cst);
        leftWake_.notify();
    }
}

bool WaitingDecoder::takeInput() noexcept {
    const int32_t input = codec_->waitForInput();
    if (input == WaitingCodec::NONE) return false;
    events_->inputFree(input);
    return true;
}

bool WaitingDecoder::takeOutput() noexcept {
    const DecoderOutput output = codec_->waitForOutput();
    if (output.index == WaitingCodec::NONE) return false;
    events_->outputReady(output);
    return true;
}

} // namespace dish_screen
