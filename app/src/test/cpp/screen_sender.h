// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// The PC's end of the media lane, for tests: it cuts frames, computes parity, writes messages and
// seals datagrams from the words of the contract. It shares no code with the viewer, not even a
// constant, so a mistake in one shows as a disagreement with the other.

#pragma once

#include <algorithm>
#include <array>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <optional>
#include <string>
#include <vector>

#include <sodium.h>

namespace screen_sender {

using Bytes = std::vector<uint8_t>;

inline Bytes fromHex(const std::string& hex) {
    Bytes out;
    for (size_t i = 0; i + 1 < hex.size(); i += 2) {
        out.push_back(static_cast<uint8_t>(std::stoul(hex.substr(i, 2), nullptr, 16)));
    }
    return out;
}

inline std::string toHex(const uint8_t* data, const size_t len) {
    static const char* digits = "0123456789abcdef";
    std::string out;
    for (size_t i = 0; i < len; ++i) {
        out.push_back(digits[data[i] >> 4U]);
        out.push_back(digits[data[i] & 0x0FU]);
    }
    return out;
}

inline std::string toHex(const Bytes& data) { return toHex(data.data(), data.size()); }

inline std::string sha256(const Bytes& data) {
    std::array<uint8_t, crypto_hash_sha256_BYTES> digest{};
    crypto_hash_sha256(digest.data(), data.data(), data.size());
    return toHex(digest.data(), digest.size());
}

inline Bytes pattern(const size_t length, const uint32_t seed) {
    Bytes out(length);
    for (size_t i = 0; i < length; ++i) {
        out[i] = static_cast<uint8_t>(i * 131 + (i >> 8U) * 17 + seed);
    }
    return out;
}

inline void putBe(Bytes& out, const uint64_t value, const int bytes) {
    for (int i = bytes - 1; i >= 0; --i) out.push_back(static_cast<uint8_t>(value >> (8 * i)));
}

inline uint64_t getBe(const Bytes& in, const size_t at, const int bytes) {
    uint64_t value = 0;
    for (int i = 0; i < bytes; ++i) value = (value << 8U) | in.at(at + static_cast<size_t>(i));
    return value;
}

// GF(2^8) with 0x11D by shifting and adding, the slowest way there is.
inline uint8_t gfMul(uint32_t a, uint32_t b) {
    uint32_t product = 0;
    while (b != 0) {
        if ((b & 1U) != 0) product ^= a;
        a <<= 1U;
        if ((a & 0x100U) != 0) a ^= 0x11DU;
        b >>= 1U;
    }
    return static_cast<uint8_t>(product);
}

inline uint8_t gfInverse(const uint32_t a) {
    static const std::array<uint8_t, 256> inverses = [] {
        std::array<uint8_t, 256> all{};
        for (uint32_t x = 1; x < 256; ++x) {
            for (uint32_t y = 1; y < 256; ++y) {
                if (gfMul(x, y) == 1) all[x] = static_cast<uint8_t>(y);
            }
        }
        return all;
    }();
    return inverses[a];
}

inline Bytes parityRow(const std::vector<Bytes>& block, const size_t shardBytes,
                       const uint32_t row) {
    Bytes out(shardBytes, 0);
    for (uint32_t i = 0; i < block.size(); ++i) {
        const uint8_t weight = gfInverse((255U - row) ^ i);
        std::array<uint8_t, 256> times{};
        for (uint32_t v = 0; v < 256; ++v) times[v] = gfMul(weight, v);
        for (size_t x = 0; x < block[i].size(); ++x) out[x] ^= times[block[i][x]];
    }
    return out;
}

struct CutFrame {
    uint32_t frameBytes = 0;
    uint32_t dataShards = 0;
    uint32_t shardBytes = 0;
    uint32_t blocks = 0;
    std::vector<Bytes> data;

    std::vector<Bytes> block(const uint32_t b) const {
        std::vector<Bytes> out;
        for (uint32_t i = b; i < dataShards; i += blocks) out.push_back(data[i]);
        return out;
    }
    Bytes parity(const uint32_t p) const {
        return parityRow(block(p % blocks), shardBytes, p / blocks);
    }
};

inline CutFrame cut(const Bytes& frame, const uint32_t shardLimit) {
    CutFrame out;
    out.frameBytes = static_cast<uint32_t>(frame.size());
    out.dataShards = (out.frameBytes + shardLimit - 1) / shardLimit;
    out.shardBytes = (out.frameBytes + out.dataShards - 1) / out.dataShards;
    out.blocks = (out.dataShards + 127) / 128;
    for (size_t i = 0; i < out.dataShards; ++i) {
        const size_t from = i * out.shardBytes;
        const size_t to = std::min<size_t>(from + out.shardBytes, frame.size());
        out.data.emplace_back(frame.begin() + static_cast<std::ptrdiff_t>(from),
                              frame.begin() + static_cast<std::ptrdiff_t>(to));
    }
    return out;
}

struct VideoFields {
    uint8_t flags = 0;
    uint32_t frame = 0;
    uint32_t refFrame = 0;
    uint32_t sendTimeUs = 0;
    uint32_t captureAgeUs = 0;
    uint16_t capture10us = 0;
    uint16_t encode10us = 0;
};

inline Bytes video(const VideoFields& f, const CutFrame& cut, const uint32_t parityShards,
                   const uint32_t shard, const Bytes& body) {
    Bytes out{0x01, f.flags};
    putBe(out, f.capture10us, 2);
    putBe(out, f.frame, 4);
    putBe(out, f.refFrame, 4);
    putBe(out, cut.frameBytes, 4);
    putBe(out, cut.dataShards, 2);
    putBe(out, parityShards, 2);
    putBe(out, shard, 2);
    putBe(out, f.encode10us, 2);
    putBe(out, f.sendTimeUs, 4);
    putBe(out, f.captureAgeUs, 4);
    out.insert(out.end(), body.begin(), body.end());
    return out;
}

inline Bytes cursor(const bool visible, const uint16_t shapeGen, const int16_t x, const int16_t y,
                    const uint16_t hotspotX = 0, const uint16_t hotspotY = 0,
                    const uint16_t width = 0, const uint16_t height = 0,
                    const uint8_t chunkIdx = 0, const uint8_t chunkTotal = 0,
                    const Bytes& shape = {}) {
    const bool hasShape = chunkTotal > 0;
    const uint8_t flags = static_cast<uint8_t>((visible ? 0x01U : 0U) | (hasShape ? 0x02U : 0U));
    Bytes out{0x07, flags};
    putBe(out, shapeGen, 2);
    putBe(out, static_cast<uint16_t>(x), 2);
    putBe(out, static_cast<uint16_t>(y), 2);
    putBe(out, hotspotX, 2);
    putBe(out, hotspotY, 2);
    if (hasShape) {
        putBe(out, width, 2);
        putBe(out, height, 2);
        out.push_back(chunkIdx);
        out.push_back(chunkTotal);
        out.insert(out.end(), shape.begin(), shape.end());
    }
    return out;
}

inline Bytes audio(const uint32_t seq, const uint32_t sendTimeUs, const uint32_t captureAgeUs,
                   const Bytes& primary, const Bytes& previous = {}) {
    Bytes out{0x02, static_cast<uint8_t>(previous.empty() ? 0 : 1)};
    putBe(out, primary.size(), 2);
    putBe(out, seq, 4);
    putBe(out, sendTimeUs, 4);
    putBe(out, captureAgeUs, 4);
    out.insert(out.end(), primary.begin(), primary.end());
    out.insert(out.end(), previous.begin(), previous.end());
    return out;
}

inline Bytes probe(const uint16_t id, const size_t datagramBytes = 0, const uint64_t token = 0) {
    Bytes out{0x03, 0};
    putBe(out, id, 2);
    putBe(out, token, 8);
    if (datagramBytes > out.size() + 28) out.resize(datagramBytes - 28, 0);
    return out;
}

inline Bytes pong(const uint32_t seq, const uint64_t client, const uint64_t received,
                  const uint64_t sent) {
    Bytes out{0x04, 0, 0, 0};
    putBe(out, seq, 4);
    putBe(out, client, 8);
    putBe(out, received, 8);
    putBe(out, sent, 8);
    return out;
}

inline Bytes idle(const uint8_t state, const uint32_t newestFrame, const uint32_t sendTimeUs) {
    Bytes out{0x05, state, 0, 0};
    putBe(out, newestFrame, 4);
    putBe(out, sendTimeUs, 4);
    return out;
}

inline Bytes end(const uint8_t reason) { return Bytes{0x06, reason, 0, 0}; }

struct ReadReport {
    bool gap = false;
    bool needKeyframe = false;
    bool behind = false;
    uint32_t ackFrame = 0;
    uint32_t ackMask = 0;
    uint32_t highestFrame = 0;
    uint32_t highestPacket = 0;
    uint32_t receivedPackets = 0;
    uint32_t echoSendTimeUs = 0;
    uint32_t echoArrivalUs = 0;
    uint32_t holdUs = 0;
    uint32_t maxLossRun = 0;
    uint32_t pipelineUs = 0;
    uint32_t decode10us = 0;
    struct Timing {
        uint32_t frame = 0;
        uint32_t firstArrivalUs = 0;
        uint32_t spanUs = 0;
        uint32_t packets = 0;
    };
    std::vector<Timing> timing;
    uint32_t gapFrame = 0;
    Bytes needed;

    bool acks(const uint32_t frame) const {
        if (ackFrame == 0 || frame > ackFrame) return false;
        if (frame == ackFrame) return true;
        const uint32_t back = ackFrame - 1 - frame;
        return back < 32 && ((ackMask >> back) & 1U) != 0;
    }
};

inline std::optional<ReadReport> readReport(const Bytes& in) {
    if (in.size() < 40 || in[0] != 0x82) return std::nullopt;
    ReadReport r;
    r.gap = (in[1] & 1U) != 0;
    r.needKeyframe = (in[1] & 2U) != 0;
    r.behind = (in[1] & 4U) != 0;
    r.ackFrame = static_cast<uint32_t>(getBe(in, 4, 4));
    r.ackMask = static_cast<uint32_t>(getBe(in, 8, 4));
    r.highestFrame = static_cast<uint32_t>(getBe(in, 12, 4));
    r.highestPacket = static_cast<uint32_t>(getBe(in, 16, 4));
    r.receivedPackets = static_cast<uint32_t>(getBe(in, 20, 4));
    r.echoSendTimeUs = static_cast<uint32_t>(getBe(in, 24, 4));
    r.echoArrivalUs = static_cast<uint32_t>(getBe(in, 28, 4));
    r.holdUs = static_cast<uint32_t>(getBe(in, 32, 2));
    r.maxLossRun = static_cast<uint32_t>(getBe(in, 34, 2));
    r.pipelineUs = static_cast<uint32_t>(getBe(in, 36, 2));
    r.decode10us = static_cast<uint32_t>(getBe(in, 38, 2));
    size_t at = 40;
    for (int i = 0; i < in[2]; ++i, at += 12) {
        r.timing.push_back({static_cast<uint32_t>(getBe(in, at, 4)),
                            static_cast<uint32_t>(getBe(in, at + 4, 4)),
                            static_cast<uint32_t>(getBe(in, at + 8, 2)),
                            static_cast<uint32_t>(getBe(in, at + 10, 2))});
    }
    if (r.gap) {
        r.gapFrame = static_cast<uint32_t>(getBe(in, at, 4));
        at += 4;
        r.needed.assign(in.begin() + static_cast<std::ptrdiff_t>(at),
                        in.begin() + static_cast<std::ptrdiff_t>(at + in[3]));
    }
    return r;
}

// Seals what the host sends and opens what the viewer sends.
class Lane {
  public:
    Lane(const Bytes& pairingKey, const Bytes& streamSalt, const Bytes& viewerSalt,
         const uint32_t streamId, const bool aes)
        : streamId_(streamId), aes_(aes),
          up_(deriveKey(pairingKey, streamSalt, viewerSalt, streamId, 0)),
          down_(deriveKey(pairingKey, streamSalt, viewerSalt, streamId, 1)) {}

    static Bytes deriveKey(const Bytes& pairingKey, const Bytes& streamSalt,
                           const Bytes& viewerSalt, const uint32_t streamId,
                           const uint8_t direction) {
        Bytes info;
        for (const char c : std::string("satellite-media-v1")) {
            info.push_back(static_cast<uint8_t>(c));
        }
        info.push_back(direction);
        putBe(info, streamId, 4);
        info.push_back(1);
        Bytes salt = streamSalt;
        salt.insert(salt.end(), viewerSalt.begin(), viewerSalt.end());
        const Bytes extracted = hmac(salt, pairingKey);
        return hmac(extracted, info);
    }

    Bytes sealDown(const uint64_t number, const Bytes& inner) const {
        return seal(down_, number, inner);
    }
    Bytes sealUp(const uint64_t number, const Bytes& inner) const {
        return seal(up_, number, inner);
    }

    std::optional<Bytes> openUp(const Bytes& datagram) const {
        if (datagram.size() < 29 || getBe(datagram, 0, 4) != streamId_) return std::nullopt;
        const Bytes nonce = nonceOf(getBe(datagram, 4, 8));
        Bytes inner(datagram.size() - 28);
        const uint8_t* sealed = datagram.data() + 12;
        const size_t sealedLen = datagram.size() - 12;
        const int verdict =
            aes_ ? crypto_aead_aes256gcm_decrypt(inner.data(), nullptr, nullptr, sealed, sealedLen,
                                                 datagram.data(), 12, nonce.data(), up_.data())
                 : crypto_aead_chacha20poly1305_ietf_decrypt(inner.data(), nullptr, nullptr, sealed,
                                                             sealedLen, datagram.data(), 12,
                                                             nonce.data(), up_.data());
        if (verdict != 0) return std::nullopt;
        return inner;
    }

  private:
    static Bytes hmac(const Bytes& key, const Bytes& message) {
        Bytes out(crypto_auth_hmacsha256_BYTES);
        crypto_auth_hmacsha256_state state;
        crypto_auth_hmacsha256_init(&state, key.data(), key.size());
        crypto_auth_hmacsha256_update(&state, message.data(), message.size());
        crypto_auth_hmacsha256_final(&state, out.data());
        return out;
    }

    static Bytes nonceOf(const uint64_t number) {
        Bytes nonce(4, 0);
        putBe(nonce, number, 8);
        return nonce;
    }

    Bytes seal(const Bytes& key, const uint64_t number, const Bytes& inner) const {
        Bytes out;
        putBe(out, streamId_, 4);
        putBe(out, number, 8);
        const Bytes nonce = nonceOf(number);
        out.resize(12 + inner.size() + 16);
        if (aes_) {
            crypto_aead_aes256gcm_encrypt(out.data() + 12, nullptr, inner.data(), inner.size(),
                                          out.data(), 12, nullptr, nonce.data(), key.data());
        } else {
            crypto_aead_chacha20poly1305_ietf_encrypt(out.data() + 12, nullptr, inner.data(),
                                                      inner.size(), out.data(), 12, nullptr,
                                                      nonce.data(), key.data());
        }
        return out;
    }

    uint32_t streamId_;
    bool aes_;
    Bytes up_;
    Bytes down_;
};

} // namespace screen_sender
