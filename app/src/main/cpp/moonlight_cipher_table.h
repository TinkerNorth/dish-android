// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <thread>

#include "moonlight_crypto.h"

namespace dish_moonlight {

// Fixed-capacity lock-free slot table for pre-expanded Moonlight AES-128-GCM contexts, mirroring
// dish_usb::UsbDeviceTable. Control-stream sealing/opening runs O(1) with zero locks, zero heap
// allocations, and zero shared_ptr refcount traffic, while destroy() safely retires a slot before
// wiping keys and allowing reuse.
class MoonlightCipherTable {
  public:
    static constexpr size_t MAX_CIPHERS = 16;

    MoonlightCipherTable() noexcept = default;
    MoonlightCipherTable(const MoonlightCipherTable&) = delete;
    MoonlightCipherTable& operator=(const MoonlightCipherTable&) = delete;

    // Claims a free slot, initializes its pre-expanded AES-128 context, and returns a positive
    // handle, or 0 if all MAX_CIPHERS slots are currently occupied.
    int32_t create(const uint8_t key[AES128_KEY_BYTES]) noexcept {
        if (key == nullptr) return 0;
        for (size_t i = 0; i < MAX_CIPHERS; ++i) {
            uint64_t expected = 0;
            if (!tags_[i].compare_exchange_strong(expected, CLAIMING, std::memory_order_acq_rel)) {
                continue;
            }
            while (users_[i].load(std::memory_order_seq_cst) != 0U) { std::this_thread::yield(); }
            slots_[i].init(key);
            retired_[i].store(false, std::memory_order_relaxed);
            const int32_t handle = allocateHandle();
            tags_[i].store(tagOf(handle), std::memory_order_release);
            return handle;
        }
        return 0;
    }

    // Invokes `fn(const Aes128Context&)` while holding a lock-free active-user count on the slot,
    // returning `fallback` if the handle is invalid or retired.
    template <typename T, typename Fn>
    T use(const int32_t handle, const T fallback, Fn&& fn) const noexcept {
        if (handle <= 0) return fallback;
        const int idx = indexOf(handle);
        if (idx < 0) return fallback;
        const auto i = static_cast<size_t>(idx);
        users_[i].fetch_add(1U, std::memory_order_seq_cst);
        const bool isRetired = retired_[i].load(std::memory_order_seq_cst);
        const bool stillSame = tags_[i].load(std::memory_order_seq_cst) == tagOf(handle);
        T result = fallback;
        if (!isRetired && stillSame) { result = fn(slots_[i]); }
        users_[i].fetch_sub(1U, std::memory_order_seq_cst);
        return result;
    }

    // Retires `handle`, waits out any concurrent seal/open on the slot, wipes key material, and
    // releases the slot for reuse.
    void destroy(const int32_t handle) noexcept {
        if (handle <= 0) return;
        const int idx = indexOf(handle);
        if (idx < 0) return;
        const auto i = static_cast<size_t>(idx);
        const uint64_t expected = tagOf(handle);
        if (tags_[i].load(std::memory_order_acquire) != expected) return;
        retired_[i].store(true, std::memory_order_seq_cst);
        while (users_[i].load(std::memory_order_seq_cst) != 0U) { std::this_thread::yield(); }
        slots_[i].wipe();
        tags_[i].store(0U, std::memory_order_release);
    }

  private:
    static constexpr uint64_t CLAIMING = 1U;

    static constexpr uint64_t tagOf(const int32_t handle) noexcept {
        return (uint64_t{1} << 32U) | static_cast<uint32_t>(handle);
    }

    int32_t allocateHandle() noexcept {
        for (;;) {
            const uint32_t next = nextHandle_.fetch_add(1U, std::memory_order_relaxed) + 1U;
            const auto candidate = static_cast<int32_t>(next & 0x7FFFFFFFU);
            if (candidate > 0) return candidate;
        }
    }

    int indexOf(const int32_t handle) const noexcept {
        const uint64_t tag = tagOf(handle);
        for (size_t i = 0; i < MAX_CIPHERS; ++i) {
            if (tags_[i].load(std::memory_order_acquire) == tag) return static_cast<int>(i);
        }
        return -1;
    }

    std::atomic<uint32_t> nextHandle_{0};
    std::array<std::atomic<uint64_t>, MAX_CIPHERS> tags_{};
    mutable std::array<std::atomic<uint32_t>, MAX_CIPHERS> users_{};
    std::array<std::atomic<bool>, MAX_CIPHERS> retired_{};
    std::array<Aes128Context, MAX_CIPHERS> slots_{};
};

} // namespace dish_moonlight
