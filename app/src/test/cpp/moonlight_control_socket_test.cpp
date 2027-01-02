// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "moonlight_control_socket.h"

#include <arpa/inet.h>
#include <gtest/gtest.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <unistd.h>

#include <array>
#include <atomic>
#include <chrono>
#include <cstring>
#include <thread>
#include <vector>

namespace {

using dish_moonlight::MoonlightControlSocketTable;

struct LoopbackPeer {
    int fd = -1;
    uint16_t port = 0;

    LoopbackPeer() {
        fd = ::socket(AF_INET, SOCK_DGRAM | SOCK_CLOEXEC, IPPROTO_UDP);
        EXPECT_GE(fd, 0);
        sockaddr_in addr{};
        addr.sin_family = AF_INET;
        addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        addr.sin_port = 0;
        EXPECT_EQ(0, ::bind(fd, reinterpret_cast<const sockaddr*>(&addr), sizeof(addr)));
        socklen_t len = sizeof(addr);
        EXPECT_EQ(0, ::getsockname(fd, reinterpret_cast<sockaddr*>(&addr), &len));
        port = ntohs(addr.sin_port);
        timeval tv{};
        tv.tv_sec = 1;
        tv.tv_usec = 0;
        ::setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    }

    ~LoopbackPeer() {
        if (fd >= 0) ::close(fd);
    }
};

constexpr std::array<uint8_t, 4> kLoopbackV4 = {127, 0, 0, 1};

TEST(MoonlightControlSocketTableTest, RoundTripsIpv4LoopbackDatagrams) {
    LoopbackPeer peer;
    MoonlightControlSocketTable table;
    const int32_t handle = table.open(kLoopbackV4.data(), kLoopbackV4.size(), 0U, peer.port);
    ASSERT_GT(handle, 0);

    std::array<uint8_t, 64> rx{};
    EXPECT_EQ(0, table.receive(handle, rx.data(), rx.size(), 0));

    const std::array<uint8_t, 5> msg = {1, 2, 3, 4, 5};
    EXPECT_EQ(5, table.send(handle, msg.data(), msg.size()));

    std::array<uint8_t, 64> peerBuf{};
    sockaddr_in clientAddr{};
    socklen_t clientLen = sizeof(clientAddr);
    const ssize_t peerRead = ::recvfrom(peer.fd, peerBuf.data(), peerBuf.size(), 0,
                                        reinterpret_cast<sockaddr*>(&clientAddr), &clientLen);
    ASSERT_EQ(5, peerRead);
    EXPECT_EQ(0, std::memcmp(peerBuf.data(), msg.data(), msg.size()));

    const std::array<uint8_t, 4> reply = {9, 8, 7, 6};
    ASSERT_EQ(4, ::sendto(peer.fd, reply.data(), reply.size(), 0,
                          reinterpret_cast<const sockaddr*>(&clientAddr), clientLen));

    const int n = table.receive(handle, rx.data(), rx.size(), 1000);
    ASSERT_EQ(4, n);
    EXPECT_EQ(0, std::memcmp(rx.data(), reply.data(), reply.size()));

    table.close(handle);
    table.close(handle); // idempotent
    EXPECT_EQ(0, table.send(handle, msg.data(), msg.size()));
    EXPECT_EQ(0, table.receive(handle, rx.data(), rx.size(), 10));
}

TEST(MoonlightControlSocketTableTest, WakeUnblocksTimedReceivePromptly) {
    LoopbackPeer peer;
    MoonlightControlSocketTable table;
    const int32_t handle = table.open(kLoopbackV4.data(), kLoopbackV4.size(), 0U, peer.port);
    ASSERT_GT(handle, 0);

    std::thread waker([&] {
        std::this_thread::sleep_for(std::chrono::milliseconds(20));
        table.wake(handle);
    });

    std::array<uint8_t, 64> rx{};
    const auto t0 = std::chrono::steady_clock::now();
    const int n = table.receive(handle, rx.data(), rx.size(), 2000);
    const auto elapsedMs =
        std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - t0)
            .count();
    waker.join();

    EXPECT_EQ(0, n);
    EXPECT_LT(elapsedMs, 500);
    table.close(handle);
}

TEST(MoonlightControlSocketTableTest, PortUnreachableClearsErrorAndDoesNotBusySpin) {
    uint16_t closedPort = 0;
    {
        LoopbackPeer ephemeral;
        closedPort = ephemeral.port;
    }
    ASSERT_GT(closedPort, 0U);

    MoonlightControlSocketTable table;
    const int32_t handle = table.open(kLoopbackV4.data(), kLoopbackV4.size(), 0U, closedPort);
    ASSERT_GT(handle, 0);

    const std::array<uint8_t, 8> payload = {0xAA, 0xBB, 0xCC, 0xDD, 1, 2, 3, 4};
    std::array<uint8_t, 64> rx{};
    for (int i = 0; i < 4; ++i) {
        static_cast<void>(table.send(handle, payload.data(), payload.size()));
        EXPECT_EQ(0, table.receive(handle, rx.data(), rx.size(), 10));
    }

    // After ICMP error is cleared, a subsequent timed receive must wait (not spin on POLLERR).
    const auto t0 = std::chrono::steady_clock::now();
    EXPECT_EQ(0, table.receive(handle, rx.data(), rx.size(), 30));
    const auto elapsedMs =
        std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::steady_clock::now() - t0)
            .count();
    EXPECT_GE(elapsedMs, 15);
    table.close(handle);
}

TEST(MoonlightControlSocketTableTest, ConcurrentCloseRacingReceiveAndSendIsRaceFree) {
    LoopbackPeer peer;
    MoonlightControlSocketTable table;

    for (int iter = 0; iter < 25; ++iter) {
        const int32_t handle = table.open(kLoopbackV4.data(), kLoopbackV4.size(), 0U, peer.port);
        ASSERT_GT(handle, 0);

        std::atomic<bool> stopSend{false};
        std::thread receiver([&] {
            std::array<uint8_t, 64> rx{};
            static_cast<void>(table.receive(handle, rx.data(), rx.size(), 500));
        });
        std::thread sender([&] {
            const std::array<uint8_t, 16> pkt{};
            while (!stopSend.load(std::memory_order_relaxed)) {
                static_cast<void>(table.send(handle, pkt.data(), pkt.size()));
            }
        });

        std::this_thread::sleep_for(std::chrono::milliseconds(2));
        std::thread closerA([&] { table.close(handle); });
        std::thread closerB([&] { table.close(handle); });
        closerA.join();
        closerB.join();
        stopSend.store(true, std::memory_order_relaxed);
        receiver.join();
        sender.join();
    }
}

TEST(MoonlightControlSocketTableTest, EnforcesCapacityAndReusesClosedSlots) {
    LoopbackPeer peer;
    MoonlightControlSocketTable table;

    std::vector<int32_t> handles;
    handles.reserve(MoonlightControlSocketTable::kMaxSockets);
    for (size_t i = 0; i < MoonlightControlSocketTable::kMaxSockets; ++i) {
        const int32_t h = table.open(kLoopbackV4.data(), kLoopbackV4.size(), 0U, peer.port);
        ASSERT_GT(h, 0);
        handles.push_back(h);
    }
    EXPECT_EQ(0, table.open(kLoopbackV4.data(), kLoopbackV4.size(), 0U, peer.port));

    for (const int32_t h : handles) table.close(h);

    const int32_t reused = table.open(kLoopbackV4.data(), kLoopbackV4.size(), 0U, peer.port);
    EXPECT_GT(reused, 0);
    table.close(reused);
}

TEST(MoonlightControlSocketTableTest, RejectsInvalidInputs) {
    MoonlightControlSocketTable table;
    EXPECT_EQ(0, table.open(nullptr, 4U, 0U, 47999U));
    EXPECT_EQ(0, table.open(kLoopbackV4.data(), 3U, 0U, 47999U));
    EXPECT_EQ(0, table.open(kLoopbackV4.data(), 4U, 0U, 0U));
    std::array<uint8_t, 8> buf{};
    EXPECT_EQ(0, table.send(0, buf.data(), buf.size()));
    EXPECT_EQ(0, table.send(-1, buf.data(), buf.size()));
    EXPECT_EQ(0, table.receive(0, buf.data(), buf.size(), 0));
    table.wake(0);
    table.close(0);
}

} // namespace
