// SPDX-License-Identifier: LGPL-3.0-or-later

#include "receive_path.h"

#include <errno.h>
#include <string.h>

#include <sodium.h>

#include "bits.h"
#include "hotpath_latency.h"
#include "log_port.h"
#include "message_tally.h"
#include "udp_socket.h"

namespace dish_receive {

using dish_session::Material;
using dish_session::Session;
using dish_session::SessionRef;

namespace {

void handleHeartbeatAck(Session& s, const uint8_t* decrypted, const uint16_t msgLen,
                        const unsigned long long decLen) {
    s.rtt.acks.fetch_add(1, std::memory_order_relaxed);
    if (hotpath::enabled()) {
        const int64_t sent = s.lastPingNs.exchange(0, std::memory_order_relaxed);
        if (sent != 0) hotpath::addRttSample(&s.rtt, sent, hotpath::nowMonotonicNs());
    }
    s.missedAcks.store(0);
    s.connectionAlive.store(true);
    // Enriched ack: backendAvailable(1) + totalActive(1) + epoch(u16 BE) +
    // active-controller bitmap(u16 BE). The epoch/bitmap pair drives the
    // Kotlin-side reconcile against involuntary server-side topology loss.
    if (msgLen >= dish_wire::HEARTBEAT_ACK_ENRICHED_BYTES &&
        decLen >= 4 + dish_wire::HEARTBEAT_ACK_ENRICHED_BYTES) {
        const uint8_t backend = decrypted[4];
        const uint8_t count = decrypted[5];
        const uint16_t epoch = dish_bits::loadBe16(decrypted + 6);
        const uint16_t bitmap = dish_bits::loadBe16(decrypted + 8);
        s.heartbeatAck.store(dish_session::packHeartbeatAck(backend != 0U, count, epoch, bitmap),
                             std::memory_order_release);
    }
}

// The receive thread is each session's one writer of its received tallies.
void countReceived(Session& s, const uint16_t msgType) {
    const int kind = dish_tally::receivedKindOf(msgType);
    if (kind == dish_tally::NO_KIND) return;
    s.receivedByKind[kind].fetch_add(1, std::memory_order_relaxed);
}

int handleWith(const SessionRef& session, const Material& m, const uint8_t* buf, size_t n,
               FeedbackSink& sink);

} // namespace

int receiveDatagram(dish_session::SessionTable& sessions, const int handle, FeedbackSink& sink) {
    const SessionRef s = sessions.find(handle);
    if (!s) return -1;
    const Material m = dish_session::readMaterial(*s);
    if (m.handle != handle || m.sock < 0) return -1;
    // A whole datagram: MSG_SPEAKER_AUDIO carries an Opus packet, and a short
    // read would truncate the ciphertext into an AEAD failure rather than an
    // honest error (satellite docs/contract.md §Packet format).
    uint8_t buf[dish_wire::MAX_DATAGRAM_BYTES];
    static_assert(sizeof(buf) >= dish_wire::OUTER_HEADER_BYTES + dish_wire::INNER_HEADER_BYTES +
                                     dish_wire::MAX_INNER_PAYLOAD_BYTES + dish_wire::AEAD_TAG_BYTES,
                  "recv buffer must hold a maximal datagram, framing and tag included");
    const ssize_t n = dish_net::receiveDatagram(m.sock, buf, sizeof(buf));
    if (n < 0) {
        // The SO_RCVTIMEO tick (or a signal) is routine pacing. Any other
        // recv error returns instantly and would do so forever, so the Kotlin
        // drain loop must treat it as terminal or it busy-spins a core.
        return (errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR) ? 0 : -1;
    }
    return handleWith(s, m, buf, (size_t)n, sink);
}

void runReceiveLoop(dish_session::SessionTable& sessions, const SessionRef& session,
                    FeedbackSink& sink) {
    while (session->receiver.running()) {
        if (receiveDatagram(sessions, session.handle, sink) < 0) return;
    }
}

int handleDatagram(const SessionRef& session, const uint8_t* buf, const size_t n,
                   FeedbackSink& sink) {
    if (!session) return 0;
    const Material m = dish_session::readMaterial(*session);
    if (m.handle != session.handle) return 0;
    return handleWith(session, m, buf, n, sink);
}

namespace {

// The material is the one this datagram's session published, read once for the whole pass.
int handleWith(const SessionRef& session, const Material& m, const uint8_t* buf, const size_t n,
               FeedbackSink& sink) {
    Session& s = *session;
    const int handle = session.handle;
    if (n < 8 || n > dish_wire::MAX_DATAGRAM_BYTES) return 0;

    if (memcmp(buf, m.token, 4) != 0) return 0;

    const uint32_t ctr = dish_bits::loadBe32(buf + 4);

    // Downstream replay guard, mirroring the server's (first packet exempt
    // while lastRxCounter == 0).
    const uint32_t lastRx = s.lastRxCounter.load(std::memory_order_relaxed);
    if (ctr <= lastRx && lastRx != 0) return 0;

    uint8_t nonce[12] = {};
    nonce[0] = dish_wire::CRYPTO_DIR_SERVER_TO_CLIENT;
    dish_bits::storeBe32(nonce + 8, ctr);

    // Must size with the datagram ceiling not the message-set max: bound holds structurally.
    uint8_t decrypted[dish_wire::MAX_DATAGRAM_BYTES];
    unsigned long long decLen = 0;
    size_t cipherLen = n - 8;
    if (crypto_aead_chacha20poly1305_ietf_decrypt(decrypted, &decLen, nullptr, buf + 8, cipherLen,
                                                  m.token, 4, nonce, m.key) != 0) {
        return 0;
    }
    s.lastRxCounter.store(ctr, std::memory_order_relaxed);

    if (decLen < 4) return 0;
    const uint16_t msgType = dish_bits::loadBe16(decrypted);
    const uint16_t msgLen = dish_bits::loadBe16(decrypted + 2);
    countReceived(s, msgType);

    if (msgType == dish_wire::MSG_HEARTBEAT_ACK) {
        handleHeartbeatAck(s, decrypted, msgLen, decLen);
    } else if (msgType == dish_wire::MSG_SESSION_CLOSE && msgLen >= 1 && decLen >= 5) {
        // Authenticated best-effort close notify; terminal for this session.
        const auto reason = static_cast<int32_t>(decrypted[4]);
        s.closeReason.store(reason, std::memory_order_release);
        s.connectionAlive.store(false, std::memory_order_release);
        dish_log::info("Session %d close notify: reason=%d", handle, reason);
    } else if (msgType == dish_wire::MSG_RUMBLE && msgLen == dish_wire::RUMBLE_PAYLOAD_BYTES &&
               decLen >= 4 + dish_wire::RUMBLE_PAYLOAD_BYTES) {
        // 7B fixed payload: ctrlIdx, strong BE16, weak BE16, durMs BE16.
        const uint16_t strong = dish_bits::loadBe16(decrypted + 5);
        const uint16_t weakMag = dish_bits::loadBe16(decrypted + 7);
        const uint16_t durMs = dish_bits::loadBe16(decrypted + 9);
        sink.rumble(handle, decrypted[4], strong, weakMag, durMs);
    } else if (msgType == dish_wire::MSG_LIGHTBAR && msgLen == dish_wire::LIGHTBAR_PAYLOAD_BYTES &&
               decLen >= 4 + dish_wire::LIGHTBAR_PAYLOAD_BYTES) {
        // Routed like rumble: the FeedbackRouter lands it on a Direct-claimed
        // DS4/DualSense; every other target has no LED sink and drops it.
        sink.lightbar(handle, dish_wire::decodeLightbarPayload(decrypted + 4));
    } else if (msgType == dish_wire::MSG_TRIGGER_EFFECTS &&
               msgLen == 1 + dish_wire::TRIGGER_EFFECTS_PAYLOAD_BYTES &&
               decLen >= 4ULL + 1ULL + dish_wire::TRIGGER_EFFECTS_PAYLOAD_BYTES) {
        sink.triggerEffects(handle, decrypted[4], decrypted + 5);
    } else if (msgType == dish_wire::MSG_PLAYER_LEDS &&
               msgLen == dish_wire::PLAYER_LEDS_PAYLOAD_BYTES &&
               decLen >= 4 + dish_wire::PLAYER_LEDS_PAYLOAD_BYTES) {
        sink.playerLeds(handle, dish_wire::decodePlayerLedsPayload(decrypted + 4));
    } else if ((msgType == dish_wire::MSG_SPEAKER_AUDIO ||
                msgType == dish_wire::MSG_HAPTIC_AUDIO) &&
               msgLen >= dish_wire::AUDIO_WIRE_MIN_PAYLOAD_BYTES &&
               decLen >= 4 + (unsigned long long)msgLen) {
        // Queued, not decoded here: see speaker_queue.h. The haptic lane rides the same queue
        // and thread: same shape, same cadence, its own window.
        const dish_wire::AudioFrameHeader h = dish_wire::decodeAudioFrameHeader(decrypted + 4);
        const uint8_t* opus = decrypted + 4 + dish_wire::AUDIO_WIRE_HEADER_BYTES;
        const size_t opusLen = msgLen - dish_wire::AUDIO_WIRE_HEADER_BYTES;
        const int lane =
            msgType == dish_wire::MSG_HAPTIC_AUDIO ? AUDIO_LANE_HAPTICS : AUDIO_LANE_SPEAKER;
        sink.audio(handle, lane, h, opus, opusLen);
    } else if (msgType == dish_wire::MSG_MIC_LED && msgLen == dish_wire::MIC_LED_PAYLOAD_BYTES &&
               decLen >= 4 + dish_wire::MIC_LED_PAYLOAD_BYTES) {
        // Routed like the lightbar: the FeedbackRouter lands it on whichever
        // sink the slot has. A state we do not know can only come from a host
        // speaking something newer, and rendering it as a guess would be worse
        // than rendering nothing, so it is dropped here rather than clamped.
        const dish_wire::MicLedPayload led = dish_wire::decodeMicLedPayload(decrypted + 4);
        if (!dish_wire::micLedStateValid(led.state)) return 1;
        sink.micLed(handle, led);
    } else if (msgType == dish_wire::MSG_POINTER_REFUSED &&
               msgLen == dish_wire::POINTER_REFUSED_PAYLOAD_BYTES &&
               decLen >= 4 + dish_wire::POINTER_REFUSED_PAYLOAD_BYTES) {
        const dish_wire::PointerRefusedPayload pr =
            dish_wire::decodePointerRefusedPayload(decrypted + 4);
        if (!dish_wire::pointerRefusedStateValid(pr.state)) return 1;
        const bool refused = pr.state == dish_wire::POINTER_REFUSED_ACTIVE;
        s.pointerRefused.store(refused ? 1 : 0, std::memory_order_release);
        sink.pointerRefused(handle, refused);
    } else if (msgType == dish_wire::MSG_SCREEN_STATE &&
               msgLen == dish_wire::SCREEN_EPOCH_PAYLOAD_BYTES &&
               decLen >= 4 + dish_wire::SCREEN_EPOCH_PAYLOAD_BYTES) {
        if (!dish_session::screenEpochOf(s).granted) return 1;
        sink.screenState(handle, dish_wire::decodeScreenEpochPayload(decrypted + 4));
    } else if (msgType == dish_wire::MSG_SESSION_MODE &&
               msgLen == dish_wire::SESSION_MODE_PAYLOAD_BYTES &&
               decLen >= 4 + dish_wire::SESSION_MODE_PAYLOAD_BYTES) {
        const dish_wire::SessionModePayload m = dish_wire::decodeSessionModePayload(decrypted + 4);
        s.sessionMode.store(dish_session::packSessionMode(m.mode, m.reason, m.flags, m.screenEpoch),
                            std::memory_order_release);
    }
    return 1;
}

} // namespace

// AudioDispatch is the sole thread accessing SessionAudio::speaker[], so reorder + decode runs
// with zero locks and zero map lookups. Epoch changes (re-key or session reuse) reset both the
// reorder windows and the Opus decoders in place without re-entering the allocator.
int decodeSpeakerAudio(const SessionRef& session, const uint8_t ctrlIdx, const int lane,
                       const uint16_t seq, const uint8_t* opus, const size_t opusLen,
                       std::vector<int16_t>& pcm,
                       bool concealed[dish_audio::AUDIO_JITTER_MAX_EVENTS_PER_PUSH]) {
    if (!session) return 0;
    if (session->audioHandle.load(std::memory_order_acquire) != session.handle ||
        !session->audioStorage) {
        return 0;
    }
    const uint32_t epoch = session->audioEpoch.load(std::memory_order_acquire);
    dish_session::SpeakerAudioSlot& slot =
        session->audioStorage->speaker[dish_session::controllerSlot(ctrlIdx)];
    if (slot.epoch != epoch) {
        slot.speakerWindow.reset();
        slot.hapticWindow.reset();
        if (slot.speakerDecoder) slot.speakerDecoder->reset();
        if (slot.hapticDecoder) slot.hapticDecoder->reset();
        slot.epoch = epoch;
    }
    // The haptic lane is the speaker's wire format, so one decoder shape
    // serves both; only the state is per lane.
    const bool haptics = lane == AUDIO_LANE_HAPTICS;
    std::unique_ptr<dish_audio::OpusStreamDecoder>& decoder =
        haptics ? slot.hapticDecoder : slot.speakerDecoder;
    dish_audio::AudioJitterWindow& window = haptics ? slot.hapticWindow : slot.speakerWindow;
    if (!decoder) {
        decoder = dish_audio::OpusStreamDecoder::create(dish_audio::Stream::Speaker);
        if (!decoder) {
            dish_log::error("%s audio: no Opus decoder for ctrl %u", haptics ? "haptic" : "speaker",
                            (unsigned)ctrlIdx);
            return 0;
        }
    }

    const auto r = window.push(seq, opus, opusLen);
    int produced = 0;
    for (int i = 0; i < r.count; i++) {
        const auto& e = r.events[i];
        int16_t* out =
            pcm.data() + static_cast<ptrdiff_t>(produced) * dish_audio::AUDIO_SPEAKER_FRAME_SAMPLES;
        size_t frames = 0;
        if (e.kind == dish_audio::AudioJitterWindow::Event::Kind::Packet) {
            frames = decoder->decode(e.data, e.len, out, dish_audio::AUDIO_FRAME_SAMPLES);
        } else {
            // Unconditionally the FEC entry: whether the carrier holds a
            // redundant copy of the missing frame is an encoder-side decision
            // we cannot see, and libopus falls back to plain concealment by
            // itself when it does not. A null carrier means conceal blind.
            frames = decoder->decodeFec(e.fecCarrier, e.fecCarrierLen, out,
                                        dish_audio::AUDIO_FRAME_SAMPLES);
        }
        if (frames != static_cast<size_t>(dish_audio::AUDIO_FRAME_SAMPLES)) continue;
        concealed[produced] = e.kind == dish_audio::AudioJitterWindow::Event::Kind::Gap;
        produced++;
    }
    return produced;
}

} // namespace dish_receive
