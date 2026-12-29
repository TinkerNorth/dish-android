// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <atomic>
#include <cstdint>
#include <string>
#include <string_view>

// Pure host-testable LAN discovery beacon validation, JSON formatting, and UDP collection loop
// built over udp_socket.h.
namespace dish_discovery {

inline constexpr uint32_t DISCOVERY_POLL_TIMEOUT_MS = 100U;
inline constexpr size_t MAX_BEACON_BYTES = 1024U;

// Escapes a JSON string payload (quotes, backslashes, control characters).
std::string escapeJsonString(std::string_view text);

// Validates that `rawBeacon` is a structurally well-formed JSON object declaring a top-level
// `"service":"satellite"` property (immune to embedded quotes, NUL bytes, truncation, or trailing
// garbage) and appends `,"ip":"<escaped senderIp>"` inside the object.
bool formatDiscoveryEntry(std::string_view rawBeacon, std::string_view senderIp,
                          std::string& outEntry);

// Drains discovery beacons from an already-bound UDP socket until `timeoutMs` elapses or
// `cancelled` becomes true, deduplicating by sender IP and returning a JSON array.
std::string discoverServersOnSocket(int sock, int32_t timeoutMs,
                                    const std::atomic<bool>& cancelled);

// Opens a discovery UDP socket on `discPort`, collects deduplicated satellite beacons until
// `timeoutMs` elapses or `cancelled` becomes true, and closes the socket.
std::string discoverServers(int32_t discPort, int32_t timeoutMs,
                            const std::atomic<bool>& cancelled);

} // namespace dish_discovery
