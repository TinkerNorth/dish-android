// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "viewer_identity.h"

namespace dish_screen {

ViewerIdentity::ViewerIdentity() noexcept { randombytes_buf(salt_.data(), salt_.size()); }

bool ViewerIdentity::knows(const StreamOffer& offer) const noexcept {
    for (size_t i = 0; i < knownCount_; ++i) {
        if (known_[i].streamId == offer.streamId || known_[i].salt == offer.salt) return true;
    }
    return false;
}

bool ViewerIdentity::deriveOnce(const StreamOffer& offer, StreamKeys& out) noexcept {
    if (offer.viewerTag != tag() || knownCount_ == MOST_STREAMS || knows(offer)) return false;
    known_[knownCount_++] = Known{offer.streamId, offer.salt};
    out.up = deriveMediaKey(offer.pairingKey, offer.salt, salt_, Direction::Up, offer.streamId);
    out.down = deriveMediaKey(offer.pairingKey, offer.salt, salt_, Direction::Down, offer.streamId);
    return true;
}

} // namespace dish_screen
