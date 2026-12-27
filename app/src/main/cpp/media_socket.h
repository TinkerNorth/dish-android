// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>

#include <netinet/in.h>
#include <sys/socket.h>
#include <sys/uio.h>

#include "screen_wire.h"

// The media lane's socket. Linux only, as Android is: it reads in batches and sleeps on two things
// at once.
namespace dish_screen {

// DSCP AF41, the class Wi-Fi queues as video.
inline constexpr int MEDIA_TOS = 0x88;
// What is asked for. The kernel gives what its own limit allows.
inline constexpr int MEDIA_RECEIVE_BUFFER_BYTES = 4 * 1024 * 1024;
// Best-effort kernel busy-poll window (microseconds) before sleeping on the media socket.
inline constexpr int MEDIA_BUSY_POLL_US = 50;

// An IPv4 socket on a port of its own, marked AF41, never fragmenting. -1 when there is none.
int openMediaSocket();

// The port the socket is bound to; 0 when it cannot be read.
uint16_t mediaSocketPort(int sock);

// One read's worth of datagrams, each in a buffer of its own.
class DatagramBatch {
  public:
    static constexpr size_t MESSAGES = 32;

    DatagramBatch() noexcept;
    DatagramBatch(const DatagramBatch&) = delete;
    DatagramBatch& operator=(const DatagramBatch&) = delete;

    // Takes what is waiting and never waits itself. The number of datagrams, 0 for none.
    size_t read(int sock) noexcept;

    uint8_t* bytes(const size_t i) noexcept { return buffers_[i].data(); }
    // A datagram too long to be the lane's reads as one byte too many, and is refused for it.
    size_t length(const size_t i) const noexcept { return headers_[i].msg_len; }

  private:
    static constexpr size_t BUFFER_BYTES = MAX_DATAGRAM_BYTES + 1;

    std::array<std::array<uint8_t, BUFFER_BYTES>, MESSAGES> buffers_{};
    std::array<iovec, MESSAGES> vectors_{};
    std::array<mmsghdr, MESSAGES> headers_{};
};

// Sleeps until the socket has something, the wake descriptor is written to, or `waitUs` passes;
// UINT64_MAX waits without end. True when the wake descriptor was written to, which it then clears.
bool waitForMedia(int sock, int wake, uint64_t waitUs) noexcept;

// An eventfd any thread may write to without waiting.
int openWake();
void writeWake(int wake) noexcept;

} // namespace dish_screen
