// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <limits>
#include <memory>
#include <mutex>
#include <thread>
#include <utility>

#include "tracked_mutex.h"

namespace dish_screen {

// Fixed-capacity lock-free reader table for open native media viewers (ScreenViewer and
// MoonlightMediaViewer). Cold lifecycle mutations (add/find/remove) serialize under mutex_, while
// hot 60 Hz reads (readWith) access the active viewer directly via atomic slot tags and an
// active-reader count with ZERO locks and ZERO shared_ptr refcount writes.
template <typename ViewerT, size_t MaxSlots = 16> class ViewerTable {
  public:
    static constexpr size_t MAX_VIEWERS = MaxSlots;

    explicit ViewerTable(const char* const mutexName = "viewer.table") : mutex_(mutexName) {}

    ViewerTable(const ViewerTable&) = delete;
    ViewerTable& operator=(const ViewerTable&) = delete;

    int32_t add(std::shared_ptr<ViewerT> viewer) {
        if (!viewer) return 0;
        const std::lock_guard<TrackedMutex> lock(mutex_);
        for (size_t i = 0; i < MAX_VIEWERS; ++i) {
            if (tags_[i].load(std::memory_order_relaxed) != 0U) continue;
            while (users_[i].load(std::memory_order_seq_cst) != 0U) { std::this_thread::yield(); }
            const int32_t handle = nextFreeHandleLocked();
            if (++slotGen_[i] == 0U) slotGen_[i] = 1U;
            slots_[i] = std::move(viewer);
            retired_[i].store(false, std::memory_order_seq_cst);
            tags_[i].store(packTag(slotGen_[i], handle), std::memory_order_seq_cst);
            return handle;
        }
        return 0;
    }

    int32_t add(std::unique_ptr<ViewerT> viewer) {
        return add(std::shared_ptr<ViewerT>(std::move(viewer)));
    }

    std::shared_ptr<ViewerT> find(const int32_t handle) const {
        if (handle <= 0) return nullptr;
        const std::lock_guard<TrackedMutex> lock(mutex_);
        const int idx = indexOf(handle);
        if (idx < 0 || retired_[static_cast<size_t>(idx)].load(std::memory_order_relaxed)) {
            return nullptr;
        }
        return slots_[static_cast<size_t>(idx)];
    }

    // Lock-free reader access (0 locks, 0 shared_ptr refcount updates). Invokes `fn(ViewerT&)`
    // while holding an active-user pin on the slot so concurrent remove() waits before destroying
    // the viewer. Conditionally noexcept so throwing callbacks unwind cleanly without terminating.
    // Returns `fallback` when handle is invalid or closed.
    template <typename R, typename ReadFn>
    R readWith(const int32_t handle, const R fallback, ReadFn&& fn) const
        noexcept(noexcept(fn(*slots_[0]))) {
        if (handle <= 0) return fallback;
        uint64_t expectedTag = 0;
        const int idx = findSlot(handle, expectedTag);
        if (idx < 0) return fallback;
        const auto i = static_cast<size_t>(idx);
        users_[i].fetch_add(1U, std::memory_order_seq_cst);
        const bool ok = !retired_[i].load(std::memory_order_seq_cst) &&
                        tags_[i].load(std::memory_order_seq_cst) == expectedTag;
        if (!ok) {
            users_[i].fetch_sub(1U, std::memory_order_seq_cst);
            return fallback;
        }
        struct UserPin {
            std::atomic<uint32_t>& counter;
            ~UserPin() noexcept { counter.fetch_sub(1U, std::memory_order_seq_cst); }
        } const pin{users_[i]};
        return fn(*slots_[i]);
    }

    // Marks the handle retired, drains any in-flight lock-free readers, clears the slot tag, and
    // releases the viewer outside the table mutex.
    void remove(const int32_t handle) {
        if (handle <= 0) return;
        std::shared_ptr<ViewerT> dropped;
        {
            const std::lock_guard<TrackedMutex> lock(mutex_);
            const int idx = indexOf(handle);
            if (idx < 0) return;
            const auto i = static_cast<size_t>(idx);
            retired_[i].store(true, std::memory_order_seq_cst);
            while (users_[i].load(std::memory_order_seq_cst) != 0U) { std::this_thread::yield(); }
            dropped = std::move(slots_[i]);
            tags_[i].store(0U, std::memory_order_seq_cst);
        }
        dropped.reset();
    }

  private:
    static constexpr uint64_t packTag(const uint32_t generation, const int32_t handle) noexcept {
        return (static_cast<uint64_t>(generation) << 32U) | static_cast<uint32_t>(handle);
    }

    int findSlot(const int32_t handle, uint64_t& matchedTag) const noexcept {
        const auto target = static_cast<uint32_t>(handle);
        for (size_t i = 0; i < MAX_VIEWERS; ++i) {
            const uint64_t tag = tags_[i].load(std::memory_order_acquire);
            if (tag != 0U && static_cast<uint32_t>(tag & 0xFFFF'FFFFULL) == target) {
                matchedTag = tag;
                return static_cast<int>(i);
            }
        }
        return -1;
    }

    int indexOf(const int32_t handle) const noexcept {
        uint64_t ignored = 0;
        return findSlot(handle, ignored);
    }

    int32_t nextFreeHandleLocked() noexcept {
        for (;;) {
            last_ = last_ == std::numeric_limits<int32_t>::max() ? 1 : last_ + 1;
            if (indexOf(last_) < 0) return last_;
        }
    }

    mutable TrackedMutex mutex_;
    std::array<std::atomic<uint64_t>, MAX_VIEWERS> tags_{};
    std::array<uint32_t, MAX_VIEWERS> slotGen_{};
    mutable std::array<std::atomic<uint32_t>, MAX_VIEWERS> users_{};
    std::array<std::atomic<bool>, MAX_VIEWERS> retired_{};
    std::array<std::shared_ptr<ViewerT>, MAX_VIEWERS> slots_{};
    int32_t last_ = 0;
};

} // namespace dish_screen
