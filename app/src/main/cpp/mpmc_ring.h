// SPDX-License-Identifier: LGPL-3.0-or-later

#pragma once

#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <thread>
#include <type_traits>

namespace dish_hot {

inline constexpr size_t CACHE_LINE_BYTES = 64;

// A bounded ring any thread may push to and pop from, without a lock (Vyukov's bounded queue: a
// cell's sequence number says whether it waits for a producer or a consumer). Items are copied in
// and out whole, so they hold no pointer whose lifetime the ring would have to manage.
template <typename T, size_t Capacity> class MpmcRing {
    static_assert(Capacity >= 2 && (Capacity & (Capacity - 1)) == 0,
                  "the capacity is a power of two");
    static_assert(std::is_trivially_copyable_v<T>, "items are copied in and out whole");

  public:
    static constexpr size_t CAPACITY = Capacity;

    MpmcRing() noexcept {
        for (size_t i = 0; i < Capacity; ++i) {
            cells_[i].sequence.store(i, std::memory_order_relaxed);
        }
    }
    MpmcRing(const MpmcRing&) = delete;
    MpmcRing& operator=(const MpmcRing&) = delete;

    // False when the ring is full.
    bool tryPush(const T& item) noexcept {
        return tryEmplace([&item](T& dst) noexcept { dst = item; });
    }

    // Zero-copy push: claims a slot and invokes `write(cell.item)` directly in place so large
    // variable-payload items only write the active prefix instead of copying the whole struct.
    template <typename Writer> bool tryEmplace(Writer&& write) noexcept {
        uint64_t pos = enqueue_.value.load(std::memory_order_relaxed);
        for (;;) {
            Cell& cell = cells_[static_cast<size_t>(pos & MASK)];
            const uint64_t sequence = cell.sequence.load(std::memory_order_acquire);
            const auto lag = static_cast<int64_t>(sequence - pos);
            if (lag < 0) return false;
            if (lag > 0) {
                pos = enqueue_.value.load(std::memory_order_relaxed);
                continue;
            }
            if (enqueue_.value.compare_exchange_weak(pos, pos + 1, std::memory_order_seq_cst,
                                                     std::memory_order_relaxed)) {
                write(cell.item);
                // Sequentially consistent so WorkerWake::notify() (Dekker StoreLoad) and
                // empty() cannot reorder ahead of publishing this cell.
                cell.sequence.store(pos + 1, std::memory_order_seq_cst);
                return true;
            }
        }
    }

    // False when the ring is empty.
    bool tryPop(T& out) noexcept {
        return tryConsume([&out](const T& src) noexcept { out = src; });
    }

    // Zero-copy pop: invokes `read(cell.item)` directly on the slot before releasing it.
    template <typename Reader> bool tryConsume(Reader&& read) noexcept {
        uint64_t pos = dequeue_.value.load(std::memory_order_relaxed);
        for (;;) {
            Cell& cell = cells_[static_cast<size_t>(pos & MASK)];
            const uint64_t sequence = cell.sequence.load(std::memory_order_acquire);
            const auto lag = static_cast<int64_t>(sequence - (pos + 1));
            if (lag < 0) return false;
            if (lag > 0) {
                pos = dequeue_.value.load(std::memory_order_relaxed);
                continue;
            }
            if (dequeue_.value.compare_exchange_weak(pos, pos + 1, std::memory_order_seq_cst,
                                                     std::memory_order_relaxed)) {
                read(cell.item);
                cell.sequence.store(pos + Capacity, std::memory_order_release);
                return true;
            }
        }
    }

    // Pushes, dropping the oldest item when the ring is full; answers how many it dropped. Once
    // one is dropped the push only waits, yielding, for the consumer that is copying the oldest
    // cell out to let it go, so a full ring never loses more than the one item.
    uint32_t pushDroppingOldest(const T& item) noexcept {
        uint32_t dropped = 0;
        while (!tryPush(item)) {
            T oldest;
            if (depth() >= Capacity && tryPop(oldest)) {
                dropped++;
                continue;
            }
            std::this_thread::yield();
        }
        return dropped;
    }

    // Pushes, yielding while the ring is full: for items that must not be lost.
    void pushWaiting(const T& item) noexcept {
        while (!tryPush(item)) std::this_thread::yield();
    }

    uint64_t pushed() const noexcept { return enqueue_.value.load(std::memory_order_seq_cst); }

    uint64_t popped() const noexcept { return dequeue_.value.load(std::memory_order_seq_cst); }

    uint64_t depth() const noexcept {
        const uint64_t head = popped();
        return pushed() - head;
    }

    // Checks whether the oldest cell is ready to be consumed rather than comparing enqueue and
    // dequeue positions: a producer stalled mid-write must not look ready to a lock-free caller.
    bool empty() const noexcept {
        const uint64_t pos = dequeue_.value.load(std::memory_order_relaxed);
        const Cell& cell = cells_[static_cast<size_t>(pos & MASK)];
        return cell.sequence.load(std::memory_order_seq_cst) != pos + 1;
    }

  private:
    static constexpr uint64_t MASK = Capacity - 1;

    struct alignas(CACHE_LINE_BYTES) Cell {
        std::atomic<uint64_t> sequence{0};
        T item{};
    };

    struct alignas(CACHE_LINE_BYTES) Position {
        std::atomic<uint64_t> value{0};
        std::array<char, CACHE_LINE_BYTES - sizeof(std::atomic<uint64_t>)> padding{};
    };
    static_assert(sizeof(Cell) % CACHE_LINE_BYTES == 0,
                  "each cell spans an integral number of cache lines");
    static_assert(sizeof(Position) == CACHE_LINE_BYTES,
                  "enqueue and dequeue positions sit on disjoint cache lines");

    std::array<Cell, Capacity> cells_{};
    Position enqueue_{};
    Position dequeue_{};
};

// Bounded multi-producer, single-consumer ring (Vyukov's) for TurnQueue: producers claim cells
// via CAS on enqueue_, while the single consumer (guarded by the turn) advances dequeue_ with a
// plain release store instead of an atomic RMW. Cells, enqueue_, and dequeue_ occupy disjoint
// 64-byte cache lines so hot single-packet transfers avoid false sharing.
template <typename T, size_t Capacity> class MpscRing {
    static_assert(Capacity >= 2 && (Capacity & (Capacity - 1)) == 0,
                  "the capacity is a power of two");
    static_assert(std::is_trivially_copyable_v<T>, "items are trivially copyable");

  public:
    static constexpr size_t CAPACITY = Capacity;

    MpscRing() noexcept {
        for (size_t i = 0; i < Capacity; ++i) {
            cells_[i].sequence.store(i, std::memory_order_relaxed);
        }
    }
    MpscRing(const MpscRing&) = delete;
    MpscRing& operator=(const MpscRing&) = delete;

    // `fill` writes directly into the claimed cell; false when the ring is full.
    template <typename Fill> [[nodiscard]] bool push(Fill&& fill) noexcept {
        uint64_t pos = enqueue_.value.load(std::memory_order_relaxed);
        for (;;) {
            Cell& cell = cells_[static_cast<size_t>(pos & MASK)];
            const uint64_t sequence = cell.sequence.load(std::memory_order_acquire);
            const auto lag = static_cast<int64_t>(sequence - pos);
            if (lag < 0) return false;
            if (lag > 0) {
                pos = enqueue_.value.load(std::memory_order_relaxed);
                continue;
            }
            if (enqueue_.value.compare_exchange_weak(pos, pos + 1, std::memory_order_seq_cst,
                                                     std::memory_order_relaxed)) {
                fill(cell.item);
                // Sequentially consistent so a following turn exchange or semaphore post cannot
                // reorder ahead of publishing this cell.
                cell.sequence.store(pos + 1, std::memory_order_seq_cst);
                return true;
            }
        }
    }

    // Consumes the oldest published cell in place and frees it afterward; false when no oldest
    // cell is published yet. Caller holds exclusive consumer ownership (e.g. TurnQueue turn).
    template <typename Use> bool consume(Use&& use) noexcept {
        const uint64_t pos = dequeue_.value.load(std::memory_order_relaxed);
        Cell& cell = cells_[static_cast<size_t>(pos & MASK)];
        if (cell.sequence.load(std::memory_order_acquire) != pos + 1) return false;
        use(cell.item);
        cell.sequence.store(pos + Capacity, std::memory_order_release);
        dequeue_.value.store(pos + 1, std::memory_order_release);
        return true;
    }

    // True when the oldest cell is not yet published. Never compares enqueue and dequeue
    // positions, so a producer stalled mid-fill cannot cause TurnQueue::takeTurn() to spin.
    bool empty() const noexcept {
        const uint64_t pos = dequeue_.value.load(std::memory_order_relaxed);
        const Cell& cell = cells_[static_cast<size_t>(pos & MASK)];
        return cell.sequence.load(std::memory_order_seq_cst) != pos + 1;
    }

  private:
    static constexpr uint64_t MASK = Capacity - 1;

    struct alignas(CACHE_LINE_BYTES) Cell {
        std::atomic<uint64_t> sequence{0};
        T item{};
    };

    struct alignas(CACHE_LINE_BYTES) Position {
        std::atomic<uint64_t> value{0};
        std::array<char, CACHE_LINE_BYTES - sizeof(std::atomic<uint64_t>)> padding{};
    };
    static_assert(sizeof(Cell) % CACHE_LINE_BYTES == 0,
                  "each cell spans an integral number of cache lines");
    static_assert(sizeof(Position) == CACHE_LINE_BYTES,
                  "enqueue and dequeue positions sit on disjoint cache lines");

    std::array<Cell, Capacity> cells_{};
    Position enqueue_{};
    Position dequeue_{};
};

} // namespace dish_hot
