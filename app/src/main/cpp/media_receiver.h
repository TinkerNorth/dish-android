// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <atomic>
#include <cstdint>
#include <memory>
#include <thread>

#include <netinet/in.h>

#include "lane_receiver.h"
#include "media_socket.h"
#include "stream_clock.h"

namespace dish_screen {

// The receive thread of one stream: a LaneReceiver on a socket. It sleeps until a datagram, the
// next deadline or a wake, takes no lock, and allocates nothing once it runs. The socket belongs to
// the viewer and outlives the stream.
class MediaReceiver {
  public:
    // Whom the thread tells that there is a frame or a packet of sound. Neither may block.
    struct Wakes {
        void* context = nullptr;
        void (*frameReady)(void* context) = nullptr;
        void (*soundReady)(void* context) = nullptr;
    };

    // Throws when there is not enough memory, and so does start when there is no thread left.
    MediaReceiver(int sock, const sockaddr_in& host, const StreamOffer& offer,
                  const StreamKeys& keys, const StreamClock& clock, DecoderLink& decoder,
                  SoundLink& sound, ViewerCounters& counters, const Wakes& wakes,
                  CursorMailbox* cursor = nullptr);
    ~MediaReceiver();
    MediaReceiver(const MediaReceiver&) = delete;
    MediaReceiver& operator=(const MediaReceiver&) = delete;

    // False when the stream's cipher cannot run here or the system has no descriptor left.
    bool start();
    void stop();

    // The decoder lost what it held and the PC should hear of it now. From any thread.
    void wake() const noexcept { writeWake(wake_); }

    // Stops video reception on the receive thread and frees the frame buffers on the caller thread
    // while keeping audio flowing on the same stream.
    void dropPicture() noexcept;
    bool holdsFrameBuffers() const noexcept { return lane_.holdsFrameBuffers(); }

  private:
    void run() noexcept;
    void readAll() noexcept;
    LanePort lanePort() noexcept;

    int sock_;
    sockaddr_in host_;
    const StreamClock& clock_;
    Wakes wakes_;
    LaneReceiver lane_;
    // After the lane, which may throw: nothing would close it then.
    int wake_;
    DatagramBatch batch_;
    std::atomic<bool> stopping_{false};
    std::atomic<bool> stopPicture_{false};
    std::atomic<bool> pictureStopped_{false};
    std::thread thread_;
};

} // namespace dish_screen
