// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "discovery_beacon.h"

#include <gtest/gtest.h>

#include <atomic>
#include <chrono>
#include <cstdint>
#include <string>
#include <thread>

#include "udp_socket.h"

using namespace dish_discovery;

TEST(DiscoveryBeacon, FormatsValidSatelliteBeaconAndInjectsIp) {
    std::string entry;
    ASSERT_TRUE(formatDiscoveryEntry(R"({"service":"satellite","name":"Living Room","port":8443})",
                                     "192.168.1.42", entry));
    EXPECT_EQ(entry,
              R"({"service":"satellite","name":"Living Room","port":8443,"ip":"192.168.1.42"})");

    // Accepts whitespace around JSON object and colon.
    ASSERT_TRUE(formatDiscoveryEntry("  { \"service\" : \"satellite\" , \"name\" : \"Desk\" } \r\n",
                                     "10.0.0.5", entry));
    EXPECT_EQ(entry, R"({ "service" : "satellite" , "name" : "Desk" ,"ip":"10.0.0.5"})");
}

TEST(DiscoveryBeacon, RejectsNonSatelliteAndSpoofedNestedPayloads) {
    std::string entry;
    EXPECT_FALSE(
        formatDiscoveryEntry(R"({"service":"other","name":"Printer"})", "192.168.1.2", entry));
    EXPECT_FALSE(formatDiscoveryEntry(R"({})", "192.168.1.2", entry));
    // Nested string containing literal `"service":"satellite"` must NOT spoof the top-level field.
    EXPECT_FALSE(formatDiscoveryEntry(R"({"service":"decoy","note":"\"service\":\"satellite\""})",
                                      "192.168.1.2", entry));
    // Nested object containing `"service":"satellite"` must NOT spoof top-level field.
    EXPECT_FALSE(formatDiscoveryEntry(R"({"service":"decoy","inner":{"service":"satellite"}})",
                                      "192.168.1.2", entry));
    EXPECT_FALSE(formatDiscoveryEntry(R"({"service":"satellite"})", "", entry));
}

TEST(DiscoveryBeacon, RejectsMalformedTruncatedOrInjectedJsonPayloads) {
    std::string entry;
    // Truncated object / unclosed string.
    EXPECT_FALSE(formatDiscoveryEntry(R"({"service":"satellite","name":"unterminated)",
                                      "192.168.1.2", entry));
    // Trailing garbage / injection attempting to splice a second object into the JSON array.
    EXPECT_FALSE(
        formatDiscoveryEntry(R"({"service":"satellite"},{"injected":true})", "192.168.1.2", entry));
    // Unbalanced braces or brackets.
    EXPECT_FALSE(
        formatDiscoveryEntry(R"({"service":"satellite","arr":[1,2}})", "192.168.1.2", entry));
    EXPECT_FALSE(formatDiscoveryEntry(R"({"service":"satellite")", "192.168.1.2", entry));
    // Embedded NUL or raw control character inside string.
    std::string withNul = R"({"service":"satellite","name":"a)";
    withNul.push_back('\0');
    withNul += R"(b"})";
    EXPECT_FALSE(formatDiscoveryEntry(withNul, "192.168.1.2", entry));
    EXPECT_FALSE(formatDiscoveryEntry("{\"service\":\"satellite\",\"name\":\"line1\nline2\"}",
                                      "192.168.1.2", entry));
}

TEST(DiscoveryBeacon, EscapesSpecialCharactersInJsonString) {
    EXPECT_EQ(escapeJsonString("192.168.1.1"), "192.168.1.1");
    EXPECT_EQ(escapeJsonString("a\"b\\c\n\t\r"), "a\\\"b\\\\c\\n\\t\\r");
    std::string ctrl;
    ctrl.push_back(static_cast<char>(0x01));
    EXPECT_EQ(escapeJsonString(ctrl), "\\u0001");
}

TEST(DiscoveryBeacon, ReturnsEmptyArrayOnCancelledOrInvalidArgs) {
    std::atomic<bool> cancelled{true};
    EXPECT_EQ(discoverServers(0, 100, cancelled), "[]");

    cancelled.store(false);
    EXPECT_EQ(discoverServers(-1, 100, cancelled), "[]");
    EXPECT_EQ(discoverServers(70000, 100, cancelled), "[]");
    EXPECT_EQ(discoverServers(0, 0, cancelled), "[]");
    EXPECT_EQ(discoverServers(-1, -50, cancelled), "[]");
}

TEST(DiscoveryBeacon, LoopbackDiscoveryDeduplicatesValidBeaconsAndIgnoresGarbage) {
    uint16_t boundPort = 0;
    const int rxSock = dish_net::openDiscoverySocket(0, 40, &boundPort);
    ASSERT_GE(rxSock, 0);
    ASSERT_GT(boundPort, 0U);

    const int txSock = dish_net::openSessionSocket();
    ASSERT_GE(txSock, 0);
    sockaddr_in dst{};
    ASSERT_TRUE(dish_net::ipv4Destination("127.0.0.1", static_cast<int>(boundPort), dst));

    std::atomic<bool> cancelled{false};
    std::thread sender([&] {
        // Send malformed beacon first — must be rejected and NOT poison 127.0.0.1 in `seen`.
        const std::string bad = R"({"service":"satellite","name":"broken)";
        dish_net::sendDatagram(txSock, reinterpret_cast<const uint8_t*>(bad.data()), bad.size(),
                               dst);
        // Non-satellite packet.
        const std::string other = R"({"service":"not-satellite","name":"Other"})";
        dish_net::sendDatagram(txSock, reinterpret_cast<const uint8_t*>(other.data()), other.size(),
                               dst);
        // Two valid beacons from same loopback IP — second must be deduplicated.
        const std::string good1 = R"({"service":"satellite","name":"HostA","port":8443})";
        const std::string good2 = R"({"service":"satellite","name":"HostB","port":8443})";
        dish_net::sendDatagram(txSock, reinterpret_cast<const uint8_t*>(good1.data()), good1.size(),
                               dst);
        dish_net::sendDatagram(txSock, reinterpret_cast<const uint8_t*>(good2.data()), good2.size(),
                               dst);
    });

    const std::string json = discoverServersOnSocket(rxSock, 180, cancelled);
    sender.join();
    dish_net::closeSocket(txSock);
    dish_net::closeSocket(rxSock);

    EXPECT_EQ(json, R"([{"service":"satellite","name":"HostA","port":8443,"ip":"127.0.0.1"}])");
}

TEST(DiscoveryBeacon, CancellationStopsDiscoveryPromptly) {
    uint16_t boundPort = 0;
    const int rxSock = dish_net::openDiscoverySocket(0, 40, &boundPort);
    ASSERT_GE(rxSock, 0);

    std::atomic<bool> cancelled{false};
    std::thread canceller([&] {
        std::this_thread::sleep_for(std::chrono::milliseconds(30));
        cancelled.store(true, std::memory_order_release);
    });

    const auto start = std::chrono::steady_clock::now();
    const std::string json = discoverServersOnSocket(rxSock, 5000, cancelled);
    const auto elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(
                               std::chrono::steady_clock::now() - start)
                               .count();
    canceller.join();
    dish_net::closeSocket(rxSock);

    EXPECT_EQ(json, "[]");
    EXPECT_LT(elapsedMs, 1000);
}

TEST(DiscoveryBeacon, AcceptsNestedArraysAndEscapedQuotesInValidBeacon) {
    std::string entry;
    ASSERT_TRUE(formatDiscoveryEntry(
        R"({"service":"satellite","name":"\"Gaming\" PC","caps":["v7","hdr"],"nested":{"ok":true}})",
        "192.168.68.10", entry));
    EXPECT_EQ(
        entry,
        R"({"service":"satellite","name":"\"Gaming\" PC","caps":["v7","hdr"],"nested":{"ok":true},"ip":"192.168.68.10"})");
}

TEST(DiscoveryBeacon, RejectsExtraClosingBraceOrBracketAndUnterminatedEscape) {
    std::string entry;
    EXPECT_FALSE(formatDiscoveryEntry(R"({"service":"satellite"}})", "192.168.1.2", entry));
    EXPECT_FALSE(formatDiscoveryEntry(R"({"service":"satellite","a":]})", "192.168.1.2", entry));
    EXPECT_FALSE(
        formatDiscoveryEntry("{\"service\":\"satellite\",\"n\":\"abc\\", "192.168.1.2", entry));
}

TEST(DiscoveryBeacon, EscapeJsonStringHandlesBackspaceFormfeedAndControlBytes) {
    std::string raw;
    raw.push_back('\b');
    raw.push_back('\f');
    raw.push_back(static_cast<char>(0x1F));
    EXPECT_EQ(escapeJsonString(raw), "\\b\\f\\u001f");
}

TEST(DiscoveryBeacon, DiscoverServersOnInvalidSocketReturnsEmptyArray) {
    std::atomic<bool> cancelled{false};
    EXPECT_EQ(discoverServersOnSocket(-1, 50, cancelled), "[]");
}

TEST(DiscoveryBeacon, RejectsStrictRfc8259ViolationsAndOverDeepNesting) {
    std::string entry;
    // Trailing commas in object or array.
    EXPECT_FALSE(formatDiscoveryEntry(R"({"service":"satellite",})", "192.168.1.2", entry));
    EXPECT_FALSE(
        formatDiscoveryEntry(R"({"service":"satellite","arr":[1,2,]})", "192.168.1.2", entry));
    // Interleaved nesting (separate brace/bracket counters would miss this).
    EXPECT_FALSE(formatDiscoveryEntry(R"({"service":"satellite","a":[{]})", "192.168.1.2", entry));
    // Unquoted tokens, missing commas, truncated literals.
    EXPECT_FALSE(formatDiscoveryEntry(R"({"service":"satellite" garbage})", "192.168.1.2", entry));
    EXPECT_FALSE(formatDiscoveryEntry(R"({"service":"satellite",foo:1})", "192.168.1.2", entry));
    EXPECT_FALSE(formatDiscoveryEntry(R"({"service":"satellite","a":tru})", "192.168.1.2", entry));
    EXPECT_FALSE(formatDiscoveryEntry(R"({"service":"satellite","a":fals})", "192.168.1.2", entry));
    EXPECT_FALSE(formatDiscoveryEntry(R"({"service":"satellite","a":nul})", "192.168.1.2", entry));
    // Invalid string escapes and malformed \uXXXX escapes.
    EXPECT_FALSE(formatDiscoveryEntry(R"({"service":"satellite","n":"\z"})", "192.168.1.2", entry));
    EXPECT_FALSE(
        formatDiscoveryEntry(R"({"service":"satellite","n":"\u123G"})", "192.168.1.2", entry));
    EXPECT_FALSE(
        formatDiscoveryEntry(R"({"service":"satellite","n":"\u12"})", "192.168.1.2", entry));
    // Invalid JSON number syntax (leading zero, trailing dot, missing exponent digits).
    EXPECT_FALSE(formatDiscoveryEntry(R"({"service":"satellite","p":01})", "192.168.1.2", entry));
    EXPECT_FALSE(formatDiscoveryEntry(R"({"service":"satellite","p":1.})", "192.168.1.2", entry));
    EXPECT_FALSE(formatDiscoveryEntry(R"({"service":"satellite","p":1e+})", "192.168.1.2", entry));
    // Over-deep nesting (> 32 levels) rejected without blowing the stack.
    std::string deep = R"({"service":"satellite","a":)";
    deep.append(40U, '[');
    deep.append(40U, ']');
    deep.push_back('}');
    EXPECT_FALSE(formatDiscoveryEntry(deep, "192.168.1.2", entry));
}

TEST(DiscoveryBeacon, AcceptsRfc8259NumbersLiteralsUnicodeEscapesAndRealSatelliteBeacons) {
    std::string entry;
    const std::string realBeacon =
        R"({"service":"satellite","name":"Living\u0020Room","port":8443,"tlsPort":8444,)"
        R"("protocol":7,"hdr":true,"legacy":false,"note":null,"gain":-1.25e+2,"emptyObj":{},)"
        R"("emptyArr":[],"escapes":"\"\\\/\b\f\n\r\t"})";
    ASSERT_TRUE(formatDiscoveryEntry(realBeacon, "192.168.68.100", entry));
    EXPECT_EQ(entry.substr(entry.size() - 23U), R"(,"ip":"192.168.68.100"})");
}
