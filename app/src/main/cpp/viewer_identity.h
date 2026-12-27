// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>

#include "media_crypto.h"

namespace dish_screen {

// A stream as the PC's state offers it, with the key this device shares with the PC.
struct StreamOffer {
    uint32_t streamId = 0;
    MediaCipher cipher = MediaCipher::ChaCha20Poly1305;
    StreamSalt salt{};
    ViewerTag viewerTag{};
    PairingKey pairingKey;
    // 0 for a stream of sound alone.
    uint32_t maxFrameBytes = 0;
    uint32_t reportEveryFrames = 1;
    uint32_t fps = 60;
    uint32_t audioChannels = 2;
};

struct StreamKeys {
    MediaKey up;
    MediaKey down;
};

// Who one viewer is: 16 random bytes that go into the keys of every stream made for it, minted here
// and never set from outside. A packet number is never used twice under one key because no other
// viewer can derive the keys, and this one derives a stream's keys once.
class ViewerIdentity {
  public:
    // Each stream derived for is remembered for as long as the viewer lives, and none is forgotten
    // to make room: after this many the viewer derives no more, and a new viewer is needed.
    static constexpr size_t MOST_STREAMS = 256;

    ViewerIdentity() noexcept;
    ViewerIdentity(const ViewerIdentity&) = delete;
    ViewerIdentity& operator=(const ViewerIdentity&) = delete;

    const ViewerSalt& salt() const noexcept { return salt_; }
    ViewerTag tag() const noexcept { return viewerTagOf(salt_); }

    // False for a stream made for another viewer, one whose id or salt was derived for before, and
    // any stream once the viewer is full. One thread at a time.
    bool deriveOnce(const StreamOffer& offer, StreamKeys& out) noexcept;

  private:
    struct Known {
        uint32_t streamId = 0;
        StreamSalt salt{};
    };

    bool knows(const StreamOffer& offer) const noexcept;

    ViewerSalt salt_;
    std::array<Known, MOST_STREAMS> known_{};
    size_t knownCount_ = 0;
};

} // namespace dish_screen
