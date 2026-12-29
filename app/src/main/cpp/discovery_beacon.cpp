// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#include "discovery_beacon.h"

#include <chrono>
#include <cstddef>
#include <vector>

#include "log_port.h"
#include "text_format.h"
#include "udp_socket.h"

namespace dish_discovery {

namespace {

bool isAsciiSpace(const char c) noexcept { return c == ' ' || c == '\t' || c == '\r' || c == '\n'; }

std::string_view trimWhitespace(std::string_view s) noexcept {
    while (!s.empty() && isAsciiSpace(s.front())) s.remove_prefix(1);
    while (!s.empty() && isAsciiSpace(s.back())) s.remove_suffix(1);
    return s;
}

// Parses a JSON string token starting at `s[pos] == '"'`, advancing `pos` past the closing '"'.
// Rejects unescaped control characters (< 0x20), NUL bytes, and unterminated escapes/strings.
bool consumeJsonString(const std::string_view s, size_t& pos, std::string_view& rawInner) noexcept {
    if (pos >= s.size() || s[pos] != '"') return false;
    const size_t start = pos + 1U;
    ++pos;
    bool escaped = false;
    while (pos < s.size()) {
        const auto ch = static_cast<unsigned char>(s[pos]);
        if (ch < 0x20U) return false;
        if (escaped) {
            escaped = false;
        } else if (s[pos] == '\\') {
            escaped = true;
        } else if (s[pos] == '"') {
            rawInner = std::string_view(s.data() + start, pos - start);
            ++pos;
            return true;
        }
        ++pos;
    }
    return false;
}

void skipWhitespace(const std::string_view s, size_t& pos) noexcept {
    while (pos < s.size() && isAsciiSpace(s[pos])) ++pos;
}

// Validates that `trimmed` is a single structurally balanced JSON object (no unclosed strings,
// mismatched braces/brackets, NUL/control bytes, or trailing tokens) and contains a top-level
// `"service": "satellite"` string property.
bool isValidSatelliteBeaconObject(const std::string_view trimmed) noexcept {
    if (trimmed.size() < 2U || trimmed.front() != '{' || trimmed.back() != '}') return false;

    int braceDepth = 0;
    int bracketDepth = 0;
    bool hasSatelliteService = false;
    bool expectTopKey = true;
    size_t pos = 0;

    while (pos < trimmed.size()) {
        const auto ch = static_cast<unsigned char>(trimmed[pos]);
        if (ch == 0U || (ch < 0x20U && !isAsciiSpace(trimmed[pos]))) return false;

        if (trimmed[pos] == '"') {
            std::string_view token;
            if (!consumeJsonString(trimmed, pos, token)) return false;
            if (braceDepth == 1 && bracketDepth == 0 && expectTopKey) {
                expectTopKey = false;
                if (token == "service") {
                    size_t look = pos;
                    skipWhitespace(trimmed, look);
                    if (look < trimmed.size() && trimmed[look] == ':') {
                        ++look;
                        skipWhitespace(trimmed, look);
                        std::string_view val;
                        if (consumeJsonString(trimmed, look, val) && val == "satellite") {
                            hasSatelliteService = true;
                        }
                    }
                }
            }
            continue;
        }

        const char c = trimmed[pos];
        if (c == '{') {
            ++braceDepth;
            if (braceDepth == 1) expectTopKey = true;
        } else if (c == '}') {
            --braceDepth;
            if (braceDepth < 0) return false;
            if (braceDepth == 0 && pos + 1U != trimmed.size()) return false;
        } else if (c == '[') {
            ++bracketDepth;
        } else if (c == ']') {
            --bracketDepth;
            if (bracketDepth < 0) return false;
        } else if (c == ',' && braceDepth == 1 && bracketDepth == 0) {
            expectTopKey = true;
        }
        ++pos;
    }

    return braceDepth == 0 && bracketDepth == 0 && hasSatelliteService;
}

bool seenIp(const std::vector<std::string>& seen, const std::string& ip) noexcept {
    for (const std::string& item : seen) {
        if (item == ip) return true;
    }
    return false;
}

} // namespace

std::string escapeJsonString(const std::string_view text) {
    std::string out;
    out.reserve(text.size());
    for (const char c : text) {
        const auto uc = static_cast<unsigned char>(c);
        switch (c) {
        case '"':
            out += "\\\"";
            break;
        case '\\':
            out += "\\\\";
            break;
        case '\b':
            out += "\\b";
            break;
        case '\f':
            out += "\\f";
            break;
        case '\n':
            out += "\\n";
            break;
        case '\r':
            out += "\\r";
            break;
        case '\t':
            out += "\\t";
            break;
        default:
            if (uc < 0x20U) {
                dish_text::appendFormatted<16>(out, "\\u%04x", static_cast<unsigned>(uc));
            } else {
                out += c;
            }
            break;
        }
    }
    return out;
}

bool formatDiscoveryEntry(const std::string_view rawBeacon, const std::string_view senderIp,
                          std::string& outEntry) {
    outEntry.clear();
    if (senderIp.empty()) return false;
    const std::string_view trimmed = trimWhitespace(rawBeacon);
    if (!isValidSatelliteBeaconObject(trimmed)) return false;

    const std::string escapedIp = escapeJsonString(senderIp);
    outEntry.reserve(trimmed.size() + escapedIp.size() + 10U);
    outEntry.assign(trimmed.data(), trimmed.size() - 1U);
    outEntry += ",\"ip\":\"";
    outEntry += escapedIp;
    outEntry += "\"}";
    return true;
}

std::string discoverServersOnSocket(const int sock, const int32_t timeoutMs,
                                    const std::atomic<bool>& cancelled) {
    if (sock < 0 || timeoutMs <= 0 || cancelled.load(std::memory_order_acquire)) return "[]";

    using Clock = std::chrono::steady_clock;
    const Clock::time_point deadline = Clock::now() + std::chrono::milliseconds(timeoutMs);

    std::string result = "[";
    bool first = true;
    std::vector<std::string> seen;
    uint8_t buf[MAX_BEACON_BYTES];
    std::string senderIp;
    std::string entry;

    while (Clock::now() < deadline && !cancelled.load(std::memory_order_acquire)) {
        const ssize_t n = dish_net::receiveDatagramFrom(sock, buf, sizeof(buf), senderIp);
        if (cancelled.load(std::memory_order_acquire)) break;
        if (n <= 0 || senderIp.empty()) continue;
        if (seenIp(seen, senderIp)) continue;

        const std::string_view raw(reinterpret_cast<const char*>(buf), static_cast<size_t>(n));
        if (!formatDiscoveryEntry(raw, senderIp, entry)) continue;

        seen.push_back(senderIp);
        if (!first) result += ',';
        first = false;
        result += entry;
        dish_log::info("Discovered: %s", senderIp.c_str());
    }

    result += ']';
    return result;
}

std::string discoverServers(const int32_t discPort, const int32_t timeoutMs,
                            const std::atomic<bool>& cancelled) {
    if (cancelled.load(std::memory_order_acquire)) return "[]";
    if (discPort < 0 || discPort > 65535 || timeoutMs <= 0) return "[]";

    const int sock =
        dish_net::openDiscoverySocket(static_cast<uint16_t>(discPort), DISCOVERY_POLL_TIMEOUT_MS);
    if (sock < 0) return "[]";

    std::string result = discoverServersOnSocket(sock, timeoutMs, cancelled);
    dish_net::closeSocket(sock);
    return result;
}

} // namespace dish_discovery
