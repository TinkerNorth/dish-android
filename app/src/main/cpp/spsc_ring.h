// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <algorithm>
#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <type_traits>

namespace dish_hot {

// A bounded ring between exactly one producing thread and one consuming thread: no lock, no retry,
// and neither side ever waits for the other. The positions only grow; each side writes its own.
// They are read and written seq_cst, so a WorkerWake over the ring never misses an item.
template <typename T, size_t Capacity> class SpscRing {
    static_assert(Capacity >= 2 && (Capacity & (Capacity - 1)) == 0,
                  "the capacity is a power of two");
    static_assert(std::is_trivially_copyable_v<T>, "items are copied in and out whole");

  public:
    static constexpr size_t CAPACITY = Capacity;

    SpscRing() noexcept = default;
    SpscRing(const SpscRing&) = delete;
    SpscRing& operator=(const SpscRing&) = delete;

    // The producer's side. A full ring takes nothing.
    bool tryPush(const T& item) noexcept {
        const uint64_t head = pushed_.load(std::memory_order_relaxed);
        if (head - popped_.load(std::memory_order_acquire) == Capacity) return false;
        cells_[static_cast<size_t>(head & MASK)] = item;
        pushed_.store(head + 1, std::memory_order_seq_cst);
        return true;
    }

    // Pushes as many of `count` items as fit, and answers how many.
    size_t push(const T* items, const size_t count) noexcept {
        const uint64_t head = pushed_.load(std::memory_order_relaxed);
        const uint64_t tail = popped_.load(std::memory_order_acquire);
        const size_t room = Capacity - static_cast<size_t>(head - tail);
        const size_t n = std::min(count, room);
        const size_t at = static_cast<size_t>(head & MASK);
        const size_t first = std::min(n, Capacity - at);
        std::copy_n(items, first, cells_.data() + at);
        std::copy_n(items + first, n - first, cells_.data());
        pushed_.store(head + n, std::memory_order_seq_cst);
        return n;
    }

    // The consumer's side. False when the ring is empty.
    bool tryPop(T& out) noexcept {
        const uint64_t tail = popped_.load(std::memory_order_relaxed);
        if (tail == pushed_.load(std::memory_order_acquire)) return false;
        out = cells_[static_cast<size_t>(tail & MASK)];
        popped_.store(tail + 1, std::memory_order_seq_cst);
        return true;
    }

    size_t pop(T* out, const size_t count) noexcept {
        const uint64_t tail = popped_.load(std::memory_order_relaxed);
        const uint64_t head = pushed_.load(std::memory_order_acquire);
        const size_t n = std::min(count, static_cast<size_t>(head - tail));
        const size_t at = static_cast<size_t>(tail & MASK);
        const size_t first = std::min(n, Capacity - at);
        std::copy_n(cells_.data() + at, first, out);
        std::copy_n(cells_.data(), n - first, out + first);
        popped_.store(tail + n, std::memory_order_seq_cst);
        return n;
    }

    // Either side, or a third as an estimate.
    size_t depth() const noexcept {
        const uint64_t tail = popped_.load(std::memory_order_seq_cst);
        return static_cast<size_t>(pushed_.load(std::memory_order_seq_cst) - tail);
    }
    bool empty() const noexcept { return depth() == 0; }

  private:
    static constexpr uint64_t MASK = Capacity - 1;
    static constexpr size_t LINE = 64;

    std::array<T, Capacity> cells_{};
    alignas(LINE) std::atomic<uint64_t> pushed_{0};
    alignas(LINE) std::atomic<uint64_t> popped_{0};
};

} // namespace dish_hot
