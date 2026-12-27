// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <atomic>
#include <chrono>
#include <cstdint>

#include "worker_wake.h"

struct ANativeWindow;

namespace dish_screen {

// Hands the window a picture is shown on from the interface's thread to the picture thread, without
// a lock and without either waiting for the other. A window in the mailbox, or taken from it, is
// one reference the holder must let go of.
class WindowMailbox {
  public:
    using LetGo = void (*)(ANativeWindow*);

    explicit WindowMailbox(LetGo letGo) noexcept : letGo_(letGo) {}
    ~WindowMailbox() { drop(waiting_.exchange(nullptr, std::memory_order_acq_rel)); }
    WindowMailbox(const WindowMailbox&) = delete;
    WindowMailbox& operator=(const WindowMailbox&) = delete;

    // The interface's side: `window` is the one to show on from now on, null for none. Answers a
    // ticket for isServed.
    uint32_t post(ANativeWindow* window) noexcept {
        drop(waiting_.exchange(window, std::memory_order_acq_rel));
        return posted_.fetch_add(1, std::memory_order_seq_cst) + 1;
    }

    // Whether the picture thread has let go of whatever was shown on before the ticket's post, or
    // there is no picture thread to hold it.
    bool isServed(const uint32_t ticket) const noexcept {
        return !hasReader_.load(std::memory_order_seq_cst) ||
               served_.load(std::memory_order_seq_cst) - ticket < 0x80000000U;
    }

    // Waits on a condition semaphore until the picture thread serves `ticket` (or exits), bounded
    // by `timeoutMs`, avoiding 1 ms polling sleeps during surface teardown.
    void waitServed(const uint32_t ticket, const uint32_t timeoutMs) noexcept {
        if (isServed(ticket)) return;
        const auto deadline =
            std::chrono::steady_clock::now() + std::chrono::milliseconds(timeoutMs);
        while (!isServed(ticket)) {
            const auto now = std::chrono::steady_clock::now();
            if (now >= deadline) return;
            const auto rem =
                std::chrono::duration_cast<std::chrono::milliseconds>(deadline - now).count();
            const uint32_t waitMs = rem > 0 ? static_cast<uint32_t>(rem) : 1U;
            servedWake_.sleepUnlessFor([this, ticket] { return isServed(ticket); }, waitMs);
        }
    }

    // The picture thread's side.
    void beginReading() noexcept { hasReader_.store(true, std::memory_order_seq_cst); }
    // There will be no picture thread after all.
    void neverRead() noexcept {
        hasReader_.store(false, std::memory_order_seq_cst);
        servedWake_.notify();
    }
    bool hasNews() const noexcept {
        return waiting_.load(std::memory_order_seq_cst) != unchanged() ||
               posted_.load(std::memory_order_seq_cst) != served_.load(std::memory_order_seq_cst);
    }
    // True with the newest window when there is news. The caller says served(ticket) once the old
    // window is let go of.
    bool take(ANativeWindow*& window, uint32_t& ticket) noexcept {
        ticket = posted_.load(std::memory_order_seq_cst);
        ANativeWindow* const taken = waiting_.exchange(unchanged(), std::memory_order_acq_rel);
        if (taken == unchanged()) return false;
        window = taken;
        return true;
    }
    void served(const uint32_t ticket) noexcept {
        served_.store(ticket, std::memory_order_seq_cst);
        servedWake_.notify();
    }
    // Leaves the window for the next picture thread, unless a newer one is already waiting.
    void endReading(ANativeWindow* window) noexcept {
        ANativeWindow* expected = unchanged();
        if (!waiting_.compare_exchange_strong(expected, window, std::memory_order_acq_rel)) {
            drop(window);
        }
        hasReader_.store(false, std::memory_order_seq_cst);
        servedWake_.notify();
    }

    void letGo(ANativeWindow* window) noexcept { drop(window); }

  private:
    // An address no window has: "nothing was posted since".
    ANativeWindow* unchanged() const noexcept { return reinterpret_cast<ANativeWindow*>(&mark_); }
    void drop(ANativeWindow* window) noexcept {
        if (window != nullptr && window != unchanged()) letGo_(window);
    }

    LetGo letGo_;
    mutable char mark_ = 0;
    std::atomic<ANativeWindow*> waiting_{nullptr};
    std::atomic<uint32_t> posted_{0};
    std::atomic<uint32_t> served_{0};
    std::atomic<bool> hasReader_{false};
    dish_hot::WorkerWake servedWake_;
};

} // namespace dish_screen
