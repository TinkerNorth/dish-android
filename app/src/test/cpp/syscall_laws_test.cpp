// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.
//
// What a report costs the thread that made it, in system calls, and that the overflow sender
// thread sleeps at 0 Hz when uncontended. A seccomp user-notif filter stops the producer thread at
// every system call until the test has counted it and let it continue. Excluded from sanitizer,
// fuzz, and cross-compiled qemu builds whose runtimes issue syscalls of their own or cannot install
// SECCOMP_FILTER_FLAG_NEW_LISTENER.

#include <gtest/gtest.h>
#include <sodium.h>

#include <linux/filter.h>
#include <linux/seccomp.h>
#include <poll.h>
#include <sys/ioctl.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <unistd.h>

#include <atomic>
#include <cerrno>
#include <chrono>
#include <cstdint>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <functional>
#include <optional>
#include <set>
#include <string>
#include <thread>
#include <utility>
#include <vector>

#include "audio_codec.h"
#include "fake_satellite.h"
#include "recording_sinks.h"
#include "send_path.h"
#include "session_table.h"
#include "wire_encoders.h"

namespace {

struct Calls {
    int sendto = 0;
    std::set<int> others;
};

constexpr int kNotYet = -2;
constexpr int kRefused = -1;
constexpr uint8_t kToken[4] = {0x11, 0x22, 0x33, 0x44};

// Stops the calling thread at every system call from here on; returns the notification listener fd.
int stopAtEverySystemCall() {
    sock_filter tell = BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_USER_NOTIF);
    const sock_fprog filter{1, &tell};
    if (::prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0) return kRefused;
    return static_cast<int>(::syscall(__NR_seccomp, SECCOMP_SET_MODE_FILTER,
                                      SECCOMP_FILTER_FLAG_NEW_LISTENER, &filter));
}

// Runs `work` on a thread of its own and counts every system call made while `working` is true.
// Retries poll() on EINTR and closes the listener fd BEFORE worker.join() so an early exit never
// deadlocks a worker paused inside SECCOMP_RET_USER_NOTIF (B4).
std::optional<Calls> systemCallsOf(const std::function<void()>& work) {
    std::atomic<int> listener{kNotYet};
    std::atomic<bool> working{false};
    std::thread worker([&] {
        listener.store(stopAtEverySystemCall(), std::memory_order_release);
        working.store(true, std::memory_order_release);
        work();
        working.store(false, std::memory_order_release);
    });
    while (listener.load(std::memory_order_acquire) == kNotYet) std::this_thread::yield();
    const int fd = listener.load(std::memory_order_acquire);
    if (fd < 0) {
        worker.join();
        return std::nullopt;
    }

    Calls calls;
    bool failed = false;
    for (;;) {
        pollfd next{fd, POLLIN, 0};
        const int ready = ::poll(&next, 1, -1);
        if (ready < 0) {
            if (errno == EINTR) continue;
            failed = true;
            break;
        }
        if (ready == 0) continue;
        const auto revents = static_cast<unsigned>(next.revents);
        if ((revents & static_cast<unsigned>(POLLIN)) == 0U) break;

        seccomp_notif call{};
        if (::ioctl(fd, SECCOMP_IOCTL_NOTIF_RECV, &call) != 0) {
            if (errno == EINTR || errno == ENOENT) continue;
            failed = true;
            break;
        }
        if (working.load(std::memory_order_acquire)) {
            if (call.data.nr == __NR_sendto) {
                ++calls.sendto;
            } else {
                calls.others.insert(call.data.nr);
            }
        }
        seccomp_notif_resp goOn{};
        goOn.id = call.id;
        goOn.flags = SECCOMP_USER_NOTIF_FLAG_CONTINUE;
        if (::ioctl(fd, SECCOMP_IOCTL_NOTIF_SEND, &goOn) != 0 && errno != ENOENT) {
            failed = true;
            break;
        }
    }
    // Close listener fd BEFORE joining so any paused worker syscall is unblocked by the kernel.
    ::close(fd);
    worker.join();
    if (failed) return std::nullopt;
    return calls;
}

bool requireCallsOrSkip(const std::optional<Calls>& calls, Calls& out) {
    if (!calls.has_value()) {
        if (std::getenv("CI") != nullptr) {
            ADD_FAILURE() << "seccomp user-notif syscall law failed under CI";
            return false;
        }
        return false;
    }
    out = *calls;
    return true;
}

std::set<std::string> threadsNow() {
    std::set<std::string> ids;
    for (const auto& entry : std::filesystem::directory_iterator("/proc/self/task")) {
        ids.insert(entry.path().filename().string());
    }
    return ids;
}

long timesSwitchedOut(const std::string& tid) {
    std::ifstream status("/proc/self/task/" + tid + "/status");
    long total = 0;
    for (std::string line; std::getline(status, line);) {
        if (line.find("ctxt_switches:") == std::string::npos) continue;
        total += std::stol(line.substr(line.find(':') + 1));
    }
    return total;
}

template <typename Pred> bool waitSoon(const Pred& pred) {
    const auto deadline = std::chrono::steady_clock::now() + std::chrono::seconds(5);
    while (!pred()) {
        if (std::chrono::steady_clock::now() > deadline) return false;
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
    return true;
}

class SyscallLaws : public ::testing::Test {
  protected:
    static void SetUpTestSuite() { ASSERT_GE(sodium_init(), 0); }
};

} // namespace

TEST_F(SyscallLaws, Law1_IdleReportCostsOneSendtoAndNoOtherSyscall) {
    fake_satellite::Peer peer;
    dish_session::SessionTable table;
    const int handle = table.open("127.0.0.1", peer.port());
    ASSERT_GT(handle, 0);
    const dish_session::SessionRef session = table.find(handle);
    uint8_t key[32];
    for (size_t i = 0; i < sizeof(key); ++i) key[i] = static_cast<uint8_t>(0x42U + i);
    dish_session::setConnectionParams(session, kToken, key, 4);

    // Pre-warm lazy Opus encoder once so steady-state mic frames allocate nothing.
    const int16_t silence[dish_audio::AUDIO_FRAME_SAMPLES] = {};
    ASSERT_TRUE(dish_send::sendMicFrame(session, 0, silence));

    constexpr int kRounds = 40;
    constexpr int kReportsPerRound = 4;
    const auto calls = systemCallsOf([&] {
        for (int i = 0; i < kRounds; ++i) {
            dish_send::XUSB_REPORT report{};
            report.sThumbLX = static_cast<int16_t>(i);
            dish_send::sendGamepadReport(session, 0, report, 0);
            dish_send::sendMotion(
                session, 0,
                dish_send::MotionSample{{static_cast<int16_t>(i), 0, 0}, {0, 0, 0}, 1000U});
            gamepad::TouchpadState touch{};
            touch.f0Active = true;
            touch.f0Id = 1;
            touch.f0X = static_cast<int16_t>(i);
            dish_send::sendTouchpadFrame(session, 0, touch, false, false, 1U, 0);
            dish_send::sendMicFrame(session, 0, silence);
        }
    });
    table.close(handle);

    Calls observed;
    if (!requireCallsOrSkip(calls, observed)) {
        if (std::getenv("CI") == nullptr) {
            GTEST_SKIP() << "kernel does not support SECCOMP_RET_USER_NOTIF";
        }
        return;
    }
    EXPECT_TRUE(observed.others.empty());
    EXPECT_EQ(observed.sendto, kRounds * kReportsPerRound);
}

TEST_F(SyscallLaws, Law2_ContendedReportsMakeZeroSyscallsAndAllLeave) {
    dish_session::SessionTable table;
    const int handle = table.open("127.0.0.1", 9);
    ASSERT_GT(handle, 0);
    const dish_session::SessionRef session = table.find(handle);
    uint8_t key[32];
    for (size_t i = 0; i < sizeof(key); ++i) key[i] = static_cast<uint8_t>(0x55U + i);
    dish_session::setConnectionParams(session, kToken, key, 4);

    // Pre-warm lazy Opus encoder before parking the turn holder.
    const int16_t silence[dish_audio::AUDIO_FRAME_SAMPLES] = {};
    ASSERT_TRUE(dish_send::sendMicFrame(session, 0, silence));

    recording::HeldPort held;
    held.attachTo(*session);
    held.holdNext();

    std::thread holder([&] {
        dish_send::XUSB_REPORT report{};
        report.wButtons = 1;
        EXPECT_TRUE(dish_send::sendGamepadReport(session, 0, report, 0));
    });
    ASSERT_TRUE(held.waitUntilHolding());

    // Keep burst strictly below ring capacity (256) so every report is accepted without drops.
    constexpr int kRounds = 40;
    constexpr int kReportsPerRound = 4;
    const auto calls = systemCallsOf([&] {
        for (int i = 0; i < kRounds; ++i) {
            dish_send::XUSB_REPORT report{};
            report.sThumbLX = static_cast<int16_t>(i);
            dish_send::sendGamepadReport(session, 0, report, 0);
            dish_send::sendMotion(
                session, 0,
                dish_send::MotionSample{{static_cast<int16_t>(i), 0, 0}, {0, 0, 0}, 1000U});
            gamepad::TouchpadState touch{};
            touch.f0Active = true;
            touch.f0Id = 1;
            touch.f0X = static_cast<int16_t>(i);
            dish_send::sendTouchpadFrame(session, 0, touch, false, false, 1U, 0);
            dish_send::sendMicFrame(session, 0, silence);
        }
    });

    held.letGo();
    holder.join();
    session->flushTx();
    const std::vector<recording::Bytes> delivered = held.taken();
    table.close(handle);

    Calls observed;
    if (!requireCallsOrSkip(calls, observed)) {
        if (std::getenv("CI") == nullptr) {
            GTEST_SKIP() << "kernel does not support SECCOMP_RET_USER_NOTIF";
        }
        return;
    }
    EXPECT_EQ(observed.sendto, 0);
    EXPECT_TRUE(observed.others.empty());
    EXPECT_EQ(delivered.size(), static_cast<size_t>(1 + kRounds * kReportsPerRound));
}

TEST_F(SyscallLaws, Law3_ThreeDatagramBatchCostsThreeSendtosAndNoOtherSyscall) {
    fake_satellite::Peer peer;
    dish_session::SessionTable table;
    const int handle = table.open("127.0.0.1", peer.port());
    ASSERT_GT(handle, 0);
    const dish_session::SessionRef session = table.find(handle);
    uint8_t key[32];
    for (size_t i = 0; i < sizeof(key); ++i) key[i] = static_cast<uint8_t>(0x66U + i);
    dish_session::setConnectionParams(session, kToken, key, 4);

    constexpr int kBatches = 30;
    const auto calls = systemCallsOf([&] {
        for (int i = 0; i < kBatches; ++i) {
            dish_send::Framed batch[3];
            dish_send::XUSB_REPORT report{};
            report.sThumbLX = static_cast<int16_t>(i);
            dish_send::frameGamepadReport(batch[0], 4, 0, report, 0);
            dish_send::frameMotion(
                batch[1], 0,
                dish_send::MotionSample{{static_cast<int16_t>(i), 0, 0}, {0, 0, 0}, 1000U});
            gamepad::TouchpadState touch{};
            touch.f0Active = true;
            touch.f0Id = 1;
            touch.f0X = static_cast<int16_t>(i);
            dish_send::frameTouchpad(batch[2], 4, 0, touch, false, false, 1U, 0);
            EXPECT_EQ(dish_send::sendFramed(session, batch, 3), 3u);
        }
    });
    table.close(handle);

    Calls observed;
    if (!requireCallsOrSkip(calls, observed)) {
        if (std::getenv("CI") == nullptr) {
            GTEST_SKIP() << "kernel does not support SECCOMP_RET_USER_NOTIF";
        }
        return;
    }
    EXPECT_TRUE(observed.others.empty());
    EXPECT_EQ(observed.sendto, kBatches * 3);
}

TEST_F(SyscallLaws, Law4_SenderThreadSleepsAtZeroWakeupsWhenUncontendedAndOnRekey) {
    dish_session::SessionTable table;
    uint8_t key1[32];
    uint8_t key2[32];
    for (size_t i = 0; i < 32; ++i) {
        key1[i] = static_cast<uint8_t>(0x10U + i);
        key2[i] = static_cast<uint8_t>(0x90U + i);
    }

    // First cycle with a burst to prove close() drains surplus handover tokens before re-open.
    {
        const int h0 = table.open("127.0.0.1", 9);
        ASSERT_GT(h0, 0);
        const dish_session::SessionRef s0 = table.find(h0);
        recording::Port port;
        port.attachTo(*s0);
        dish_session::setConnectionParams(s0, kToken, key1, 4);
        for (int i = 0; i < 24; ++i) {
            EXPECT_TRUE(dish_send::sendDeferred(s0, dish_wire::MSG_HEARTBEAT_PING, nullptr, 0));
        }
        table.close(h0);
        EXPECT_FALSE(s0->tx->tryConsumeHandOver());
    }

    const auto before = threadsNow();
    const int handle = table.open("127.0.0.1", 9);
    ASSERT_GT(handle, 0);
    const dish_session::SessionRef session = table.find(handle);
    recording::Port port;
    port.attachTo(*session);
    dish_session::setConnectionParams(session, kToken, key1, 4);

    std::string senderTid;
    for (const std::string& id : threadsNow()) {
        if (before.count(id) == 0) senderTid = id;
    }
    ASSERT_FALSE(senderTid.empty());

    long asleepAt = -1;
    ASSERT_TRUE(waitSoon([&] {
        const long prev = std::exchange(asleepAt, timesSwitchedOut(senderTid));
        std::this_thread::sleep_for(std::chrono::milliseconds(20));
        return asleepAt > 0 && asleepAt == prev;
    }));

    // 500 uncontended direct sends + 200 ms idle sleep must cause zero sender-thread wakeups.
    for (int i = 0; i < 500; ++i) {
        dish_send::XUSB_REPORT report{};
        report.wButtons = static_cast<uint16_t>(i & 0xFFFF);
        ASSERT_TRUE(dish_send::sendGamepadReport(session, 0, report, 0));
    }
    std::this_thread::sleep_for(std::chrono::milliseconds(200));
    EXPECT_EQ(timesSwitchedOut(senderTid), asleepAt);

    // Leave >kMostPerCall stale items in the ring, then re-key: rekey() discards them in alone()
    // without waking the overflow sender thread (B2).
    const uint32_t oldEpoch = session->currentSessionEpoch();
    for (size_t i = 0; i < dish_session::SessionTxQueue::kMostPerCall * 3; ++i) {
        ASSERT_TRUE(session->tx->leave([oldEpoch](dish_session::TxItem& item) noexcept {
            item.sessionEpoch = oldEpoch;
            item.audioEpoch = 0U;
            item.count = 1;
            item.flags = 0;
            item.meta[0] = dish_session::TxFrameMeta{0, 4, dish_wire::MSG_HEARTBEAT_PING, 0, 0};
            item.data[0] = 0x00;
            item.data[1] = 0x02;
            item.data[2] = 0x00;
            item.data[3] = 0x00;
        }));
    }
    dish_session::setConnectionParams(session, kToken, key2, 4);
    std::this_thread::sleep_for(std::chrono::milliseconds(100));
    EXPECT_EQ(timesSwitchedOut(senderTid), asleepAt);

    table.close(handle);
}
