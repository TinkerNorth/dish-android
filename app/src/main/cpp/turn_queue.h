// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#if defined(__APPLE__)
#include <dispatch/dispatch.h>
#else
#include <errno.h>
#include <semaphore.h>
#endif

#include <array>
#include <atomic>
#include <cstddef>
#include <thread>
#include <type_traits>
#include <utility>

#include "mpmc_ring.h"

namespace dish_hot {

// Portable C++17 counting semaphore for overflow / deferred hand-off to the sender thread.
// Sleeps at 0 Hz in the kernel when idle, handles EINTR cleanly, and supports non-blocking token
// draining on teardown so surplus wake tokens never leak across close() -> open().
class HandoverSemaphore {
  public:
#if defined(__APPLE__)
    HandoverSemaphore() noexcept : sem_(dispatch_semaphore_create(0)) {}
    ~HandoverSemaphore() {
        if (sem_ != nullptr) dispatch_release(sem_);
    }

    void release() noexcept { dispatch_semaphore_signal(sem_); }
    void acquire() noexcept { dispatch_semaphore_wait(sem_, DISPATCH_TIME_FOREVER); }
    bool tryAcquire() noexcept { return dispatch_semaphore_wait(sem_, DISPATCH_TIME_NOW) == 0; }
#else
    HandoverSemaphore() noexcept { sem_init(&sem_, 0, 0); }
    ~HandoverSemaphore() { sem_destroy(&sem_); }

    void release() noexcept { sem_post(&sem_); }
    void acquire() noexcept {
        while (sem_wait(&sem_) != 0 && errno == EINTR) {}
    }
    bool tryAcquire() noexcept {
        while (sem_trywait(&sem_) != 0) {
            if (errno != EINTR) return false;
        }
        return true;
    }
#endif
    HandoverSemaphore(const HandoverSemaphore&) = delete;
    HandoverSemaphore& operator=(const HandoverSemaphore&) = delete;

  private:
#if defined(__APPLE__)
    dispatch_semaphore_t sem_;
#else
    sem_t sem_{};
#endif
};

// Many threads leave items in a ring and one at a time takes them out: whichever of them finds the
// turn free. Nobody waits for it. A thread that finds it taken goes on at once, because the thread
// that has it looks at the ring once more after giving it back.
//
// The turn is only ever exchanged, acq_rel, never stored. Each exchange therefore reads the one
// before it, and everything done before an exchange happens before everything done after a later
// one, on ARM64 and ARMv7 as on x86. That is all the protocol needs:
//   - a thread that gets the turn sees all that the threads before it did with it;
//   - a thread that found it taken left its item before that exchange, which the holder's giving
//     back comes after and reads, so the look that follows sees the item. Giving the turn back with
//     a release store would let that look run first, and the item would lie until the next one.
template <typename Ring> class TurnQueue {
  public:
    // `fill` writes the item where it lies; false when the ring is full. takeTurn() (or a
    // semaphore hand-off to a thread that calls takeTurn()) has to follow: the item is not
    // anybody's to take out before it.
    template <typename Fill> [[nodiscard]] bool leave(Fill&& fill) noexcept {
        return ring_.push(std::forward<Fill>(fill));
    }

    // Takes out what the ring holds, oldest first, unless another thread is doing it. Runs
    // `finish` once at the end of each acquired turn that consumed at least one item, while the
    // turn is still held. `takeOut` may return void (weight 1) or a size_t weight (clamped to >= 1,
    // e.g. the number of wire datagrams in a batch). False when it reached `most` with more items
    // still in the ring: those are the caller's to have taken out elsewhere.
    template <typename TakeOut, typename Finish>
    [[nodiscard]] bool takeTurn(const size_t most, TakeOut&& takeOut, Finish&& finish) noexcept {
        size_t out = 0U;
        while (!taken_.value.exchange(true, std::memory_order_acq_rel)) {
            const size_t before = out;
            auto consumeOne = [&](auto& item) noexcept {
                if constexpr (std::is_void_v<decltype(takeOut(item))>) {
                    takeOut(item);
                    ++out;
                } else {
                    const size_t weight = takeOut(item);
                    out += weight == 0U ? 1U : weight;
                }
            };
            while (out < most && ring_.consume(consumeOne)) {}
            if (out > before) finish();
            taken_.value.exchange(false, std::memory_order_acq_rel);
            if (ring_.empty()) return true;
            if (out >= most) return false;
        }
        return true;
    }

    template <typename TakeOut>
    [[nodiscard]] bool takeTurn(const size_t most, TakeOut&& takeOut) noexcept {
        return takeTurn(most, std::forward<TakeOut>(takeOut), []() noexcept {});
    }

    // Waits for the turn, runs `change` with the ring to itself, gives the turn back, and then
    // takes out up to `most` items that were left meanwhile (running `finish` once per turn that
    // consumed items, and returning false when it reached `most` with more left, just as
    // takeTurn() does). For cold lifecycle paths (open, close, re-key, flush).
    template <typename Change, typename TakeOut, typename Finish>
    [[nodiscard]] bool alone(Change&& change, const size_t most, TakeOut&& takeOut,
                             Finish&& finish) {
        while (taken_.value.exchange(true, std::memory_order_acq_rel)) {
            std::this_thread::yield();
        }
        change(ring_);
        taken_.value.exchange(false, std::memory_order_acq_rel);
        if (ring_.empty()) return true;
        return takeTurn(most, std::forward<TakeOut>(takeOut), std::forward<Finish>(finish));
    }

    template <typename Change, typename TakeOut>
    [[nodiscard]] bool alone(Change&& change, const size_t most, TakeOut&& takeOut) {
        return alone(std::forward<Change>(change), most, std::forward<TakeOut>(takeOut),
                     []() noexcept {});
    }

  private:
    struct alignas(CACHE_LINE_BYTES) TurnFlag {
        std::atomic<bool> value{false};
        std::array<char, CACHE_LINE_BYTES - sizeof(std::atomic<bool>)> padding{};
    };
    static_assert(sizeof(TurnFlag) == CACHE_LINE_BYTES,
                  "taken_ occupies its own cache line disjoint from ring_");

    Ring ring_;
    TurnFlag taken_{};
};

} // namespace dish_hot
