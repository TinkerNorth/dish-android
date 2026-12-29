// SPDX-License-Identifier: LGPL-3.0-or-later

#include "udp_socket.h"

#include <arpa/inet.h>
#include <errno.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <unistd.h>

#include "log_port.h"

namespace dish_net {

int openSessionSocket() {
    const int sock = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
    if (sock < 0) {
        dish_log::error("socket() failed");
        return -1;
    }

    const int tos = kSessionTos;
    if (setsockopt(sock, IPPROTO_IP, IP_TOS, &tos, sizeof(tos)) < 0) {
        dish_log::info("IP_TOS not supported (non-fatal): %s", strerror(errno));
    }

#ifdef SO_BUSY_POLL
    const int busyPoll = 50;
    if (setsockopt(sock, SOL_SOCKET, SO_BUSY_POLL, &busyPoll, sizeof(busyPoll)) < 0) {
        dish_log::info("SO_BUSY_POLL not supported (non-fatal): %s", strerror(errno));
    }
#endif

    const int sendBuffer = kSessionSendBufferBytes;
    if (setsockopt(sock, SOL_SOCKET, SO_SNDBUF, &sendBuffer, sizeof(sendBuffer)) < 0) {
        dish_log::info("SO_SNDBUF not taken (non-fatal): %s", strerror(errno));
    }

    const struct timeval rtv = {0, 500000};
    setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, &rtv, sizeof(rtv));
    return sock;
}

void closeSocket(const int sock) { close(sock); }

ssize_t sendDatagram(const int sock, const uint8_t* packet, const size_t len,
                     const sockaddr_in& dest) {
    // MSG_DONTWAIT: a blocking sendto was observed to stall 1.5s during Wi-Fi power-save
    // transitions.
    return sendto(sock, packet, len, MSG_DONTWAIT, (const struct sockaddr*)&dest, sizeof(dest));
}

ssize_t receiveDatagram(const int sock, uint8_t* buf, const size_t cap) {
    struct sockaddr_in from = {};
    socklen_t fl = sizeof(from);
    return recvfrom(sock, buf, cap, 0, (struct sockaddr*)&from, &fl);
}

// On an unconnected UDP socket Linux answers ENOTCONN but still marks the receive side shut and
// wakes the waiting recvfrom, which then returns 0.
void wakeReceiver(const int sock) { shutdown(sock, SHUT_RD); }

bool ipv4Destination(const char* ip, const int port, sockaddr_in& out) {
    out.sin_family = AF_INET;
    out.sin_port = htons((uint16_t)port);
    return inet_pton(AF_INET, ip, &out.sin_addr) == 1;
}

int openDiscoverySocket(const uint16_t port, const uint32_t receiveTimeoutMs,
                        uint16_t* const boundPortOut) {
    if (boundPortOut != nullptr) *boundPortOut = 0;
    const int sock = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
    if (sock < 0) return -1;
    const int reuse = 1;
    setsockopt(sock, SOL_SOCKET, SO_REUSEADDR, &reuse, sizeof(reuse));
    sockaddr_in bindAddr{};
    bindAddr.sin_family = AF_INET;
    bindAddr.sin_port = htons(port);
    bindAddr.sin_addr.s_addr = htonl(INADDR_ANY);
    if (bind(sock, reinterpret_cast<const sockaddr*>(&bindAddr), sizeof(bindAddr)) < 0) {
        dish_log::error("discovery bind() failed: %s", strerror(errno));
        close(sock);
        return -1;
    }
    if (boundPortOut != nullptr) {
        sockaddr_in bound{};
        socklen_t len = sizeof(bound);
        if (getsockname(sock, reinterpret_cast<sockaddr*>(&bound), &len) == 0) {
            *boundPortOut = ntohs(bound.sin_port);
        }
    }
    const timeval tv{static_cast<time_t>(receiveTimeoutMs / 1000U),
                     static_cast<suseconds_t>((receiveTimeoutMs % 1000U) * 1000U)};
    setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    return sock;
}

ssize_t receiveDatagramFrom(const int sock, uint8_t* const buf, const size_t cap,
                            std::string& senderIpOut) {
    senderIpOut.clear();
    sockaddr_in from{};
    socklen_t fl = sizeof(from);
    const ssize_t n = recvfrom(sock, buf, cap, 0, reinterpret_cast<sockaddr*>(&from), &fl);
    if (n > 0) {
        char ip[INET_ADDRSTRLEN] = {};
        if (inet_ntop(AF_INET, &from.sin_addr, ip, sizeof(ip)) != nullptr) {
            senderIpOut.assign(ip);
        }
    }
    return n;
}

} // namespace dish_net
