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
    for (uint8_t i = 0; i < 32; ++i) {
        key[i] = static_cast<uint8_t>(0xA5U ^ i);
    }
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
            if (reportLen > 0) {
                (void)usbhid::decodeFromLayout(report, 0, state, layout);
            }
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
        usbparsers::Parser::XINPUT_360,
        usbparsers::Parser::XBOX_ONE_GIP,
        usbparsers::Parser::DUALSHOCK4,
        usbparsers::Parser::DUALSENSE,
        usbparsers::Parser::SWITCH_PRO_USB,
        usbparsers::Parser::STADIA,
        usbparsers::Parser::GENERIC_HID_GAMEPAD,
        usbparsers::Parser::XINPUT_360_WIRELESS,
        usbparsers::Parser::STEAM_CONTROLLER,
        usbparsers::Parser::SWITCH_N64_USB,
        usbparsers::Parser::STEAM_TRITON,
        usbparsers::Parser::STEAM_CONTROLLER_BLE,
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
    parserState.trackpadPick =
        static_cast<gamepad::TrackpadPick>(mode % 3U);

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
    dish_session::setConnectionParams(session, kFuzzToken, key,
                                      dish_wire::PROTOCOL_VERSION_SCREEN);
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

// Exercises the media lane's receiving end, a stream at a time: the bytes as one raw datagram, then
// as a run of messages the PC sealed (each behind its two length bytes, cut to what a datagram
// holds), so every decoder of the lane, the frame store with its rebuilding, the reports and the
// sound decoder all see malformed lengths, sizes and orders.
inline void fuzzMediaLane(const uint8_t* data, const size_t size) {
    using namespace dish_screen;
    static const bool kSodiumReady = (sodium_init() >= 0);
    if (!kSodiumReady) return;
    static const screen_sender::Bytes kPairing = screen_sender::pattern(32, 1);
    static const screen_sender::Bytes kSalt = screen_sender::pattern(16, 2);
    constexpr uint32_t kStream = 7;
    static const screen_sender::Lane kLane(kPairing, kSalt, kStream, false);

    LaneOffer offer;
    offer.streamId = kStream;
    offer.upKey = deriveMediaKey(kPairing.data(), kPairing.size(), kSalt.data(), Direction::Up,
                                 kStream);
    offer.downKey = deriveMediaKey(kPairing.data(), kPairing.size(), kSalt.data(), Direction::Down,
                                   kStream);
    offer.maxFrameBytes = 20000;
    DecoderLink decoder;
    decoder.hasWindow.store(true);
    SoundLink sound;
    ViewerCounters counters;
    LanePort port;
    port.send = [](void*, const uint8_t*, size_t) {};
    port.frameReady = [](void*) {};
    port.soundReady = [](void*) {};
    LaneReceiver receiver(offer, decoder, sound, counters, port);
    PlaybackBuffer buffer;
    SoundDecoder soundDecoder(buffer);

    uint64_t nowUs = 0;
    uint64_t number = 0;
    std::vector<uint8_t> raw(data, data + size);
    receiver.onDatagram(raw.data(), raw.size(), nowUs);

    size_t at = 0;
    while (at + 2 < size) {
        const size_t wanted = dish_bits::loadBe16(data + at);
        at += 2;
        const size_t len = std::min({wanted, size - at, MAX_INNER_BYTES});
        if (len == 0) continue;
        std::vector<uint8_t> sealed =
            kLane.sealDown(number++, screen_sender::Bytes(data + at, data + at + len));
        at += len;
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
            decoder.hasWindow.store(ready.frame % 3 != 0);
        }
        SoundPacket packet;
        while (sound.packets.tryPop(packet)) soundDecoder.take(packet);
    }
    receiver.settle(nowUs + 2'000'000);
}

} // namespace dish_fuzz
