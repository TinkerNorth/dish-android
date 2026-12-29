// SPDX-License-Identifier: LGPL-3.0-or-later

#pragma once

#include <cstddef>
#include <cstdint>
#include <string>

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <winsock2.h>
#include <ws2tcpip.h>
#include <sys/types.h>
#else
#include <netinet/in.h>
#include <sys/types.h>
#endif

// The socket calls a session makes, as POSIX spells them (udp_socket.cpp). A Windows host build
// supplies its own (app/src/test/cpp/udp_socket_windows.cpp) so the host tests and the bench run
// there too.
namespace dish_net {

// DSCP EF, the class Wi-Fi WMM queues as voice.
inline constexpr int kSessionTos = 0xB8;

// Room for a burst of every sender at once (input, motion, touch, mic, heartbeat) before a send
// is refused for lack of buffer space.
inline constexpr int kSessionSendBufferBytes = 256 * 1024;

// A session's UDP socket: IP_TOS, SO_BUSY_POLL and SO_SNDBUF, all best effort, and a 500 ms
// receive timeout so the receive loop wakes to notice a stop. Not connected: the satellite answers
// from whichever of its addresses its routing picks, and a connected socket drops any other.
// -1 when socket() fails.
int openSessionSocket();

void closeSocket(int sock);

// One datagram out without waiting for buffer space (MSG_DONTWAIT): the bytes sent, or -1 with
// errno set.
ssize_t sendDatagram(int sock, const uint8_t* packet, size_t len, const sockaddr_in& dest);

// One datagram in, waiting at most the receive timeout: its length, or -1 with errno set (EAGAIN
// or EWOULDBLOCK once the timeout passes).
ssize_t receiveDatagram(int sock, uint8_t* buf, size_t cap);

// Ends the socket's receiving, so a receive waiting on it returns now rather than at its timeout;
// sending is untouched.
void wakeReceiver(int sock);

// false for anything but an IPv4 literal, such as an IPv6 literal from mDNS.
bool ipv4Destination(const char* ip, int port, sockaddr_in& out);

// A UDP socket bound to INADDR_ANY:port with SO_REUSEADDR and the given receive timeout, used for
// LAN discovery beacons. Pass port == 0 for an ephemeral port (written to boundPortOut when
// non-null). Returns -1 on failure.
int openDiscoverySocket(uint16_t port, uint32_t receiveTimeoutMs, uint16_t* boundPortOut = nullptr);

// Receives one datagram along with the sender's IPv4 literal; returns bytes read, or -1 with errno
// set on timeout or error.
ssize_t receiveDatagramFrom(int sock, uint8_t* buf, size_t cap, std::string& senderIpOut);

inline ssize_t sendToSocket(void*, const int sock, const uint8_t* packet, const size_t len,
                            const sockaddr_in& dest) {
    return sendDatagram(sock, packet, len, dest);
}

// Where a session's sealed datagrams go: the socket, unless a test or the bench redirects them.
// The call is made with the session's send turn held, and errno is read right after it.
struct DatagramPort {
    using Send = ssize_t (*)(void* context, int sock, const uint8_t* packet, size_t len,
                             const sockaddr_in& dest);
    Send send = &sendToSocket;
    void* context = nullptr;
};

} // namespace dish_net
