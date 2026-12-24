// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "viewer_identity.h"

#include <gtest/gtest.h>

#include <algorithm>

#include "screen_sender.h"

using namespace dish_screen;
using screen_sender::Bytes;
using screen_sender::pattern;
using screen_sender::toHex;

namespace {

class Identity : public ::testing::Test {
  protected:
    static void SetUpTestSuite() { ASSERT_GE(sodium_init(), 0); }

    ViewerIdentity viewer;

    StreamOffer offerTo(const ViewerTag tag, const uint32_t id) const {
        StreamOffer offer;
        offer.streamId = id;
        offer.viewerTag = tag;
        const Bytes salt = pattern(offer.salt.size(), id);
        std::copy(salt.begin(), salt.end(), offer.salt.begin());
        offer.salt[0] = static_cast<uint8_t>(id >> 8U);
        const Bytes key = pattern(offer.pairingKey.size(), 1);
        std::copy(key.begin(), key.end(), offer.pairingKey.data());
        return offer;
    }

    bool derives(const StreamOffer& offer) {
        StreamKeys keys;
        const Bytes nothing(keys.up.size(), 0);
        const bool isDerived = viewer.deriveOnce(offer, keys);
        EXPECT_EQ(toHex(keys.up.data(), keys.up.size()) == toHex(nothing), !isDerived);
        EXPECT_EQ(toHex(keys.down.data(), keys.down.size()) == toHex(nothing), !isDerived);
        return isDerived;
    }
};

} // namespace

TEST_F(Identity, DerivesTheKeysThePcDerivesFromBothSalts) {
    const StreamOffer offer = offerTo(viewer.tag(), 7);
    StreamKeys keys;
    ASSERT_TRUE(viewer.deriveOnce(offer, keys));
    const Bytes streamSalt(offer.salt.begin(), offer.salt.end());
    const Bytes viewerSalt(viewer.salt().data(), viewer.salt().data() + viewer.salt().size());
    const auto pcs = [&](const uint8_t direction) {
        return toHex(
            screen_sender::Lane::deriveKey(pattern(32, 1), streamSalt, viewerSalt, 7, direction));
    };
    EXPECT_EQ(toHex(keys.up.data(), keys.up.size()), pcs(0));
    EXPECT_EQ(toHex(keys.down.data(), keys.down.size()), pcs(1));
}

TEST_F(Identity, EveryViewerIsAnother) {
    const ViewerIdentity other;
    EXPECT_NE(toHex(viewer.salt().data(), 16), toHex(other.salt().data(), 16));
    EXPECT_NE(viewer.tag(), other.tag());
}

TEST_F(Identity, AStreamMadeForAnotherViewerIsRefused) {
    const ViewerIdentity earlier;
    EXPECT_FALSE(derives(offerTo(earlier.tag(), 7)));
    EXPECT_FALSE(derives(offerTo(ViewerTag{}, 7)));
    // Refusing it used nothing up.
    EXPECT_TRUE(derives(offerTo(viewer.tag(), 7)));
}

TEST_F(Identity, AStreamIsDerivedForOnce) {
    const StreamOffer offer = offerTo(viewer.tag(), 7);
    EXPECT_TRUE(derives(offer));
    EXPECT_TRUE(derives(offerTo(viewer.tag(), 8)));
    EXPECT_FALSE(derives(offer));
    StreamOffer sameId = offerTo(viewer.tag(), 9);
    sameId.streamId = 7;
    EXPECT_FALSE(derives(sameId));
    StreamOffer sameSalt = offer;
    sameSalt.streamId = 10;
    EXPECT_FALSE(derives(sameSalt));
}

TEST_F(Identity, AFullViewerDerivesNoMoreAndForgetsNoStream) {
    for (uint32_t id = 1; id <= ViewerIdentity::MOST_STREAMS; ++id) {
        ASSERT_TRUE(derives(offerTo(viewer.tag(), id))) << id;
    }
    for (const uint32_t id : {1U, 200U, 256U, 257U, 9000U}) {
        EXPECT_FALSE(derives(offerTo(viewer.tag(), id))) << id;
    }
}
