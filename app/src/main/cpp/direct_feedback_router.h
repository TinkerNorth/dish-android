// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <atomic>
#include <cstdint>

// Pure host-testable lock-free policy for Direct-USB feedback bypass on the receive thread:
// decides whether a feedback message routes directly to a claimed Direct-USB pad (skipping JNI)
// and clamps rumble duration safely.
namespace dish_direct {

// Lock-free gate mask bits:
// bit 0 = rumble, bit 1 = lightbar, bit 2 = triggerEffects, bit 3 = playerLeds, bit 4 = micLed.
inline constexpr uint32_t DIRECT_GATE_RUMBLE = 1U << 0U;
inline constexpr uint32_t DIRECT_GATE_LIGHTBAR = 1U << 1U;
inline constexpr uint32_t DIRECT_GATE_TRIGGERS = 1U << 2U;
inline constexpr uint32_t DIRECT_GATE_PLAYER_LEDS = 1U << 3U;
inline constexpr uint32_t DIRECT_GATE_MIC_LED = 1U << 4U;
inline constexpr uint32_t DIRECT_GATE_ALL_MASK = 0x1FU;

inline constexpr uint16_t DEFAULT_DIRECT_RUMBLE_MS = 250U;
inline constexpr uint16_t MAX_DIRECT_RUMBLE_MS = 5000U;

constexpr uint16_t safeDirectRumbleDurationMs(const uint16_t strong, const uint16_t weak,
                                              const uint16_t durationMs) noexcept {
    if (strong == 0U && weak == 0U) return 0U;
    if (durationMs == 0U) return DEFAULT_DIRECT_RUMBLE_MS;
    return durationMs > MAX_DIRECT_RUMBLE_MS ? MAX_DIRECT_RUMBLE_MS : durationMs;
}

class DirectFeedbackRouter {
  public:
    void setGates(const uint32_t mask) noexcept {
        gates_.store(mask & DIRECT_GATE_ALL_MASK, std::memory_order_relaxed);
    }

    uint32_t gates() const noexcept { return gates_.load(std::memory_order_relaxed); }

    bool gateEnabled(const uint32_t gateBit) const noexcept {
        return (gates_.load(std::memory_order_relaxed) & gateBit) != 0U;
    }

    // Returns the claimed Direct-USB synthetic deviceId if `gateBit` is enabled and the session's
    // controller index maps to an actively claimed Direct-USB device; otherwise 0.
    template <typename FindDevice, typename IsClaimed>
    int32_t targetDeviceFor(const int handle, const uint8_t ctrlIdx, const uint32_t gateBit,
                            FindDevice&& findDevice, IsClaimed&& isClaimed) const noexcept {
        if (!gateEnabled(gateBit)) return 0;
        const int32_t deviceId = findDevice(handle, ctrlIdx);
        if (deviceId == 0 || !isClaimed(deviceId)) return 0;
        return deviceId;
    }

  private:
    std::atomic<uint32_t> gates_{DIRECT_GATE_ALL_MASK};
};

} // namespace dish_direct
