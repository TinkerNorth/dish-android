// SPDX-License-Identifier: LGPL-3.0-or-later
//
// hotpath_latency - opt-in, on-device latency instrumentation for the USB-direct
// hot path and the heartbeat round trip. Disabled by default; every mark is a
// single relaxed atomic load when off, and lock-free + allocation-free when on,
// so the streaming path never takes a mutex or enters the heap even while
// benchmarking (InstrumentationNative.setHotPathBench(true)).
//
// Stages (see satellite tools/bench/README.md for the full chain):
//   stage 1  USB-direct hot path : markInputRead() at URB reap, markGamepadSent()
//            or recordStage1() right after the gamepad packet leaves sendto().
//   stage 2  network one-way     : shouldArmPing()/addRttSample() time the heartbeat
//            round trip on the device clock (per-session clock); one-way ~= RTT/2.
//
// Typed snapshots return microsecond percentiles for JNI/debug readout without C++ JSON building.

#pragma once

#include <stdint.h>

#include <array>
#include <atomic>
#include <cstddef>

namespace hotpath {

inline constexpr size_t kRecentSamples = 32;
inline constexpr size_t kPercentileFields = 7;

struct PercentileSummary {
    uint32_t n = 0;
    double min = 0.0;
    double p50 = 0.0;
    double p90 = 0.0;
    double p99 = 0.0;
    double max = 0.0;
    double mean = 0.0;
};

struct DeviceLatencySnapshot {
    PercentileSummary stage1;
    PercentileSummary urbGap;
};

inline void packPercentile(const PercentileSummary& s, double* const dst) noexcept {
    dst[0] = static_cast<double>(s.n);
    dst[1] = s.min;
    dst[2] = s.p50;
    dst[3] = s.p90;
    dst[4] = s.p99;
    dst[5] = s.max;
    dst[6] = s.mean;
}

void setEnabled(bool on);
bool enabled();

// stage 1 (called on the per-device USB poller thread, in order)
void markInputRead(int32_t deviceId);   // URB reaped with a fresh input report
void markGamepadSent();                 // the resulting MSG_GAMEPAD_DATA packet has left sendto()
void markGamepadSentAt(int64_t sentNs); // the same, at a time read when it left (nowMonotonicNs)

// Cross-thread stage 1: the poller claims its pending (deviceId, reapNs) when handing a gamepad
// report to the session's TX ring, and the sender thread records the sample when sendto() returns.
bool takePendingStage1(int32_t& deviceId, int64_t& reapNs);
void recordStage1(int32_t deviceId, int64_t reapNs, int64_t sentNs);

// Per-device stage-1 / inter-arrival rings, populated alongside the pooled ones.
DeviceLatencySnapshot readDeviceLatency(int32_t deviceId);
void forgetDevice(int32_t deviceId);

// One session's own round-trip window and ping/ack tally, embedded in the native Session so two
// hosts never share a window. Lock-free sliding ring of nanosecond samples.
struct RttStats {
    static constexpr size_t kWindow = 64;
    static constexpr uint64_t kEmptyNs = UINT64_MAX;

    std::array<std::atomic<uint64_t>, kWindow> ns{};
    std::atomic<uint64_t> writePos{0};
    std::atomic<uint64_t> basePos{0};
    std::atomic<uint32_t> pings{0};
    std::atomic<uint32_t> acks{0};

    RttStats() noexcept {
        for (auto& slot : ns) slot.store(kEmptyNs, std::memory_order_relaxed);
    }

    size_t sampleCount() const noexcept {
        const uint64_t end = writePos.load(std::memory_order_acquire);
        const uint64_t base = basePos.load(std::memory_order_acquire);
        if (end <= base) return 0;
        const uint64_t avail = end - base;
        return static_cast<size_t>(avail < kWindow ? avail : kWindow);
    }
};

struct SessionStatsSnapshot {
    PercentileSummary rtt;
    uint32_t pings = 0;
    uint32_t acks = 0;
    int32_t missed = 0;
    size_t recentCount = 0;
    std::array<double, kRecentSamples> recentUs{};
};

struct BenchStatsSnapshot {
    bool enabled = false;
    PercentileSummary stage1;
    PercentileSummary urbGap;
    PercentileSummary rtt;
    size_t recentCount = 0;
    std::array<double, kRecentSamples> recentUs{};
};

// stage 2 (heartbeat thread / receive thread). The ping clock lives on the Session so
// concurrent sessions can never pair one session's ping with another's ack; these keep
// the policy (in-flight guard, loss reclaim, sample validity) in one place.
int64_t nowMonotonicNs();
bool shouldArmPing(int64_t outstandingNs, int64_t atNs);
void addRttSample(RttStats* session, int64_t sentNs, int64_t atNs);
void clearRtt(RttStats& session);
SessionStatsSnapshot readSessionStats(RttStats& session, int missedAcks);

// Drops accumulated RTT samples so a probe-mode window starts fresh.
void resetRttWindow();

// Snapshot of the current window (microseconds). reset=true clears samples.
BenchStatsSnapshot readBenchStats(bool reset);

} // namespace hotpath
