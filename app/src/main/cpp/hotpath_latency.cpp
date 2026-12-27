// SPDX-License-Identifier: LGPL-3.0-or-later

#include "hotpath_latency.h"
#include "text_format.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <cstdint>
#include <cstdio>
#include <ctime>
#include <vector>

namespace hotpath {
namespace {

constexpr int64_t kNsPerSec = 1000000000LL;
constexpr double kNsPerUs = 1000.0;
constexpr uint64_t kEmptyNs = UINT64_MAX;

// A ping every 2 s in steady state, 4/s in probe mode: 64 samples spans ~2 min
// idle and ~16 s while the diagnostics panel probes.
constexpr size_t kRttWindow = 64;
// A ping unanswered past this is lost, not in flight (matches the ack-side cap).
constexpr int64_t kRttMaxNs = 5 * kNsPerSec;
// A stage-1 reading past this is a stalled poller, not a hot-path measurement.
constexpr int64_t kStage1MaxNs = kNsPerSec;
// Gaps above this are stream pauses (idle pad, replug), not polling jitter; recording them
// would drown the tail the metric exists to expose.
constexpr int64_t kUrbGapMaxNs = 100000000LL;
constexpr size_t kDeviceWindow = 512;
constexpr size_t kAccumulateCap = 262144;
constexpr size_t kMaxTrackedDevices = 32;
// How many raw samples the diagnostics sparkline plots.
constexpr size_t kRecentSamples = 32;

constexpr double kP50 = 0.50;
constexpr double kP90 = 0.90;
constexpr double kP99 = 0.99;
constexpr double kRoundHalfUp = 0.5;
constexpr size_t kNumberScratch = 32;
constexpr size_t kPctlScratch = 256;
constexpr size_t kTallyScratch = 64;

constexpr uint64_t kSlotFree = 0;
constexpr uint64_t kSlotClaiming = 1;

uint64_t deviceTag(const int32_t deviceId) {
    return (uint64_t{1} << 32U) | static_cast<uint32_t>(deviceId);
}

std::atomic<bool> g_enabled{false};

int64_t nowNs() {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * kNsPerSec + ts.tv_nsec;
}

// The URB-reap timestamp lives on the poller thread until either markGamepadSentAt() runs on the
// same thread or takePendingStage1() hands it to the session's TX ring.
thread_local int64_t t_reapNs = 0;
// Previous reap on the same poller thread, for the inter-arrival (jitter) ring.
thread_local int64_t t_prevReapNs = 0;
thread_local int32_t t_deviceId = 0;

// Lock-free accumulating sample array: stores up to Cap nanosecond samples without ever taking a
// lock or entering the heap on the hot path.
template <size_t Cap> class AccumulatingRing {
  public:
    AccumulatingRing() noexcept {
        for (auto& slot : slots_) slot.store(kEmptyNs, std::memory_order_relaxed);
    }

    void add(const uint64_t ns) noexcept {
        uint64_t idx = writeIdx_.load(std::memory_order_relaxed);
        while (idx < Cap) {
            if (writeIdx_.compare_exchange_weak(idx, idx + 1, std::memory_order_acq_rel,
                                                std::memory_order_relaxed)) {
                slots_[static_cast<size_t>(idx)].store(ns, std::memory_order_release);
                return;
            }
        }
    }

    void clear() noexcept {
        const uint64_t prev =
            std::min<uint64_t>(writeIdx_.exchange(0, std::memory_order_acq_rel), Cap);
        for (size_t i = 0; i < prev; ++i) slots_[i].store(kEmptyNs, std::memory_order_relaxed);
    }

    std::vector<double> snapshot(const bool clearAfter) {
        const uint64_t raw = clearAfter ? writeIdx_.exchange(0, std::memory_order_acq_rel)
                                        : writeIdx_.load(std::memory_order_acquire);
        const size_t n = static_cast<size_t>(std::min<uint64_t>(raw, Cap));
        std::vector<double> out;
        out.reserve(n);
        for (size_t i = 0; i < n; ++i) {
            const uint64_t ns = clearAfter ? slots_[i].exchange(kEmptyNs, std::memory_order_acquire)
                                           : slots_[i].load(std::memory_order_acquire);
            if (ns != kEmptyNs) out.push_back(static_cast<double>(ns) / kNsPerUs);
        }
        return out;
    }

  private:
    std::array<std::atomic<uint64_t>, Cap> slots_{};
    std::atomic<uint64_t> writeIdx_{0};
};

// Lock-free sliding ring of the latest Cap nanosecond samples (Cap must be a power of two).
template <size_t Cap> class SlidingRing {
    static_assert((Cap & (Cap - 1)) == 0, "sliding ring capacity must be a power of two");

  public:
    SlidingRing() noexcept {
        for (auto& slot : slots_) slot.store(kEmptyNs, std::memory_order_relaxed);
    }

    void add(const uint64_t ns) noexcept {
        const uint64_t pos = writePos_.fetch_add(1, std::memory_order_acq_rel);
        slots_[static_cast<size_t>(pos & (Cap - 1))].store(ns, std::memory_order_release);
    }

    void clear() noexcept {
        basePos_.store(writePos_.load(std::memory_order_acquire), std::memory_order_release);
    }

    std::vector<double> snapshot(const bool clearAfter) {
        const uint64_t end = writePos_.load(std::memory_order_acquire);
        const uint64_t base = clearAfter ? basePos_.exchange(end, std::memory_order_acq_rel)
                                         : basePos_.load(std::memory_order_acquire);
        if (end <= base) return {};
        const uint64_t avail = end - base;
        const uint64_t take = std::min<uint64_t>(avail, Cap);
        const uint64_t start = end - take;
        std::vector<double> out;
        out.reserve(static_cast<size_t>(take));
        for (uint64_t p = start; p < end; ++p) {
            const uint64_t ns =
                slots_[static_cast<size_t>(p & (Cap - 1))].load(std::memory_order_acquire);
            if (ns != kEmptyNs) out.push_back(static_cast<double>(ns) / kNsPerUs);
        }
        return out;
    }

  private:
    std::array<std::atomic<uint64_t>, Cap> slots_{};
    std::atomic<uint64_t> writePos_{0};
    std::atomic<uint64_t> basePos_{0};
};

AccumulatingRing<kAccumulateCap> g_stage1; // URB reap -> gamepad sent
SlidingRing<kRttWindow> g_rtt;             // heartbeat ping -> ack, sliding
AccumulatingRing<kAccumulateCap> g_urbGap; // URB inter-arrival gap (polling jitter)

struct DeviceSlot {
    std::atomic<uint64_t> tag{kSlotFree};
    SlidingRing<kDeviceWindow> stage1;
    SlidingRing<kDeviceWindow> urbGap;
};

std::array<DeviceSlot, kMaxTrackedDevices> g_devices{};

DeviceSlot* findDeviceSlot(const int32_t deviceId) noexcept {
    const uint64_t wanted = deviceTag(deviceId);
    for (DeviceSlot& slot : g_devices) {
        if (slot.tag.load(std::memory_order_acquire) == wanted) return &slot;
    }
    return nullptr;
}

DeviceSlot* findOrClaimDeviceSlot(const int32_t deviceId) noexcept {
    if (DeviceSlot* existing = findDeviceSlot(deviceId)) return existing;
    const uint64_t wanted = deviceTag(deviceId);
    for (DeviceSlot& slot : g_devices) {
        uint64_t expected = kSlotFree;
        if (slot.tag.compare_exchange_strong(expected, kSlotClaiming, std::memory_order_acq_rel,
                                             std::memory_order_acquire)) {
            slot.stage1.clear();
            slot.urbGap.clear();
            slot.tag.store(wanted, std::memory_order_release);
            return &slot;
        }
        if (expected == wanted) return &slot;
    }
    return nullptr;
}

void clearAllDevices() noexcept {
    for (DeviceSlot& slot : g_devices) {
        uint64_t cur = slot.tag.load(std::memory_order_acquire);
        if (cur <= kSlotClaiming) continue;
        if (slot.tag.compare_exchange_strong(cur, kSlotClaiming, std::memory_order_acq_rel,
                                             std::memory_order_acquire)) {
            slot.stage1.clear();
            slot.urbGap.clear();
            slot.tag.store(kSlotFree, std::memory_order_release);
        }
    }
}

void copyDeviceRings(const int32_t deviceId, std::vector<double>& stage1,
                     std::vector<double>& gap) {
    DeviceSlot* const slot = findDeviceSlot(deviceId);
    if (slot == nullptr) return;
    stage1 = slot->stage1.snapshot(false);
    gap = slot->urbGap.snapshot(false);
}

std::vector<double> rttWindowInOrder(RttStats& session) {
    const uint64_t end = session.writePos.load(std::memory_order_acquire);
    const uint64_t base = session.basePos.load(std::memory_order_acquire);
    if (end <= base) return {};
    const uint64_t avail = end - base;
    const uint64_t take = std::min<uint64_t>(avail, RttStats::kWindow);
    const uint64_t start = end - take;
    std::vector<double> ordered;
    ordered.reserve(static_cast<size_t>(take));
    for (uint64_t p = start; p < end; ++p) {
        const uint64_t sampleNs =
            session.ns[static_cast<size_t>(p % RttStats::kWindow)].load(std::memory_order_acquire);
        if (sampleNs != RttStats::kEmptyNs) {
            ordered.push_back(static_cast<double>(sampleNs) / kNsPerUs);
        }
    }
    return ordered;
}

// Appends the newest samples as a JSON array, oldest first. The sparkline wants recent shape
// rather than an aggregate, so these go out raw.
void appendRecentSamples(std::string& out, const char* name, const double* us, const size_t n) {
    const size_t take = std::min(n, kRecentSamples);
    const size_t first = n - take;
    out += '\"';
    out += name;
    out += "\":[";
    for (size_t i = first; i < n; i++) {
        if (i != first) out += ',';
        dish_text::appendFormatted<kNumberScratch>(out, "%.0f", us[i]);
    }
    out += ']';
}

// The sample at rank p of a sorted window, the rank rounded half up.
double percentileAt(const std::vector<double>& sorted, const double p) {
    const size_t last = sorted.size() - 1;
    const auto rank = static_cast<size_t>(p * static_cast<double>(last) + kRoundHalfUp);
    return sorted[std::min(rank, last)];
}

void appendPctlValues(std::string& out, const char* name, std::vector<double> v) {
    if (v.empty()) {
        dish_text::appendFormatted<kPctlScratch>(out, "\"%s\":{\"n\":0}", name);
        return;
    }
    std::sort(v.begin(), v.end());
    double sum = 0;
    for (const double x : v) sum += x;
    const double mean = sum / (double)v.size();
    dish_text::appendFormatted<kPctlScratch>(
        out,
        "\"%s\":{\"n\":%zu,\"min\":%.2f,\"p50\":%.2f,\"p90\":%.2f,\"p99\":%.2f,"
        "\"max\":%.2f,\"mean\":%.2f}",
        name, v.size(), v.front(), percentileAt(v, kP50), percentileAt(v, kP90),
        percentileAt(v, kP99), v.back(), mean);
}

template <typename RingT>
void appendPctl(std::string& out, const char* name, RingT& r, const bool reset) {
    appendPctlValues(out, name, r.snapshot(reset));
}

} // namespace

void setEnabled(const bool on) {
    const bool was = g_enabled.exchange(on, std::memory_order_relaxed);
    const bool isAFreshArm = on && !was;
    if (!isAFreshArm) return;
    g_stage1.clear();
    g_rtt.clear();
    g_urbGap.clear();
    clearAllDevices();
}

bool enabled() { return g_enabled.load(std::memory_order_relaxed); }

void markInputRead(const int32_t deviceId) {
    if (!g_enabled.load(std::memory_order_relaxed)) return;
    const int64_t now = nowNs();
    const bool hasAPreviousReap = t_prevReapNs != 0;
    const bool isTheSameDevice = t_deviceId == deviceId;
    if (hasAPreviousReap && isTheSameDevice) {
        const int64_t diffNs = now - t_prevReapNs;
        if (diffNs >= 0 && diffNs < kUrbGapMaxNs) {
            const auto sampleNs = static_cast<uint64_t>(diffNs);
            g_urbGap.add(sampleNs);
            if (DeviceSlot* const slot = findOrClaimDeviceSlot(deviceId)) {
                slot->urbGap.add(sampleNs);
            }
        }
    }
    t_deviceId = deviceId;
    t_prevReapNs = now;
    t_reapNs = now;
}

bool takePendingStage1(int32_t& deviceId, int64_t& reapNs) {
    if (!g_enabled.load(std::memory_order_relaxed) || t_reapNs == 0) return false;
    deviceId = t_deviceId;
    reapNs = t_reapNs;
    t_reapNs = 0;
    return true;
}

void recordStage1(const int32_t deviceId, const int64_t reapNs, const int64_t sentNs) {
    if (!g_enabled.load(std::memory_order_relaxed) || reapNs == 0) return;
    const int64_t diffNs = sentNs - reapNs;
    if (diffNs < 0 || diffNs >= kStage1MaxNs) return;
    const auto sampleNs = static_cast<uint64_t>(diffNs);
    g_stage1.add(sampleNs);
    if (DeviceSlot* const slot = findOrClaimDeviceSlot(deviceId)) { slot->stage1.add(sampleNs); }
}

void markGamepadSent() { markGamepadSentAt(nowNs()); }

void markGamepadSentAt(const int64_t sentNs) {
    int32_t deviceId = 0;
    int64_t reapNs = 0;
    if (!takePendingStage1(deviceId, reapNs)) return;
    recordStage1(deviceId, reapNs, sentNs);
}

std::string deviceLatencyJson(const int32_t deviceId) {
    std::vector<double> stage1;
    std::vector<double> gap;
    copyDeviceRings(deviceId, stage1, gap);

    std::string out = "{";
    appendPctlValues(out, "stage1_hotpath_us", std::move(stage1));
    out += ',';
    appendPctlValues(out, "urb_gap_us", std::move(gap));
    out += '}';
    return out;
}

void forgetDevice(const int32_t deviceId) {
    const uint64_t wanted = deviceTag(deviceId);
    for (DeviceSlot& slot : g_devices) {
        uint64_t expected = wanted;
        if (slot.tag.compare_exchange_strong(expected, kSlotClaiming, std::memory_order_acq_rel,
                                             std::memory_order_acquire)) {
            slot.stage1.clear();
            slot.urbGap.clear();
            slot.tag.store(kSlotFree, std::memory_order_release);
            return;
        }
    }
}

int64_t nowMonotonicNs() { return nowNs(); }

bool shouldArmPing(const int64_t outstandingNs, const int64_t atNs) {
    const bool nothingInFlight = outstandingNs == 0;
    const bool theFlightIsLost = atNs - outstandingNs >= kRttMaxNs;
    return nothingInFlight || theFlightIsLost;
}

void addRttSample(RttStats* session, const int64_t sentNs, const int64_t atNs) {
    if (!g_enabled.load(std::memory_order_relaxed)) return;
    const int64_t diffNs = atNs - sentNs;
    if (diffNs < 0 || diffNs >= kRttMaxNs) return;
    const auto sampleNs = static_cast<uint64_t>(diffNs);
    g_rtt.add(sampleNs);
    if (session == nullptr) return;
    const uint64_t pos = session->writePos.fetch_add(1, std::memory_order_acq_rel);
    session->ns[static_cast<size_t>(pos % RttStats::kWindow)].store(sampleNs,
                                                                    std::memory_order_release);
}

void clearRtt(RttStats& session) {
    session.basePos.store(session.writePos.load(std::memory_order_acquire),
                          std::memory_order_release);
}

std::string sessionStatsJson(RttStats& session, const int missedAcks) {
    std::vector<double> ordered = rttWindowInOrder(session);
    std::string out = "{";
    appendRecentSamples(out, "rtt_recent_us", ordered.data(), ordered.size());
    out += ',';
    appendPctlValues(out, "rtt_us", std::move(ordered));
    dish_text::appendFormatted<kTallyScratch>(out, ",\"pings\":%u,\"acks\":%u,\"missed\":%d}",
                                              session.pings.load(std::memory_order_relaxed),
                                              session.acks.load(std::memory_order_relaxed),
                                              missedAcks);
    return out;
}

void resetRttWindow() { g_rtt.clear(); }

std::string statsJson(const bool reset) {
    std::string out = "{\"enabled\":";
    out += enabled() ? "true" : "false";
    out += ',';
    appendPctl(out, "stage1_hotpath_us", g_stage1, reset);
    out += ',';
    appendPctl(out, "urb_gap_us", g_urbGap, reset);
    out += ',';
    const std::vector<double> recent = g_rtt.snapshot(false);
    appendRecentSamples(out, "rtt_recent_us", recent.data(), recent.size());
    out += ',';
    appendPctl(out, "rtt_us", g_rtt, reset);
    out += '}';
    return out;
}

} // namespace hotpath
