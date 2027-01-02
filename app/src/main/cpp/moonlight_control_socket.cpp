// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "moonlight_control_socket.h"

#include <arpa/inet.h>
#include <cerrno>
#include <cstring>
#include <ctime>
#include <netinet/in.h>
#include <poll.h>
#include <sys/eventfd.h>
#include <sys/socket.h>
#include <thread>
#include <unistd.h>

namespace dish_moonlight {

namespace {

constexpr size_t kIpv4Bytes = 4U;
constexpr size_t kIpv6Bytes = 16U;
constexpr int64_t kNsPerSecond = 1'000'000'000LL;
constexpr int64_t kNsPerMs = 1'000'000LL;
constexpr uint32_t kPollIn = static_cast<uint32_t>(POLLIN);
constexpr uint32_t kPollErr = static_cast<uint32_t>(POLLERR);

int64_t monotonicNs() noexcept {
    timespec ts{};
    if (::clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;
    return static_cast<int64_t>(ts.tv_sec) * kNsPerSecond + static_cast<int64_t>(ts.tv_nsec);
}

void writeWakeToken(const int wakeFd) noexcept {
    const uint64_t one = 1U;
    const ssize_t written = ::write(wakeFd, &one, sizeof(one));
    static_cast<void>(written);
}

void drainWakeToken(const int wakeFd) noexcept {
    uint64_t value = 0U;
    const ssize_t n = ::read(wakeFd, &value, sizeof(value));
    static_cast<void>(n);
}

void clearSocketError(const int sockFd) noexcept {
    int err = 0;
    socklen_t errLen = sizeof(err);
    const int rc = ::getsockopt(sockFd, SOL_SOCKET, SO_ERROR, &err, &errLen);
    static_cast<void>(rc);
}

int readNonBlocking(const int sockFd, uint8_t* dst, const size_t cap) noexcept {
    const ssize_t n = ::recv(sockFd, dst, cap, MSG_DONTWAIT);
    if (n > 0) return static_cast<int>(n);
    if (n < 0 && errno == ECONNREFUSED) { clearSocketError(sockFd); }
    return 0;
}

void configureSocketOptions(const int sockFd, const int family) noexcept {
    const int tos = MoonlightControlSocketTable::kControlTos;
    if (family == AF_INET) {
        static_cast<void>(::setsockopt(sockFd, IPPROTO_IP, IP_TOS, &tos, sizeof(tos)));
    } else {
        static_cast<void>(::setsockopt(sockFd, IPPROTO_IPV6, IPV6_TCLASS, &tos, sizeof(tos)));
    }
    const int sndBuf = MoonlightControlSocketTable::kControlSendBufferBytes;
    static_cast<void>(::setsockopt(sockFd, SOL_SOCKET, SO_SNDBUF, &sndBuf, sizeof(sndBuf)));
#ifdef SO_BUSY_POLL
    const int busyPoll = MoonlightControlSocketTable::kControlBusyPollUs;
    static_cast<void>(::setsockopt(sockFd, SOL_SOCKET, SO_BUSY_POLL, &busyPoll, sizeof(busyPoll)));
#endif
}

bool bindLoopbackAndConnectV4(const int sockFd, const uint8_t* addrBytes,
                              const uint16_t port) noexcept {
    if (addrBytes[0] == 127U) {
        sockaddr_in local{};
        local.sin_family = AF_INET;
        local.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
        local.sin_port = 0;
        if (::bind(sockFd, reinterpret_cast<const sockaddr*>(&local), sizeof(local)) != 0) {
            return false;
        }
    }
    sockaddr_in remote{};
    remote.sin_family = AF_INET;
    remote.sin_port = htons(port);
    std::memcpy(&remote.sin_addr, addrBytes, kIpv4Bytes);
    return ::connect(sockFd, reinterpret_cast<const sockaddr*>(&remote), sizeof(remote)) == 0;
}

bool bindLoopbackAndConnectV6(const int sockFd, const uint8_t* addrBytes, const uint32_t scopeId,
                              const uint16_t port) noexcept {
    sockaddr_in6 remote{};
    remote.sin6_family = AF_INET6;
    remote.sin6_port = htons(port);
    remote.sin6_scope_id = scopeId;
    std::memcpy(&remote.sin6_addr, addrBytes, kIpv6Bytes);
    if (std::memcmp(&remote.sin6_addr, &in6addr_loopback, sizeof(in6_addr)) == 0) {
        sockaddr_in6 local{};
        local.sin6_family = AF_INET6;
        local.sin6_addr = in6addr_loopback;
        local.sin6_port = 0;
        if (::bind(sockFd, reinterpret_cast<const sockaddr*>(&local), sizeof(local)) != 0) {
            return false;
        }
    }
    return ::connect(sockFd, reinterpret_cast<const sockaddr*>(&remote), sizeof(remote)) == 0;
}

int pollSocketAndWake(const int sockFd, const int wakeFd, const int timeoutMs,
                      const std::atomic<uint64_t>& slotTag, const uint64_t expectedTag,
                      uint32_t& sockRevents, uint32_t& wakeRevents) noexcept {
    sockRevents = 0U;
    wakeRevents = 0U;
    const int64_t deadlineNs = monotonicNs() + static_cast<int64_t>(timeoutMs) * kNsPerMs;
    int remainingMs = timeoutMs;
    for (;;) {
        if (slotTag.load(std::memory_order_seq_cst) != expectedTag) return 0;
        std::array<pollfd, 2> watched{};
        watched[0].fd = sockFd;
        watched[0].events = POLLIN;
        watched[1].fd = wakeFd;
        watched[1].events = POLLIN;
        const int rc = ::poll(watched.data(), watched.size(), remainingMs);
        if (rc < 0 && errno == EINTR) {
            const int64_t leftNs = deadlineNs - monotonicNs();
            if (leftNs <= 0) return 0;
            remainingMs = static_cast<int>((leftNs + kNsPerMs - 1LL) / kNsPerMs);
            continue;
        }
        if (rc > 0) {
            sockRevents = static_cast<uint32_t>(static_cast<uint16_t>(watched[0].revents));
            wakeRevents = static_cast<uint32_t>(static_cast<uint16_t>(watched[1].revents));
        }
        return rc;
    }
}

} // namespace

MoonlightControlSocketTable::MoonlightControlSocketTable() noexcept {
    sockFds_.fill(-1);
    wakeFds_.fill(-1);
}

MoonlightControlSocketTable::~MoonlightControlSocketTable() noexcept {
    for (size_t i = 0; i < kMaxSockets; ++i) {
        if (sockFds_[i] >= 0) {
            ::close(sockFds_[i]);
            sockFds_[i] = -1;
        }
        if (wakeFds_[i] >= 0) {
            ::close(wakeFds_[i]);
            wakeFds_[i] = -1;
        }
    }
}

int32_t MoonlightControlSocketTable::open(const uint8_t* addrBytes, const size_t addrLen,
                                          const uint32_t scopeId, const uint16_t port) noexcept {
    if (addrBytes == nullptr || port == 0U || (addrLen != kIpv4Bytes && addrLen != kIpv6Bytes)) {
        return 0;
    }
    const int family = addrLen == kIpv4Bytes ? AF_INET : AF_INET6;
    const int sockFd = ::socket(family, SOCK_DGRAM | SOCK_NONBLOCK | SOCK_CLOEXEC, IPPROTO_UDP);
    if (sockFd < 0) return 0;

    configureSocketOptions(sockFd, family);
    const bool connected = addrLen == kIpv4Bytes
                               ? bindLoopbackAndConnectV4(sockFd, addrBytes, port)
                               : bindLoopbackAndConnectV6(sockFd, addrBytes, scopeId, port);
    if (!connected) {
        ::close(sockFd);
        return 0;
    }

    const int wakeFd = ::eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK);
    if (wakeFd < 0) {
        ::close(sockFd);
        return 0;
    }

    for (size_t i = 0; i < kMaxSockets; ++i) {
        uint64_t expected = kSlotFree;
        if (!tags_[i].compare_exchange_strong(expected, kSlotClaiming, std::memory_order_acq_rel)) {
            continue;
        }
        while (users_[i].load(std::memory_order_seq_cst) != 0U) { std::this_thread::yield(); }
        sockFds_[i] = sockFd;
        wakeFds_[i] = wakeFd;
        const int32_t handle = allocateHandle();
        tags_[i].store(tagOf(handle), std::memory_order_release);
        return handle;
    }

    ::close(wakeFd);
    ::close(sockFd);
    return 0;
}

int MoonlightControlSocketTable::send(const int32_t handle, const uint8_t* data,
                                      const size_t len) const noexcept {
    if (handle <= 0 || data == nullptr || len == 0U || len > kMaxDatagramBytes) return 0;
    const int idx = indexOf(handle);
    if (idx < 0) return 0;
    const auto i = static_cast<size_t>(idx);
    const uint64_t expected = tagOf(handle);
    users_[i].fetch_add(1U, std::memory_order_seq_cst);
    int result = 0;
    if (tags_[i].load(std::memory_order_seq_cst) == expected) {
        const ssize_t n = ::send(sockFds_[i], data, len, MSG_DONTWAIT | MSG_NOSIGNAL);
        if (n > 0) result = static_cast<int>(n);
    }
    users_[i].fetch_sub(1U, std::memory_order_seq_cst);
    return result;
}

int MoonlightControlSocketTable::receive(const int32_t handle, uint8_t* dst, const size_t cap,
                                         const int timeoutMs) const noexcept {
    if (handle <= 0 || dst == nullptr || cap == 0U) return 0;
    const int idx = indexOf(handle);
    if (idx < 0) return 0;
    const auto i = static_cast<size_t>(idx);
    const uint64_t expected = tagOf(handle);
    users_[i].fetch_add(1U, std::memory_order_seq_cst);
    int result = 0;
    if (tags_[i].load(std::memory_order_seq_cst) == expected) {
        const int sockFd = sockFds_[i];
        const int wakeFd = wakeFds_[i];
        result = readNonBlocking(sockFd, dst, cap);
        if (result == 0 && timeoutMs > 0) {
            uint32_t sockRevents = 0U;
            uint32_t wakeRevents = 0U;
            const int rc = pollSocketAndWake(sockFd, wakeFd, timeoutMs, tags_[i], expected,
                                             sockRevents, wakeRevents);
            if (rc > 0 && tags_[i].load(std::memory_order_seq_cst) == expected) {
                if ((wakeRevents & kPollIn) != 0U) drainWakeToken(wakeFd);
                if ((sockRevents & (kPollIn | kPollErr)) != 0U) {
                    result = readNonBlocking(sockFd, dst, cap);
                    if (result == 0 && (sockRevents & kPollErr) != 0U) clearSocketError(sockFd);
                }
            }
        }
    }
    users_[i].fetch_sub(1U, std::memory_order_seq_cst);
    return result;
}

void MoonlightControlSocketTable::wake(const int32_t handle) const noexcept {
    if (handle <= 0) return;
    const int idx = indexOf(handle);
    if (idx < 0) return;
    const auto i = static_cast<size_t>(idx);
    const uint64_t expected = tagOf(handle);
    users_[i].fetch_add(1U, std::memory_order_seq_cst);
    if (tags_[i].load(std::memory_order_seq_cst) == expected) { writeWakeToken(wakeFds_[i]); }
    users_[i].fetch_sub(1U, std::memory_order_seq_cst);
}

void MoonlightControlSocketTable::close(const int32_t handle) noexcept {
    if (handle <= 0) return;
    const int idx = indexOf(handle);
    if (idx < 0) return;
    const auto i = static_cast<size_t>(idx);
    uint64_t expected = tagOf(handle);
    if (!tags_[i].compare_exchange_strong(expected, kSlotClosing, std::memory_order_seq_cst)) {
        return;
    }
    const int wakeFd = wakeFds_[i];
    if (wakeFd >= 0) writeWakeToken(wakeFd);
    while (users_[i].load(std::memory_order_seq_cst) != 0U) { std::this_thread::yield(); }
    const int sockFd = sockFds_[i];
    sockFds_[i] = -1;
    wakeFds_[i] = -1;
    if (sockFd >= 0) ::close(sockFd);
    if (wakeFd >= 0) ::close(wakeFd);
    tags_[i].store(kSlotFree, std::memory_order_release);
}

int32_t MoonlightControlSocketTable::allocateHandle() noexcept {
    for (;;) {
        const uint32_t next = nextHandle_.fetch_add(1U, std::memory_order_relaxed) + 1U;
        const auto candidate = static_cast<int32_t>(next & 0x7FFFFFFFU);
        if (candidate > 0) return candidate;
    }
}

int MoonlightControlSocketTable::indexOf(const int32_t handle) const noexcept {
    const uint64_t tag = tagOf(handle);
    for (size_t i = 0; i < kMaxSockets; ++i) {
        if (tags_[i].load(std::memory_order_acquire) == tag) return static_cast<int>(i);
    }
    return -1;
}

} // namespace dish_moonlight
