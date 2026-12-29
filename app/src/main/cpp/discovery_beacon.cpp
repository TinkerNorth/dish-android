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

constexpr int kMaxJsonDepth = 32;

bool isAsciiSpace(const char c) noexcept { return c == ' ' || c == '\t' || c == '\r' || c == '\n'; }

bool isDigit(const char c) noexcept { return c >= '0' && c <= '9'; }

bool isHexDigit(const char c) noexcept {
    return isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
}

std::string_view trimWhitespace(std::string_view s) noexcept {
    while (!s.empty() && isAsciiSpace(s.front())) s.remove_prefix(1);
    while (!s.empty() && isAsciiSpace(s.back())) s.remove_suffix(1);
    return s;
}

void skipWhitespace(const std::string_view s, size_t& pos) noexcept {
    while (pos < s.size() && isAsciiSpace(s[pos])) ++pos;
}

// Parses an RFC 8259 JSON string starting at `s[pos] == '"'`, advancing `pos` past the closing '"'.
// Rejects unescaped control characters (< 0x20), NUL bytes, invalid escapes, and malformed \uXXXX.
bool consumeJsonString(const std::string_view s, size_t& pos, std::string_view& rawInner) noexcept {
    if (pos >= s.size() || s[pos] != '"') return false;
    const size_t start = pos + 1U;
    ++pos;
    while (pos < s.size()) {
        const auto ch = static_cast<unsigned char>(s[pos]);
        if (ch < 0x20U) return false;
        if (s[pos] == '\\') {
            ++pos;
            if (pos >= s.size()) return false;
            const char esc = s[pos];
            if (esc == 'u') {
                if (pos + 4U >= s.size()) return false;
                for (size_t i = 1; i <= 4U; ++i) {
                    if (!isHexDigit(s[pos + i])) return false;
                }
                pos += 5U;
                continue;
            }
            if (esc == '"' || esc == '\\' || esc == '/' || esc == 'b' || esc == 'f' || esc == 'n' ||
                esc == 'r' || esc == 't') {
                ++pos;
                continue;
            }
            return false;
        }
        if (s[pos] == '"') {
            rawInner = std::string_view(s.data() + start, pos - start);
            ++pos;
            return true;
        }
        ++pos;
    }
    return false;
}

// Parses an RFC 8259 JSON number: [ '-' ] ( '0' | [1-9][0-9]* ) [ '.' [0-9]+ ] [ [eE] [+-]? [0-9]+
// ]
bool consumeJsonNumber(const std::string_view s, size_t& pos) noexcept {
    if (pos < s.size() && s[pos] == '-') ++pos;
    if (pos >= s.size()) return false;
    if (s[pos] == '0') {
        ++pos;
    } else if (s[pos] >= '1' && s[pos] <= '9') {
        while (pos < s.size() && isDigit(s[pos])) ++pos;
    } else {
        return false;
    }
    if (pos < s.size() && s[pos] == '.') {
        ++pos;
        if (pos >= s.size() || !isDigit(s[pos])) return false;
        while (pos < s.size() && isDigit(s[pos])) ++pos;
    }
    if (pos < s.size() && (s[pos] == 'e' || s[pos] == 'E')) {
        ++pos;
        if (pos < s.size() && (s[pos] == '+' || s[pos] == '-')) ++pos;
        if (pos >= s.size() || !isDigit(s[pos])) return false;
        while (pos < s.size() && isDigit(s[pos])) ++pos;
    }
    return true;
}

bool consumeLiteral(const std::string_view s, size_t& pos, const std::string_view lit) noexcept {
    if (s.size() - pos < lit.size()) return false;
    if (std::string_view(s.data() + pos, lit.size()) != lit) return false;
    pos += lit.size();
    return true;
}

bool consumeJsonValue(std::string_view s, size_t& pos, int depth) noexcept;

bool consumeJsonObject(const std::string_view s, size_t& pos, const int depth,
                       bool* const hasTopLevelSatelliteService) noexcept {
    if (depth > kMaxJsonDepth || pos >= s.size() || s[pos] != '{') return false;
    ++pos;
    skipWhitespace(s, pos);
    if (pos < s.size() && s[pos] == '}') {
        ++pos;
        return true;
    }
    while (pos < s.size()) {
        std::string_view key;
        if (!consumeJsonString(s, pos, key)) return false;
        skipWhitespace(s, pos);
        if (pos >= s.size() || s[pos] != ':') return false;
        ++pos;
        skipWhitespace(s, pos);
        if (hasTopLevelSatelliteService != nullptr && key == "service" && pos < s.size() &&
            s[pos] == '"') {
            std::string_view val;
            if (!consumeJsonString(s, pos, val)) return false;
            if (val == "satellite") *hasTopLevelSatelliteService = true;
        } else if (!consumeJsonValue(s, pos, depth + 1)) {
            return false;
        }
        skipWhitespace(s, pos);
        if (pos >= s.size()) return false;
        if (s[pos] == '}') {
            ++pos;
            return true;
        }
        if (s[pos] != ',') return false;
        ++pos;
        skipWhitespace(s, pos);
    }
    return false;
}

bool consumeJsonArray(const std::string_view s, size_t& pos, const int depth) noexcept {
    if (depth > kMaxJsonDepth || pos >= s.size() || s[pos] != '[') return false;
    ++pos;
    skipWhitespace(s, pos);
    if (pos < s.size() && s[pos] == ']') {
        ++pos;
        return true;
    }
    while (pos < s.size()) {
        if (!consumeJsonValue(s, pos, depth + 1)) return false;
        skipWhitespace(s, pos);
        if (pos >= s.size()) return false;
        if (s[pos] == ']') {
            ++pos;
            return true;
        }
        if (s[pos] != ',') return false;
        ++pos;
        skipWhitespace(s, pos);
    }
    return false;
}

bool consumeJsonValue(const std::string_view s, size_t& pos, const int depth) noexcept {
    if (depth > kMaxJsonDepth || pos >= s.size()) return false;
    switch (s[pos]) {
    case '{':
        return consumeJsonObject(s, pos, depth, nullptr);
    case '[':
        return consumeJsonArray(s, pos, depth);
    case '"': {
        std::string_view ignored;
        return consumeJsonString(s, pos, ignored);
    }
    case 't':
        return consumeLiteral(s, pos, "true");
    case 'f':
        return consumeLiteral(s, pos, "false");
    case 'n':
        return consumeLiteral(s, pos, "null");
    default:
        if (s[pos] == '-' || isDigit(s[pos])) return consumeJsonNumber(s, pos);
        return false;
    }
}

// Validates that `trimmed` is a single RFC 8259 JSON object (bounded nesting depth, strict escapes,
// valid numbers/literals, no trailing commas or trailing tokens) containing a top-level
// `"service": "satellite"` string member.
bool isValidSatelliteBeaconObject(const std::string_view trimmed) noexcept {
    size_t pos = 0;
    bool hasSatelliteService = false;
    if (!consumeJsonObject(trimmed, pos, 0, &hasSatelliteService)) return false;
    return pos == trimmed.size() && hasSatelliteService;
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
