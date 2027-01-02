// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>

namespace dish_moonlight {

// Lock-free, allocation-free, POSIX non-blocking UDP control socket table for Moonlight ENet
// direct calling-thread sends (X-19).
//
// Routing Android control UDP I/O through non-blocking POSIX ::send(..., MSG_DONTWAIT) / ::recv()
// / ::poll() + eventfd bypasses AOSP's Java DatagramDispatcher -> BlockGuard.onNetwork() check so
// UI-thread inputs (virtual gamepad, on-screen touch/pen, virtual mouse, keyboard) send directly on
// the calling thread without triggering NetworkOnMainThreadException in release builds or
// StrictMode stack-trace storms in debug builds.
class MoonlightControlSocketTable {
  public:
    static constexpr size_t kMaxSockets = 16;
    static constexpr size_t kMaxDatagramBytes = 4096;
    static constexpr int kControlTos = 0xB8;
    static constexpr int kControlSendBufferBytes = 256 * 1024;
    static constexpr int kControlBusyPollUs = 50;

    MoonlightControlSocketTable() noexcept;
    ~MoonlightControlSocketTable() noexcept;
    MoonlightControlSocketTable(const MoonlightControlSocketTable&) = delete;
    MoonlightControlSocketTable& operator=(const MoonlightControlSocketTable&) = delete;

    // Opens a connected non-blocking UDP socket (IPv4 if addrLen == 4, IPv6 if addrLen == 16) plus
    // a sticky non-blocking eventfd wake descriptor. Returns a positive handle, or 0 on failure
    // (closing any partially opened FDs before returning).
    int32_t open(const uint8_t* addrBytes, size_t addrLen, uint32_t scopeId,
                 uint16_t port) noexcept;

    // Non-blocking send (MSG_DONTWAIT | MSG_NOSIGNAL). Returns bytes written (> 0) or 0 on
    // closed handle / transient socket error (EAGAIN, ECONNREFUSED, ENETUNREACH, etc.).
    int send(int32_t handle, const uint8_t* data, size_t len) const noexcept;

    // Non-blocking immediate read when timeoutMs <= 0, or poll(sockFd, wakeFd, timeoutMs) wait
    // followed by non-blocking read. Returns bytes received (> 0), or 0 on timeout, wake, close,
    // or transient ICMP Port Unreachable (clearing SO_ERROR so poll never busy-spins).
    int receive(int32_t handle, uint8_t* dst, size_t cap, int timeoutMs) const noexcept;

    // Sticky non-blocking wake for any thread currently blocked in receive().
    void wake(int32_t handle) const noexcept;

    // Idempotent, ABA-safe close: atomically transitions slot state from LIVE -> CLOSING, wakes
    // any blocked receive(), waits out in-flight users, closes both FDs, and releases the slot.
    void close(int32_t handle) noexcept;

  private:
    static constexpr uint64_t kSlotFree = 0U;
    static constexpr uint64_t kSlotClaiming = 1U;
    static constexpr uint64_t kSlotClosing = 2U;

    static constexpr uint64_t tagOf(const int32_t handle) noexcept {
        return (uint64_t{1} << 32U) | static_cast<uint32_t>(handle);
    }

    int32_t allocateHandle() noexcept;
    int indexOf(int32_t handle) const noexcept;

    std::atomic<uint32_t> nextHandle_{0};
    std::array<std::atomic<uint64_t>, kMaxSockets> tags_{};
    mutable std::array<std::atomic<uint32_t>, kMaxSockets> users_{};
    std::array<int, kMaxSockets> sockFds_{};
    std::array<int, kMaxSockets> wakeFds_{};
};

} // namespace dish_moonlight
