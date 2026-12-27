// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "media_socket.h"

#include <cerrno>
#include <cstring>

#include <poll.h>
#include <sys/eventfd.h>
#include <unistd.h>

#include "log_port.h"

namespace dish_screen {

namespace {

constexpr uint64_t US_PER_SECOND = 1'000'000;
constexpr long NS_PER_US = 1000;

void setOption(const int sock, const int level, const int name, const int value, const char* what) {
    if (setsockopt(sock, level, name, &value, sizeof(value)) == 0) return;
    dish_log::info("media socket: %s not taken (non-fatal): %s", what, strerror(errno));
}

} // namespace

int openMediaSocket() {
    const int sock = socket(AF_INET, SOCK_DGRAM | SOCK_CLOEXEC | SOCK_NONBLOCK, IPPROTO_UDP);
    if (sock < 0) {
        dish_log::error("media socket: socket() failed: %s", strerror(errno));
        return -1;
    }
    setOption(sock, IPPROTO_IP, IP_TOS, MEDIA_TOS, "IP_TOS");
    setOption(sock, IPPROTO_IP, IP_MTU_DISCOVER, IP_PMTUDISC_DO, "IP_MTU_DISCOVER");
    setOption(sock, SOL_SOCKET, SO_RCVBUF, MEDIA_RECEIVE_BUFFER_BYTES, "SO_RCVBUF");
#ifdef SO_BUSY_POLL
    setOption(sock, SOL_SOCKET, SO_BUSY_POLL, MEDIA_BUSY_POLL_US, "SO_BUSY_POLL");
#endif
    sockaddr_in any{};
    any.sin_family = AF_INET;
    any.sin_addr.s_addr = htonl(INADDR_ANY);
    if (bind(sock, reinterpret_cast<const sockaddr*>(&any), sizeof(any)) != 0) {
        dish_log::error("media socket: bind() failed: %s", strerror(errno));
        close(sock);
        return -1;
    }
    return sock;
}

uint16_t mediaSocketPort(const int sock) {
    sockaddr_in bound{};
    socklen_t len = sizeof(bound);
    if (getsockname(sock, reinterpret_cast<sockaddr*>(&bound), &len) != 0) return 0;
    return ntohs(bound.sin_port);
}

DatagramBatch::DatagramBatch() noexcept {
    for (size_t i = 0; i < MESSAGES; ++i) {
        vectors_[i].iov_base = buffers_[i].data();
        vectors_[i].iov_len = BUFFER_BYTES;
        headers_[i].msg_hdr.msg_iov = &vectors_[i];
        headers_[i].msg_hdr.msg_iovlen = 1;
    }
}

size_t DatagramBatch::read(const int sock) noexcept {
    const int count = recvmmsg(sock, headers_.data(), MESSAGES, MSG_DONTWAIT, nullptr);
    return count > 0 ? static_cast<size_t>(count) : 0;
}

bool waitForMedia(const int sock, const int wake, const uint64_t waitUs) noexcept {
    std::array<pollfd, 2> watched{};
    watched[0].fd = sock;
    watched[0].events = POLLIN;
    watched[1].fd = wake;
    watched[1].events = POLLIN;
    timespec timeout{};
    timeout.tv_sec = static_cast<time_t>(waitUs / US_PER_SECOND);
    timeout.tv_nsec = static_cast<long>(waitUs % US_PER_SECOND) * NS_PER_US;
    const timespec* limit = waitUs == UINT64_MAX ? nullptr : &timeout;
    if (ppoll(watched.data(), watched.size(), limit, nullptr) <= 0) return false;
    if (watched[1].revents == 0) return false;
    uint64_t written = 0;
    return ::read(wake, &written, sizeof(written)) == sizeof(written);
}

int openWake() { return eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK); }

void writeWake(const int wake) noexcept {
    const uint64_t one = 1;
    // Full means it is already awake.
    const ssize_t written = write(wake, &one, sizeof(one));
    static_cast<void>(written);
}

} // namespace dish_screen
