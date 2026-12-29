// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// hotpath_latency (hotpath_latency.{h,cpp}): the opt-in bench that times the USB-direct hot path
// and the heartbeat round trip, and the ping policy the heartbeat thread asks. Its windows are
// process-wide, so every case arms it fresh; the URB clock is thread-local, so every case that
// touches it first parks this thread on a known device.
#include "hotpath_latency.h"

#include <gtest/gtest.h>

#include <chrono>
#include <cstdint>
#include <thread>
#include <vector>

namespace {

using hotpath::BenchStatsSnapshot;
using hotpath::DeviceLatencySnapshot;
using hotpath::PercentileSummary;
using hotpath::RttStats;
using hotpath::SessionStatsSnapshot;

constexpr int64_t kNsPerUs = 1000;
constexpr int64_t kNsPerSec = 1000000000;
// A ping unanswered past this is lost, not in flight (hotpath_latency.cpp kRttMaxNs).
constexpr int64_t kRttMaxNs = 5 * kNsPerSec;
constexpr int64_t kSentNs = 10 * kNsPerSec;
constexpr int32_t kDeviceA = 1;
constexpr int32_t kDeviceB = 2;
constexpr int32_t kNeverSeenDevice = 999;
constexpr size_t kSessionWindow = RttStats::kWindow;
constexpr size_t kPooledRttWindow = 64;
constexpr size_t kAccumulateCap = 262144;
// Comfortably past the 100 ms stream-pause ceiling on URB gaps.
constexpr int kPastTheStreamPauseCeilingMs = 120;

void armFresh() {
    hotpath::setEnabled(false);
    hotpath::setEnabled(true);
}

// Leaves this thread's URB clock pointing at `deviceId` with no send pending, then clears every
// window: what a poller thread looks like between two reports.
void primeThread(const int32_t deviceId) {
    hotpath::setEnabled(true);
    hotpath::markInputRead(deviceId);
    hotpath::markGamepadSent();
    armFresh();
}

void addRttMicros(RttStats* session, const int64_t us) {
    hotpath::addRttSample(session, kSentNs, kSentNs + us * kNsPerUs);
}

std::vector<double> recentOf(const SessionStatsSnapshot& snap) {
    return {snap.recentUs.begin(), snap.recentUs.begin() + static_cast<std::ptrdiff_t>(snap.recentCount)};
}

std::vector<double> recentOf(const BenchStatsSnapshot& snap) {
    return {snap.recentUs.begin(), snap.recentUs.begin() + static_cast<std::ptrdiff_t>(snap.recentCount)};
}

std::vector<double> ascendingDoubles(const int first, const int last) {
    std::vector<double> out;
    for (int v = first; v <= last; v++) out.push_back(static_cast<double>(v));
    return out;
}

void expectSummary(const PercentileSummary& s, const uint32_t n, const double min,
                   const double p50, const double p90, const double p99, const double max,
                   const double mean) {
    EXPECT_EQ(s.n, n);
    EXPECT_DOUBLE_EQ(s.min, min);
    EXPECT_DOUBLE_EQ(s.p50, p50);
    EXPECT_DOUBLE_EQ(s.p90, p90);
    EXPECT_DOUBLE_EQ(s.p99, p99);
    EXPECT_DOUBLE_EQ(s.max, max);
    EXPECT_DOUBLE_EQ(s.mean, mean);
}

} // namespace

// ---- stage 2: the ping policy ---------------------------------------------------------------

TEST(ShouldArmPing, NothingOutstandingArms) { EXPECT_TRUE(hotpath::shouldArmPing(0, kSentNs)); }

TEST(ShouldArmPing, APingInFlightInsideTheLossWindowHolds) {
    EXPECT_FALSE(hotpath::shouldArmPing(kSentNs, kSentNs));
    EXPECT_FALSE(hotpath::shouldArmPing(kSentNs, kSentNs + kRttMaxNs - 1));
}

TEST(ShouldArmPing, APingPastTheLossWindowIsReclaimed) {
    EXPECT_TRUE(hotpath::shouldArmPing(kSentNs, kSentNs + kRttMaxNs));
}

TEST(NowMonotonicNs, NeverRunsBackwards) {
    const int64_t first = hotpath::nowMonotonicNs();
    const int64_t second = hotpath::nowMonotonicNs();
    EXPECT_GT(first, 0);
    EXPECT_GE(second, first);
}

// ---- stage 2: the round-trip samples --------------------------------------------------------

TEST(AddRttSample, DisabledRecordsNothing) {
    hotpath::setEnabled(false);
    RttStats session;
    addRttMicros(&session, 10);
    EXPECT_EQ(hotpath::readSessionStats(session, 0).rtt.n, 0u);
}

TEST(AddRttSample, NegativeAndOverlongSamplesAreDropped) {
    armFresh();
    RttStats session;
    hotpath::addRttSample(&session, kSentNs, kSentNs - 1);
    hotpath::addRttSample(&session, kSentNs, kSentNs + kRttMaxNs);
    EXPECT_EQ(hotpath::readSessionStats(session, 0).rtt.n, 0u);
    hotpath::addRttSample(&session, kSentNs, kSentNs + kRttMaxNs - kNsPerUs);
    EXPECT_EQ(hotpath::readSessionStats(session, 0).rtt.n, 1u);
}

TEST(AddRttSample, ANullSessionStillFeedsThePooledWindow) {
    armFresh();
    hotpath::addRttSample(nullptr, kSentNs, kSentNs + 10 * kNsPerUs);
    EXPECT_EQ(hotpath::readBenchStats(false).rtt.n, 1u);
}

TEST(AddRttSample, TheSessionRingWrapsAtSixtyFourAndKeepsTheNewest) {
    armFresh();
    RttStats session;
    for (size_t i = 1; i <= kSessionWindow + 1; i++) addRttMicros(&session, (int64_t)i);
    const SessionStatsSnapshot snap = hotpath::readSessionStats(session, 0);
    expectSummary(snap.rtt, 64, 2.0, 34.0, 59.0, 64.0, 65.0, 33.5);
    EXPECT_EQ(recentOf(snap), ascendingDoubles(34, 65));
}

TEST(RttWindow, UnrollsOldestFirstBeforeAndAfterWrapping) {
    armFresh();
    RttStats session;
    addRttMicros(&session, 10);
    addRttMicros(&session, 30);
    addRttMicros(&session, 20);
    EXPECT_EQ(recentOf(hotpath::readSessionStats(session, 0)), (std::vector<double>{10, 30, 20}));

    for (size_t i = 0; i < kSessionWindow; i++) addRttMicros(&session, 100 + (int64_t)i);
    EXPECT_EQ(recentOf(hotpath::readSessionStats(session, 0)), ascendingDoubles(132, 163));
}

TEST(ReadSessionStats, EmptyWindowReportsNZero) {
    RttStats session;
    const SessionStatsSnapshot snap = hotpath::readSessionStats(session, 0);
    EXPECT_EQ(snap.rtt.n, 0u);
    EXPECT_EQ(snap.recentCount, 0u);
    EXPECT_EQ(snap.pings, 0u);
    EXPECT_EQ(snap.acks, 0u);
    EXPECT_EQ(snap.missed, 0);
}

TEST(ReadSessionStats, PingsAcksAndMissedRideAlong) {
    RttStats session;
    session.pings.store(7);
    session.acks.store(5);
    const SessionStatsSnapshot snap = hotpath::readSessionStats(session, 2);
    EXPECT_EQ(snap.pings, 7u);
    EXPECT_EQ(snap.acks, 5u);
    EXPECT_EQ(snap.missed, 2);
}

TEST(ClearRtt, DropsTheSamplesButNotTheTallies) {
    armFresh();
    RttStats session;
    session.pings.store(3);
    addRttMicros(&session, 10);
    hotpath::clearRtt(session);
    const SessionStatsSnapshot snap = hotpath::readSessionStats(session, 0);
    EXPECT_EQ(snap.rtt.n, 0u);
    EXPECT_EQ(snap.recentCount, 0u);
    EXPECT_EQ(snap.pings, 3u);
}

// ---- percentiles ----------------------------------------------------------------------------

TEST(Percentiles, P50OfAnOddCountIsTheMiddle) {
    armFresh();
    RttStats session;
    addRttMicros(&session, 30);
    addRttMicros(&session, 10);
    addRttMicros(&session, 20);
    expectSummary(hotpath::readSessionStats(session, 0).rtt, 3, 10.0, 20.0, 30.0, 30.0, 30.0, 20.0);
}

TEST(Percentiles, P99OfOneSampleIsThatSample) {
    armFresh();
    RttStats session;
    addRttMicros(&session, 42);
    expectSummary(hotpath::readSessionStats(session, 0).rtt, 1, 42.0, 42.0, 42.0, 42.0, 42.0, 42.0);
}

TEST(Percentiles, TheRankRoundsHalfUp) {
    armFresh();
    RttStats session;
    addRttMicros(&session, 10);
    addRttMicros(&session, 20);
    expectSummary(hotpath::readSessionStats(session, 0).rtt, 2, 10.0, 20.0, 20.0, 20.0, 20.0, 15.0);
}

// ---- the pooled readout ---------------------------------------------------------------------

TEST(ReadBenchStats, DisabledReportsEnabledFalse) {
    hotpath::setEnabled(false);
    EXPECT_FALSE(hotpath::readBenchStats(false).enabled);
}

TEST(ReadBenchStats, ArmedListsTheThreeEmptyWindows) {
    armFresh();
    const BenchStatsSnapshot snap = hotpath::readBenchStats(false);
    EXPECT_TRUE(snap.enabled);
    EXPECT_EQ(snap.stage1.n, 0u);
    EXPECT_EQ(snap.urbGap.n, 0u);
    EXPECT_EQ(snap.rtt.n, 0u);
    EXPECT_EQ(snap.recentCount, 0u);
}

TEST(ReadBenchStats, ResetClearsAfterReporting) {
    armFresh();
    hotpath::addRttSample(nullptr, kSentNs, kSentNs + 10 * kNsPerUs);
    EXPECT_EQ(hotpath::readBenchStats(true).rtt.n, 1u);
    EXPECT_EQ(hotpath::readBenchStats(false).rtt.n, 0u);
}

TEST(ReadBenchStats, TheRecentSamplesAreTakenBeforeTheResetClearsThem) {
    armFresh();
    hotpath::addRttSample(nullptr, kSentNs, kSentNs + 10 * kNsPerUs);
    hotpath::addRttSample(nullptr, kSentNs, kSentNs + 20 * kNsPerUs);
    const BenchStatsSnapshot snap = hotpath::readBenchStats(true);
    EXPECT_EQ(recentOf(snap), (std::vector<double>{10, 20}));
    EXPECT_EQ(snap.rtt.n, 2u);
}

TEST(ResetRttWindow, ClearsOnlyThePooledRttRing) {
    primeThread(kDeviceA);
    hotpath::markInputRead(kDeviceA);
    hotpath::markGamepadSent();
    hotpath::addRttSample(nullptr, kSentNs, kSentNs + 10 * kNsPerUs);
    hotpath::resetRttWindow();
    const BenchStatsSnapshot snap = hotpath::readBenchStats(false);
    EXPECT_EQ(snap.rtt.n, 0u);
    EXPECT_EQ(snap.stage1.n, 1u);
}

TEST(Ring, TheSlidingRttWindowKeepsTheLastSixtyFour) {
    armFresh();
    for (size_t i = 1; i <= kPooledRttWindow + 6; i++) {
        hotpath::addRttSample(nullptr, kSentNs, kSentNs + (int64_t)i * kNsPerUs);
    }
    const BenchStatsSnapshot snap = hotpath::readBenchStats(false);
    expectSummary(snap.rtt, 64, 7.0, 39.0, 64.0, 69.0, 70.0, 38.5);
    EXPECT_EQ(recentOf(snap), ascendingDoubles(39, 70));
}

// ---- stage 1: the URB clock -----------------------------------------------------------------

TEST(MarkGamepadSent, WithoutAPriorInputReadRecordsNothing) {
    primeThread(kDeviceA);
    hotpath::markGamepadSent();
    EXPECT_EQ(hotpath::readBenchStats(false).stage1.n, 0u);
    EXPECT_EQ(hotpath::readDeviceLatency(kDeviceA).stage1.n, 0u);
}

TEST(MarkGamepadSent, AfterAnInputReadRecordsOneStageOneSample) {
    primeThread(kDeviceA);
    hotpath::markInputRead(kDeviceA);
    hotpath::markGamepadSent();
    EXPECT_EQ(hotpath::readBenchStats(false).stage1.n, 1u);
    EXPECT_EQ(hotpath::readDeviceLatency(kDeviceA).stage1.n, 1u);
}

TEST(MarkGamepadSent, ASecondSendForTheSameReadRecordsNothing) {
    primeThread(kDeviceA);
    hotpath::markInputRead(kDeviceA);
    hotpath::markGamepadSent();
    hotpath::markGamepadSent();
    EXPECT_EQ(hotpath::readBenchStats(false).stage1.n, 1u);
}

// A sender that read the clock as the report left sendto closes the window at that time, not at
// the later moment it gets round to the mark.
TEST(MarkGamepadSent, AtATimeClosesTheWindowAtThatTime) {
    constexpr int64_t kLaterUs = 500;
    primeThread(kDeviceA);
    hotpath::markInputRead(kDeviceA);
    const int64_t sentNs = hotpath::nowMonotonicNs() + kLaterUs * kNsPerUs;
    hotpath::markGamepadSentAt(sentNs);
    const PercentileSummary window = hotpath::readBenchStats(false).stage1;
    ASSERT_EQ(window.n, 1u);
    EXPECT_GE(window.min, static_cast<double>(kLaterUs));
}

TEST(MarkGamepadSent, DisabledRecordsNothing) {
    primeThread(kDeviceA);
    hotpath::setEnabled(false);
    hotpath::markInputRead(kDeviceA);
    hotpath::markGamepadSent();
    EXPECT_EQ(hotpath::readBenchStats(false).stage1.n, 0u);
}

TEST(MarkInputRead, EachConsecutiveReadOnTheSameDeviceRecordsAGap) {
    primeThread(kDeviceA);
    hotpath::markInputRead(kDeviceA);
    EXPECT_EQ(hotpath::readBenchStats(false).urbGap.n, 1u);
    hotpath::markInputRead(kDeviceA);
    EXPECT_EQ(hotpath::readBenchStats(false).urbGap.n, 2u);
    EXPECT_EQ(hotpath::readDeviceLatency(kDeviceA).urbGap.n, 2u);
}

TEST(MarkInputRead, ADeviceChangeDoesNotRecordAGap) {
    primeThread(kDeviceA);
    hotpath::markInputRead(kDeviceB);
    EXPECT_EQ(hotpath::readBenchStats(false).urbGap.n, 0u);
    hotpath::markInputRead(kDeviceB);
    EXPECT_EQ(hotpath::readBenchStats(false).urbGap.n, 1u);
    EXPECT_EQ(hotpath::readDeviceLatency(kDeviceB).urbGap.n, 1u);
    EXPECT_EQ(hotpath::readDeviceLatency(kDeviceA).urbGap.n, 0u);
}

TEST(MarkInputRead, AGapAboveTheStreamPauseCeilingIsNotRecorded) {
    primeThread(kDeviceA);
    std::this_thread::sleep_for(std::chrono::milliseconds(kPastTheStreamPauseCeilingMs));
    hotpath::markInputRead(kDeviceA);
    EXPECT_EQ(hotpath::readBenchStats(false).urbGap.n, 0u);
}

TEST(Ring, TheAccumulatingWindowStopsAtItsCap) {
    primeThread(kDeviceA);
    for (size_t i = 0; i < kAccumulateCap + 1; i++) {
        hotpath::markInputRead(kDeviceA);
        hotpath::markGamepadSent();
    }
    EXPECT_EQ(hotpath::readBenchStats(false).stage1.n, static_cast<uint32_t>(kAccumulateCap));
}

// ---- arming and the per-device rings --------------------------------------------------------

TEST(SetEnabled, ArmingClearsEveryWindowSoAnIdleStretchSinceLaunchIsNotBlendedIn) {
    primeThread(kDeviceA);
    hotpath::markInputRead(kDeviceA);
    hotpath::markGamepadSent();
    hotpath::markInputRead(kDeviceA);
    hotpath::addRttSample(nullptr, kSentNs, kSentNs + 10 * kNsPerUs);
    const BenchStatsSnapshot before = hotpath::readBenchStats(false);
    ASSERT_EQ(before.stage1.n, 1u);
    ASSERT_EQ(before.urbGap.n, 2u);
    ASSERT_EQ(before.rtt.n, 1u);
    ASSERT_EQ(hotpath::readDeviceLatency(kDeviceA).urbGap.n, 2u);

    hotpath::setEnabled(false);
    hotpath::setEnabled(true);

    const BenchStatsSnapshot after = hotpath::readBenchStats(false);
    EXPECT_EQ(after.stage1.n, 0u);
    EXPECT_EQ(after.urbGap.n, 0u);
    EXPECT_EQ(after.rtt.n, 0u);
    const DeviceLatencySnapshot dev = hotpath::readDeviceLatency(kDeviceA);
    EXPECT_EQ(dev.stage1.n, 0u);
    EXPECT_EQ(dev.urbGap.n, 0u);
}

TEST(SetEnabled, ArmingWhileAlreadyArmedKeepsTheWindow) {
    armFresh();
    hotpath::addRttSample(nullptr, kSentNs, kSentNs + 10 * kNsPerUs);
    hotpath::setEnabled(true);
    EXPECT_EQ(hotpath::readBenchStats(false).rtt.n, 1u);
}

TEST(SetEnabled, DisarmingKeepsTheWindowForTheDump) {
    armFresh();
    hotpath::addRttSample(nullptr, kSentNs, kSentNs + 10 * kNsPerUs);
    hotpath::setEnabled(false);
    const BenchStatsSnapshot snap = hotpath::readBenchStats(false);
    EXPECT_FALSE(snap.enabled);
    EXPECT_EQ(snap.rtt.n, 1u);
}

TEST(ReadDeviceLatency, AnUnknownDeviceReadsAsNoSamples) {
    armFresh();
    const DeviceLatencySnapshot snap = hotpath::readDeviceLatency(kNeverSeenDevice);
    EXPECT_EQ(snap.stage1.n, 0u);
    EXPECT_EQ(snap.urbGap.n, 0u);
}

TEST(ForgetDevice, DropsOnlyThatDevicesRings) {
    primeThread(kDeviceA);
    hotpath::markInputRead(kDeviceA);
    hotpath::markGamepadSent();
    hotpath::markInputRead(kDeviceB);
    hotpath::markGamepadSent();
    hotpath::forgetDevice(kDeviceA);
    EXPECT_EQ(hotpath::readDeviceLatency(kDeviceA).stage1.n, 0u);
    EXPECT_EQ(hotpath::readDeviceLatency(kDeviceB).stage1.n, 1u);
}
