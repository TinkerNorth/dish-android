// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <sodium.h>

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <vector>

#include "audio_jitter.h"
#include "fake_satellite.h"
#include "gamepad_input.h"
#include "lane_receiver.h"
#include "media_crypto.h"
#include "moonlight_audio_reassembler.h"
#include "moonlight_crypto.h"
#include "moonlight_video_reassembler.h"
#include "receive_path.h"
#include "screen_sender.h"
#include "session_table.h"
#include "sound_decoder.h"
#include "usb_hid_descriptor.h"
#include "usb_parsers.h"
#include "wire_encoders.h"

namespace dish_fuzz {

inline constexpr uint8_t kFuzzToken[4] = {0x44, 0x49, 0x53, 0x48};

inline void fillFuzzKey(uint8_t key[32]) {
    for (uint8_t i = 0; i < 32; ++i) { key[i] = static_cast<uint8_t>(0xA5U ^ i); }
}

class NullFeedbackSink final : public dish_receive::FeedbackSink {
  public:
    void rumble(int, uint8_t, uint16_t, uint16_t, uint16_t) override {}
    void lightbar(int, const dish_wire::LightbarPayload&) override {}
    void triggerEffects(int, uint8_t, const uint8_t*) override {}
    void playerLeds(int, const dish_wire::PlayerLedsPayload&) override {}
    void micLed(int, const dish_wire::MicLedPayload&) override {}
    void audio(int, int, const dish_wire::AudioFrameHeader&, const uint8_t*, size_t) override {}
    void pointerRefused(int, bool) override {}
    void screenState(int, uint32_t) override {}
};

// Exercises HID report descriptor parsing and layout-driven report decoding over arbitrary bytes.
inline void fuzzHidDescriptor(const uint8_t* data, const size_t size) {
    if (size == 0) {
        usbhid::HidLayout layout{};
        (void)usbhid::parseReportDescriptor(data, 0, layout);
        gamepad::DeviceState state{};
        (void)usbhid::decodeFromLayout(data, 0, state, layout);
        return;
    }

    const size_t split = static_cast<size_t>(data[0]) % (size + 1);
    const uint8_t* desc = data + 1;
    const size_t avail = size - 1;
    const size_t descLen = std::min(split, avail);
    const uint8_t* report = desc + descLen;
    const size_t reportLen = avail - descLen;

    usbhid::HidLayout layout{};
    if (usbhid::parseReportDescriptor(desc, descLen, layout)) {
        static constexpr usbhid::ButtonOrder kOrders[] = {
            usbhid::ButtonOrder::WESTERN,
            usbhid::ButtonOrder::SWITCH,
            usbhid::ButtonOrder::EIGHTBITDO,
            usbhid::ButtonOrder::PLAYSTATION_CLASSIC,
        };
        for (const usbhid::ButtonOrder order : kOrders) {
            layout.order = order;
            gamepad::DeviceState state{};
            (void)usbhid::decodeFromLayout(report, reportLen, state, layout);
            if (reportLen > 0) { (void)usbhid::decodeFromLayout(report, 0, state, layout); }
        }
    }

    // Also parse the entire raw slice as a descriptor to cover payloads without a length byte.
    usbhid::HidLayout fullLayout{};
    if (usbhid::parseReportDescriptor(data, size, fullLayout)) {
        gamepad::DeviceState state{};
        (void)usbhid::decodeFromLayout(data, size, state, fullLayout);
    }
}

// Exercises every USB/BLE controller report parser, calibration parser, wireless event classifier,
// GIP ack builder, Switch reply classifier, and BLE report framer over arbitrary bytes.
inline void fuzzUsbParsers(const uint8_t* data, const size_t size) {
    static constexpr usbparsers::Parser kParsers[] = {
        usbparsers::Parser::XINPUT_360,          usbparsers::Parser::XBOX_ONE_GIP,
        usbparsers::Parser::DUALSHOCK4,          usbparsers::Parser::DUALSENSE,
        usbparsers::Parser::SWITCH_PRO_USB,      usbparsers::Parser::STADIA,
        usbparsers::Parser::GENERIC_HID_GAMEPAD, usbparsers::Parser::XINPUT_360_WIRELESS,
        usbparsers::Parser::STEAM_CONTROLLER,    usbparsers::Parser::SWITCH_N64_USB,
        usbparsers::Parser::STEAM_TRITON,        usbparsers::Parser::STEAM_CONTROLLER_BLE,
    };

    if (size < 3) {
        usbparsers::ParserState state{};
        gamepad::DeviceState out{};
        for (const usbparsers::Parser p : kParsers) {
            (void)usbparsers::decodeReport(p, data, size, out, &state);
            (void)usbparsers::checkWirelessEvent(p, data, size);
            (void)usbparsers::decodePadBatteryReport(p, data, size, out);
        }
        return;
    }

    const usbparsers::Parser parser = kParsers[data[0] % (sizeof(kParsers) / sizeof(kParsers[0]))];
    const uint8_t variant = data[1];
    const uint8_t mode = data[2];
    const uint8_t* payload = data + 3;
    const size_t payloadLen = size - 3;

    usbparsers::ParserState parserState{};
    parserState.productId = (variant & 1U) ? 0x0DF2U : 0x0CE6U; // DualSense Edge vs DualSense
    parserState.trackpadPick = static_cast<gamepad::TrackpadPick>(mode % 3U);

    if ((variant & 2U) != 0 && payloadLen >= usbparsers::PS_CALIBRATION_REPORT_BYTES) {
        (void)usbparsers::parsePsCalibration(payload, usbparsers::PS_CALIBRATION_REPORT_BYTES,
                                             parserState.psImu);
    } else {
        usbparsers::PsImuCalib calib{};
        (void)usbparsers::parsePsCalibration(payload, payloadLen, calib);
    }

    usbparsers::Ds5FirmwareInfo fw{};
    (void)usbparsers::parseDs5FirmwareInfo(payload, payloadLen, fw);
    (void)usbparsers::ds5UsesVibrationV2(parserState.productId, fw);

    gamepad::DeviceState deviceState{};
    (void)usbparsers::checkWirelessEvent(parser, payload, payloadLen);
    (void)usbparsers::decodePadBatteryReport(parser, payload, payloadLen, deviceState);
    (void)usbparsers::decodeReport(parser, payload, payloadLen, deviceState, &parserState);

    // Feed a second slice (if available) into the same ParserState to exercise stateful paths
    // (Xbox guide latch, DualSense mic-mute toggle, Steam BLE segment assembly, stick auto-range).
    if (payloadLen > 1) {
        const size_t half = payloadLen / 2;
        (void)usbparsers::decodeReport(parser, payload, half, deviceState, &parserState);
        (void)usbparsers::decodeReport(parser, payload + half, payloadLen - half, deviceState,
                                       &parserState);
    }

    uint8_t ack[usbparsers::kGipAckBytes] = {};
    (void)usbparsers::buildGipAck(payload, payloadLen, ack, sizeof(ack));
    (void)usbparsers::isSwitchFullReport(payload, payloadLen);
    (void)usbparsers::switchReplyOf(payload, payloadLen);

    uint8_t bleOut[usbparsers::BLE_REPORT_MAX_BYTES] = {};
    (void)usbparsers::bleInputReport(variant, payload, payloadLen, bleOut, sizeof(bleOut));
}

// Exercises both raw untrusted UDP datagrams and authenticated inner protocol frames through
// dish_receive::handleDatagram and dish_receive::decodeSpeakerAudio.
inline void fuzzReceiveDatagram(const uint8_t* data, const size_t size) {
    static const bool kSodiumReady = (sodium_init() >= 0);
    if (!kSodiumReady) return;

    uint8_t key[32];
    fillFuzzKey(key);

    dish_session::SessionTable table;
    const int handle = table.open("127.0.0.1", 9);
    if (handle <= 0) return;
    const dish_session::SessionRef session = table.find(handle);
    dish_session::setConnectionParams(session, kFuzzToken, key, dish_wire::PROTOCOL_VERSION_SCREEN);
    dish_session::setScreenEpoch(session, true, 0U);

    NullFeedbackSink sink;

    // 1. Raw untrusted bytes straight from the socket (must never crash or read OOB).
    (void)dish_receive::handleDatagram(session, data, size, sink);

    // 2. Authenticated envelope carrying arbitrary inner msgType + payload bytes so every inner
    //    decoder arm (rumble, lightbar, player LEDs, trigger effects, mic LED, heartbeat ack,
    //    session close, speaker/haptic audio) is exercised on malformed lengths and values.
    if (size >= 2) {
        const uint16_t msgType = dish_bits::loadBe16(data);
        const uint8_t* inner = data + 2;
        const size_t innerLen = std::min(size - 2, dish_wire::MAX_INNER_PAYLOAD_BYTES);
        const std::vector<uint8_t> sealed =
            fake_satellite::sealToClient(kFuzzToken, key, 1U, msgType, inner, innerLen);
        (void)dish_receive::handleDatagram(session, sealed.data(), sealed.size(), sink);

        // Also exercise the Opus speaker/haptics reorder + decode pipeline directly.
        if (innerLen >= dish_wire::AUDIO_WIRE_HEADER_BYTES) {
            const dish_wire::AudioFrameHeader hdr = dish_wire::decodeAudioFrameHeader(inner);
            const uint8_t* opus = inner + dish_wire::AUDIO_WIRE_HEADER_BYTES;
            const size_t opusLen = innerLen - dish_wire::AUDIO_WIRE_HEADER_BYTES;
            std::vector<int16_t> pcm;
            bool concealed[dish_audio::AUDIO_JITTER_MAX_EVENTS_PER_PUSH] = {};
            const int lane = (msgType & 1U) ? dish_receive::AUDIO_LANE_HAPTICS
                                            : dish_receive::AUDIO_LANE_SPEAKER;
            (void)dish_receive::decodeSpeakerAudio(session, hdr.ctrlIdx, lane, hdr.seq, opus,
                                                   opusLen, pcm, concealed);
        }
    }

    table.close(handle);
}

// A frame as a PC cuts it, from ten bytes: what is lost of it, the order the rest comes in and the
// sizes are the fuzzer's. Any size a stream may have, so of several blocks too.
inline std::vector<screen_sender::Bytes> framesDatagrams(const uint8_t* in, uint32_t& newest,
                                                         const uint32_t mostBytes) {
    const uint32_t frame = newest + (in[0] & 3U);
    newest = std::max(newest, frame);
    const bool isKey = (in[0] & 4U) != 0;
    const uint32_t bytes = 1 + dish_bits::loadBe16(in + 1) % mostBytes;
    const uint32_t shardLimit = 16 + in[3] % 48U;
    const screen_sender::CutFrame cut =
        screen_sender::cut(screen_sender::pattern(bytes, frame), shardLimit);
    const uint32_t parity = std::min<uint32_t>(in[4] % 48U, cut.dataShards);
    const screen_sender::VideoFields fields{static_cast<uint8_t>((isKey ? 1 : 0) | (in[0] & 2U)),
                                            frame, isKey ? 0 : frame - 1 - in[5] % 4U, 0, 0};
    const uint32_t total = cut.dataShards + parity;
    // A step with no factor in common with the count visits each once; another visits some twice.
    const uint32_t step = 1 + dish_bits::loadBe16(in + 6) % total;
    std::vector<screen_sender::Bytes> out;
    for (uint32_t i = 0, shard = in[8] % total; i < total; ++i, shard = (shard + step) % total) {
        if ((i * 31U + in[9]) % 16U < in[9] % 8U) continue;
        out.push_back(screen_sender::video(
            fields, cut, parity, shard,
            shard < cut.dataShards ? cut.data[shard] : cut.parity(shard - cut.dataShards)));
    }
    return out;
}

// Exercises the media lane's receiving end, a stream at a time: the bytes as one raw datagram, then
// as a run of messages the PC sealed, so every decoder of the lane, the frame store with its
// rebuilding, the reports and the sound decoder all see malformed lengths, sizes and orders. Each
// message is behind two bytes. The low 14 bits are its length, cut to what a datagram holds. The
// high two say how it travels: as it is, overtaken by the next one, twice, or as the recipe of a
// whole frame.
inline void fuzzMediaLane(const uint8_t* data, const size_t size) {
    using namespace dish_screen;
    static const bool kSodiumReady = (sodium_init() >= 0);
    if (!kSodiumReady) return;
    static const screen_sender::Bytes kPairing = screen_sender::pattern(32, 1);
    static const screen_sender::Bytes kSalt = screen_sender::pattern(16, 2);
    static const screen_sender::Bytes kViewerSalt = screen_sender::pattern(16, 3);
    constexpr uint32_t kStream = 7;
    constexpr uint32_t kMaxFrameBytes = 20000;
    // Three blocks of the smallest shards.
    constexpr uint32_t kMostCutBytes = 6000;
    static const screen_sender::Lane kLane(kPairing, kSalt, kViewerSalt, kStream, false);

    StreamOffer offer;
    offer.streamId = kStream;
    offer.maxFrameBytes = kMaxFrameBytes;
    StreamKeys keys;
    const auto derive = [](const uint8_t direction, MediaKey& into) {
        const screen_sender::Bytes key =
            screen_sender::Lane::deriveKey(kPairing, kSalt, kViewerSalt, kStream, direction);
        std::copy(key.begin(), key.end(), into.data());
    };
    derive(0, keys.up);
    derive(1, keys.down);
    DecoderLink decoder;
    decoder.takesKeyframe.store(true);
    SoundLink sound;
    ViewerCounters counters;
    LanePort port;
    port.send = [](void*, const uint8_t*, size_t) {};
    port.frameReady = [](void*) {};
    port.soundReady = [](void*) {};
    LaneReceiver receiver(offer, keys, decoder, sound, counters, port);
    PlaybackBuffer buffer;
    SoundDecoder soundDecoder(buffer);

    uint64_t nowUs = 0;
    uint64_t number = 0;
    std::vector<uint8_t> raw(data, data + size);
    receiver.onDatagram(raw.data(), raw.size(), nowUs);

    // Opening one works in place, so each delivery is a copy.
    const auto deliver = [&](screen_sender::Bytes sealed) {
        nowUs += 700;
        receiver.onDatagram(sealed.data(), sealed.size(), nowUs);
        receiver.settle(nowUs);
        ReadyFrame ready;
        while (decoder.ready.tryPop(ready)) {
            // Every byte handed to a decoder is readable.
            volatile uint8_t last = ready.bytes[ready.len - 1];
            (void)last;
            decoder.givenBack.tryPush(ready.slot);
            decoder.decoded.tryPush(DecodedFrame{ready.frame, (ready.frame & 1U) != 0, nowUs});
            if (ready.frame % 5 == 0) decoder.life.fetch_add(1);
            decoder.takesKeyframe.store(ready.frame % 3 != 0);
            decoder.behind.store(ready.frame % 7 > 3);
        }
        SoundPacket packet;
        while (sound.packets.tryPop(packet)) soundDecoder.take(packet);
    };

    enum : uint8_t { AS_IT_IS, OVERTAKEN, TWICE, WHOLE_FRAME };
    constexpr size_t kRecipeBytes = 10;
    // A frame costs its cutting and sealing, so a run of them would only make the fuzzer slow.
    int framesLeft = 12;
    uint32_t newestFrame = 1;
    screen_sender::Bytes overtaken;
    size_t at = 0;
    while (at + 2 < size) {
        const uint16_t head = dish_bits::loadBe16(data + at);
        at += 2;
        const size_t len =
            std::min({static_cast<size_t>(head & 0x3FFFU), size - at, MAX_INNER_BYTES});
        if (len == 0) continue;
        const uint8_t* const message = data + at;
        at += len;
        const uint32_t way = head >> 14U;
        if (way == WHOLE_FRAME) {
            if (len < kRecipeBytes || framesLeft-- <= 0) continue;
            for (const screen_sender::Bytes& inner :
                 framesDatagrams(message, newestFrame, kMostCutBytes)) {
                deliver(kLane.sealDown(number++, inner));
            }
            continue;
        }
        const screen_sender::Bytes sealed =
            kLane.sealDown(number++, screen_sender::Bytes(message, message + len));
        if (way == OVERTAKEN && overtaken.empty()) {
            overtaken = sealed;
            continue;
        }
        deliver(sealed);
        if (way == TWICE) deliver(sealed);
        if (!overtaken.empty()) {
            deliver(overtaken);
            overtaken.clear();
        }
    }
    receiver.settle(nowUs + 2'000'000);
}

// Exercises Moonlight RTP video reassembler, RS(6,4) audio reassembler, and AES-128-GCM/CBC
// crypto primitives over arbitrary untrusted datagrams and framed packet streams.
inline void fuzzMoonlightMedia(const uint8_t* data, const size_t size) {
    using namespace dish_moonlight;
    if (size == 0) {
        VideoPacketHeader hdr{};
        (void)parseVideoPacketHeader(data, 0, hdr);
        return;
    }

    const uint8_t mode = data[0] % 3U;
    const uint8_t* body = data + 1;
    const size_t bodyLen = size - 1;

    if (mode == 0U) {
        // Video RTP header + multi-FEC reassembler stream (0..N length-prefixed packets).
        MoonlightVideoReassembler rx(static_cast<uint8_t>(bodyLen % 3U), 65536);
        VideoPacketHeader hdr{};
        (void)parseVideoPacketHeader(body, bodyLen, hdr);
        (void)detectKeyframe(body, bodyLen, static_cast<uint8_t>(bodyLen % 3U),
                             (bodyLen & 1U) != 0);
        VideoFrameOutput out{};
        (void)rx.pushPacket(body, bodyLen, out);

        size_t at = 0;
        int packetsLeft = 32;
        while (at + 2 < bodyLen && packetsLeft-- > 0) {
            const size_t pktLen =
                std::min<size_t>(dish_bits::loadBe16(body + at), bodyLen - at - 2);
            at += 2;
            (void)rx.pushPacket(body + at, pktLen, out);
            at += pktLen;
        }
        (void)rx.pollLossFeedback();
        return;
    }

    if (mode == 1U) {
        // Audio RTP + RS(6,4) FEC reassembler (unencrypted + encrypted).
        MoonlightAudioReassembler audio;
        const auto sink = [](const AudioPacketOutput&) {};
        audio.pushPacket(body, bodyLen, sink);
        size_t at = 0;
        int packetsLeft = 32;
        while (at + 2 < bodyLen && packetsLeft-- > 0) {
            const size_t pktLen =
                std::min<size_t>(dish_bits::loadBe16(body + at), bodyLen - at - 2);
            at += 2;
            audio.pushPacket(body + at, pktLen, sink);
            at += pktLen;
        }
        audio.flush(sink);
        return;
    }

    // AES-128-GCM (12-byte & 16-byte IV) + AES-128-CBC (PKCS#7 unpad) + encrypted audio path.
    uint8_t key[AES128_KEY_BYTES]{};
    uint8_t iv16[AES128_BLOCK_BYTES]{};
    for (size_t i = 0; i < AES128_KEY_BYTES && i < bodyLen; ++i) key[i] = body[i];
    for (size_t i = 0; i < AES128_BLOCK_BYTES && (AES128_KEY_BYTES + i) < bodyLen; ++i) {
        iv16[i] = body[AES128_KEY_BYTES + i];
    }
    Aes128Context ctx(key);
    const size_t payloadOffset = std::min<size_t>(bodyLen, AES128_KEY_BYTES + AES128_BLOCK_BYTES);
    const uint8_t* payload = body + payloadOffset;
    const size_t payloadLen = std::min<size_t>(bodyLen - payloadOffset, 512U);

    std::vector<uint8_t> cipher(payloadLen + AES128_BLOCK_BYTES, 0);
    std::vector<uint8_t> plain(payloadLen + AES128_BLOCK_BYTES, 0);
    uint8_t tag[GCM_TAG_BYTES]{};
    if (ctx.sealGcm(iv16, GCM_IV_BYTES, key, sizeof(key), payload, payloadLen, cipher.data(),
                    tag)) {
        (void)ctx.openGcm(iv16, GCM_IV_BYTES, key, sizeof(key), cipher.data(), payloadLen, tag,
                          plain.data());
    }
    // Untrusted GCM open with arbitrary tag bytes from input.
    if (payloadLen >= GCM_TAG_BYTES) {
        (void)ctx.openGcm(iv16, GCM_IV_BYTES, nullptr, 0, payload, payloadLen - GCM_TAG_BYTES,
                          payload + payloadLen - GCM_TAG_BYTES, plain.data());
        (void)ctx.openGcm(iv16, AES128_BLOCK_BYTES, nullptr, 0, payload, payloadLen - GCM_TAG_BYTES,
                          payload + payloadLen - GCM_TAG_BYTES, plain.data());
    }
    // Untrusted CBC decrypt with PKCS#7 unpad enabled and disabled.
    size_t outLen = 0;
    (void)ctx.decryptCbc(iv16, payload, payloadLen, plain.data(), &outLen, true);
    (void)ctx.decryptCbc(iv16, payload, payloadLen, plain.data(), &outLen, false);

    // Encrypted Moonlight audio reassembler path.
    MoonlightAudioReassembler encAudio;
    encAudio.configureCrypto(true, key, dish_bits::loadBe32(iv16));
    const auto sink = [](const AudioPacketOutput&) {};
    encAudio.pushPacket(payload, payloadLen, sink);
    encAudio.flush(sink);
}

} // namespace dish_fuzz
