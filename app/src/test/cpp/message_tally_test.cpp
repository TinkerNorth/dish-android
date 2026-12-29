// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "message_tally.h"

#include <gtest/gtest.h>

#include <cstdint>
#include <string>

#include "wire_encoders.h"

namespace {

using dish_tally::RECEIVED_KINDS;
using dish_tally::SENT_KINDS;

} // namespace

TEST(MessageTally, EachStreamTheClientSendsCountsUnderItsOwnKind) {
    EXPECT_EQ(dish_tally::sentKindOf(dish_wire::MSG_GAMEPAD_DATA), dish_tally::SENT_INPUT);
    EXPECT_EQ(dish_tally::sentKindOf(dish_wire::MSG_MOTION), dish_tally::SENT_MOTION);
    EXPECT_EQ(dish_tally::sentKindOf(dish_wire::MSG_BATTERY), dish_tally::SENT_BATTERY);
    EXPECT_EQ(dish_tally::sentKindOf(dish_wire::MSG_TOUCHPAD), dish_tally::SENT_POINTER);
    EXPECT_EQ(dish_tally::sentKindOf(dish_wire::MSG_POINTER), dish_tally::SENT_POINTER);
    EXPECT_EQ(dish_tally::sentKindOf(dish_wire::MSG_MIC_AUDIO), dish_tally::SENT_MIC);
}

TEST(MessageTally, AHeartbeatPingIsNoStreamAndCountsUnderNoKind) {
    EXPECT_EQ(dish_tally::sentKindOf(dish_wire::MSG_HEARTBEAT_PING), dish_tally::NO_KIND);
}

TEST(MessageTally, EachMessageTheSatelliteSendsBackCountsUnderItsOwnKind) {
    EXPECT_EQ(dish_tally::receivedKindOf(dish_wire::MSG_RUMBLE), dish_tally::RECEIVED_RUMBLE);
    EXPECT_EQ(dish_tally::receivedKindOf(dish_wire::MSG_LIGHTBAR), dish_tally::RECEIVED_LIGHTBAR);
    EXPECT_EQ(dish_tally::receivedKindOf(dish_wire::MSG_TRIGGER_EFFECTS),
              dish_tally::RECEIVED_TRIGGER_EFFECTS);
    EXPECT_EQ(dish_tally::receivedKindOf(dish_wire::MSG_PLAYER_LEDS),
              dish_tally::RECEIVED_PLAYER_LEDS);
    EXPECT_EQ(dish_tally::receivedKindOf(dish_wire::MSG_MIC_LED), dish_tally::RECEIVED_MIC_LED);
    EXPECT_EQ(dish_tally::receivedKindOf(dish_wire::MSG_SPEAKER_AUDIO),
              dish_tally::RECEIVED_SPEAKER);
    EXPECT_EQ(dish_tally::receivedKindOf(dish_wire::MSG_HAPTIC_AUDIO), dish_tally::RECEIVED_HAPTIC);
    EXPECT_EQ(dish_tally::receivedKindOf(dish_wire::MSG_SESSION_CLOSE),
              dish_tally::RECEIVED_SESSION_CLOSE);
    EXPECT_EQ(dish_tally::receivedKindOf(dish_wire::MSG_POINTER_REFUSED),
              dish_tally::RECEIVED_POINTER_REFUSED);
}

TEST(MessageTally, AHeartbeatAckAndAnUnknownTypeCountUnderNoKind) {
    EXPECT_EQ(dish_tally::receivedKindOf(dish_wire::MSG_HEARTBEAT_ACK), dish_tally::NO_KIND);
    EXPECT_EQ(dish_tally::receivedKindOf(0x7FFF), dish_tally::NO_KIND);
}

TEST(MessageTally, DirectionCountsAndBundleNamesStayAligned) {
    EXPECT_EQ(SENT_KINDS, 5u);
    EXPECT_EQ(RECEIVED_KINDS, 9u);
    EXPECT_EQ(dish_tally::TOTAL_KINDS, 14u);
    EXPECT_STREQ(dish_tally::SENT_NAMES[dish_tally::SENT_INPUT], "input");
    EXPECT_STREQ(dish_tally::SENT_NAMES[dish_tally::SENT_MIC], "mic");
    EXPECT_STREQ(dish_tally::RECEIVED_NAMES[dish_tally::RECEIVED_RUMBLE], "rumble");
    EXPECT_STREQ(dish_tally::RECEIVED_NAMES[dish_tally::RECEIVED_POINTER_REFUSED],
                 "pointerRefused");
}
