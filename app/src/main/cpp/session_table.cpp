// SPDX-License-Identifier: LGPL-3.0-or-later

#include "session_table.h"

#include <errno.h>
#include <string.h>

#include <cstdint>
#include <thread>
#include <utility>

#include <sodium.h>

#include "log_port.h"
#include "send_counter.h"
#include "send_path.h"
#ifdef __ANDROID__
#include "thread_priority.h"
#endif
#include "tracked_mutex.h"

namespace dish_session {

namespace {

Material materialOf(const uint64_t (&raw)[MATERIAL_WORDS]) {
    Material m;
    memcpy(&m, raw, sizeof(m));
    return m;
}

// Seqlock write so the receive thread reads the material tear-free. Called only under the
// TurnQueue turn (re-key / open / close) or on destruction after threads have stopped.
void storeMaterial(Session& s, const Material& m) {
    uint64_t raw[MATERIAL_WORDS] = {};
    memcpy(raw, &m, sizeof(m));
    s.gen.fetch_add(1, std::memory_order_acq_rel);
    for (size_t i = 0; i < MATERIAL_WORDS; i++) {
        s.material[i].store(raw[i], std::memory_order_release);
    }
    s.gen.fetch_add(1, std::memory_order_release);
}

void wipeMaterial(Material& m) noexcept {
    m.handle = 0;
    m.sock = -1;
    sodium_memzero(m.token, sizeof(m.token));
    sodium_memzero(m.key, sizeof(m.key));
    m.dest = sockaddr_in{};
}

// Advances audioEpoch without ever landing on 0 (0 marks non-audio TxItems).
void advanceAudioEpoch(Session& s) noexcept {
    uint32_t cur = s.audioEpoch.load(std::memory_order_relaxed);
    for (;;) {
        uint32_t next = cur + 1U;
        if (next == 0U) next = 1U;
        if (s.audioEpoch.compare_exchange_weak(cur, next, std::memory_order_release,
                                               std::memory_order_relaxed)) {
            return;
        }
    }
}

// Under the TurnQueue turn: monotonic per-slot sessionEpoch, never 0 (0 = unkeyed/closed).
uint32_t nextSessionEpoch(Session& s) noexcept {
    uint32_t next = s.lastSessionEpoch + 1U;
    if (next == 0U) next = 1U;
    s.lastSessionEpoch = next;
    return next;
}

// Single-writer tally bump under the session's exclusive send turn (no atomic RMW needed).
void bumpSenderTally(std::atomic<uint32_t>& tally) noexcept {
    tally.store(tally.load(std::memory_order_relaxed) + 1, std::memory_order_relaxed);
}

void countSentMeta(Session& s, const TxFrameMeta& meta) noexcept {
    const size_t controller = dish_bits::u32(meta.controller) & CTRL_INDEX_MASK;
    const auto tally = static_cast<dish_send::Tally>(meta.tally());
    if (tally == dish_send::Tally::Gamepad) bumpSenderTally(s.sentByCtrl[controller]);
    if (tally == dish_send::Tally::Motion) bumpSenderTally(s.motionByCtrl[controller]);
    const int kind = dish_tally::sentKindOf(meta.msgType);
    if (kind != dish_tally::NO_KIND) bumpSenderTally(s.sentByKind[kind]);
}

void sendOneFrame(Session& s, const Material& m, const TxItem& item, const uint8_t index) noexcept {
    const TxFrameMeta& meta = item.meta[index];
    const uint64_t next = s.counter.load(std::memory_order_relaxed);
    if (next > dish_counter::kCounterMaxWire) return;
    s.counter.store(next + 1, std::memory_order_release);
    const auto counter = static_cast<uint32_t>(next);
    countSentMeta(s, meta);

    uint8_t nonce[12] = {};
    nonce[0] = dish_wire::CRYPTO_DIR_CLIENT_TO_SERVER;
    dish_bits::storeBe32(nonce + 8, counter);

    uint8_t packet[dish_wire::MAX_DATAGRAM_BYTES];
    static_assert(8 + TX_BUFFER_BYTES + crypto_aead_chacha20poly1305_ietf_ABYTES == sizeof(packet),
                  "send buffer must be exactly the contract's datagram ceiling");
    memcpy(packet, m.token, 4);
    dish_bits::storeBe32(packet + 4, counter);
    unsigned long long cipherLen = 0;
    crypto_aead_chacha20poly1305_ietf_encrypt(packet + 8, &cipherLen, item.data + meta.offset,
                                              meta.innerLen, m.token, 4, nullptr, nonce, m.key);

    const size_t totalLen = 8 + static_cast<size_t>(cipherLen);
    blockingRegion("net.sendto");
    const ssize_t sent = s.port.send(s.port.context, m.sock, packet, totalLen, m.dest);
    const int sendErrno = errno;
    const bool softDrop = sent < 0 && (sendErrno == EAGAIN || sendErrno == EWOULDBLOCK);
    const bool error = !softDrop && sent != static_cast<ssize_t>(totalLen);
    if (error) bumpSenderTally(s.sendErrors);

    const bool hasStage1 =
        (item.flags & TX_ITEM_HAS_STAGE1) != 0U && meta.closesStage1() && hotpath::enabled();
    const bool hasObserver = s.observer.fn != nullptr;
    const int64_t sentNs = (hasStage1 || hasObserver) ? hotpath::nowMonotonicNs() : 0;
    if (hasStage1 && item.stage1ReapNs != 0 && sentNs != 0) {
        hotpath::recordStage1(item.stage1DeviceId, item.stage1ReapNs, sentNs);
    }
    if (hasObserver) {
        const int64_t enqueuedNs =
            (item.flags & TX_ITEM_HAS_ENQUEUED_NS) != 0U ? item.enqueuedNs : 0;
        s.observer.fn(s.observer.context, meta.msgType, meta.controller, index, item.count,
                      softDrop, error, enqueuedNs, sentNs);
    }
}

// Under the TurnQueue turn: validates sessionEpoch (rejects unkeyed epoch == 0 and pre-rekey /
// pre-close stragglers) and audioEpoch (drops stale mic frames across epoch changes), seals and
// sends all datagrams in the batch, and returns the wire-datagram count as the TurnQueue weight.
size_t sealAndSendItem(Session& s, const TxItem& item) noexcept {
    const Material& m = s.senderMaterial;
    const uint32_t currentEpoch = sessionStampEpoch(s.sessionStamp.load(std::memory_order_relaxed));
    if (m.sock < 0 || currentEpoch == 0U || item.sessionEpoch != currentEpoch) return 0U;
    if (item.audioEpoch != 0U && item.audioEpoch != s.audioEpoch.load(std::memory_order_acquire)) {
        return 0U;
    }
    const uint8_t count =
        item.count <= TX_MAX_BATCH ? item.count : static_cast<uint8_t>(TX_MAX_BATCH);
    for (uint8_t i = 0; i < count; ++i) sendOneFrame(s, m, item, i);
    return static_cast<size_t>(count);
}

bool sendWhatIsLeft(Session& s) noexcept {
    return s.tx->takeTurn(
        SessionTxQueue::kMostPerCall,
        [&s](const TxItem& item) noexcept -> size_t { return sealAndSendItem(s, item); });
}

// Bound by CAPACITY because concurrent producers may still be leaving stragglers.
void sendAllThatIsIn(Session& s, SessionTxQueue::Ring& ring) noexcept {
    const auto send = [&s](const TxItem& item) noexcept {
        static_cast<void>(sealAndSendItem(s, item));
    };
    for (size_t n = 0; n < SessionTxQueue::CAPACITY && ring.consume(send); ++n) {}
}

void discardAllThatIsIn(SessionTxQueue::Ring& ring) noexcept {
    for (size_t n = 0; n < SessionTxQueue::CAPACITY && ring.consume([](const TxItem&) noexcept {});
         ++n) {}
}

template <typename Change> void betweenDatagrams(Session& s, Change&& change) {
    if (!s.tx->alone(
            std::forward<Change>(change), SessionTxQueue::kMostPerCall,
            [&s](const TxItem& item) noexcept -> size_t { return sealAndSendItem(s, item); })) {
        s.tx->handOver();
    }
}

// The overflow and deferred sender thread: sleeps at 0 Hz on the handover semaphore until a
// caller stops at kMostPerCall datagrams with more left, or a low-priority caller (heartbeat,
// battery) defers its datagram so it never holds the send turn ahead of URGENT_AUDIO input.
void runSendLoop(Session* s) {
    const ScopedThreadRole role(ThreadRole::Send);
#ifdef __ANDROID__
    dish::elevateCurrentThreadToInputPriority();
#endif
    SessionTxQueue& tx = *s->tx;
    for (;;) {
        tx.waitHandOver();
        if (tx.stopping()) return;
        while (!sendWhatIsLeft(*s)) {}
    }
}

// What a new session starts from in an entry an earlier one may have used. The entry is reserved
// and its handle not yet published, so only a stale reference can be looking, and every reader
// checks the handle and non-zero sessionEpoch before it trusts the rest.
void restartEntry(Session& s, const int32_t handle, const int sock, const sockaddr_in& dest) {
    s.heartbeat.stop();
    s.receiver.stop();
    s.open.store(false, std::memory_order_release);
    if (s.tx) {
        s.tx->setStopping(true);
        s.tx->handOver();
    }
    s.sender.stop();
    if (!s.tx) s.tx = std::make_unique<SessionTxQueue>();
    if (!s.audioStorage) s.audioStorage = std::make_unique<SessionAudio>();
    s.tx->drainHandOvers();
    s.tx->resetDropped();

    s.missedAcks.store(0);
    s.connectionAlive.store(true);
    s.lastPingNs.store(0);
    s.lastRxCounter.store(0);
    s.heartbeatAck.store(0, std::memory_order_release);
    s.closeReason.store(-1);
    s.pointerRefused.store(0);
    s.screenEpoch.store(packScreenEpoch(handle, false, 0U), std::memory_order_release);
    s.sessionMode.store(0, std::memory_order_release);
    s.oversizeLogged.store(false, std::memory_order_relaxed);
    hotpath::clearRtt(s.rtt);
    s.rtt.pings.store(0);
    s.rtt.acks.store(0);
    for (std::atomic<uint32_t>& sent : s.sentByCtrl) sent.store(0);
    for (std::atomic<uint32_t>& motion : s.motionByCtrl) motion.store(0);
    for (std::atomic<uint32_t>& sent : s.sentByKind) sent.store(0);
    for (std::atomic<uint32_t>& received : s.receivedByKind) received.store(0);
    s.sendErrors.store(0);
    advanceAudioEpoch(s);
    s.audioHandle.store(handle, std::memory_order_release);

    betweenDatagrams(s, [&s, handle, sock, &dest](SessionTxQueue::Ring& ring) {
        // Discard any residual stragglers that entered the ring after the previous close().
        discardAllThatIsIn(ring);
        s.port = dish_net::DatagramPort{};
        s.observer = SendObserver{};
        s.observeEnabled.store(false, std::memory_order_relaxed);
        s.counter.store(1, std::memory_order_release);
        s.protocolVersion.store(1, std::memory_order_relaxed);
        Material m;
        m.handle = handle;
        m.sock = sock;
        m.dest = dest;
        s.senderMaterial = m;
        storeMaterial(s, m);
        // Unkeyed (epoch == 0) until setConnectionParams() installs the session key (B1).
        s.sessionStamp.store(packSessionStamp(handle, 0U), std::memory_order_release);
    });
    s.tx->setStopping(false);
    Session* const entry = &s;
    s.sender.start([entry] { runSendLoop(entry); });
    s.open.store(true, std::memory_order_release);
}

} // namespace

Session::~Session() {
    heartbeat.stop();
    receiver.stop();
    open.store(false, std::memory_order_release);
    if (tx) {
        tx->setStopping(true);
        tx->handOver();
    }
    sender.stop();
    if (tx) tx->drainHandOvers();
    wipeMaterial(senderMaterial);
    storeMaterial(*this, Material{});
    sessionStamp.store(0ULL, std::memory_order_release);
}

void sendOnThisThread(Session& s) noexcept {
    if (!sendWhatIsLeft(s)) s.tx->handOver();
}

void Session::flushTx() {
    if (!tx) return;
    betweenDatagrams(*this, [this](SessionTxQueue::Ring& ring) { sendAllThatIsIn(*this, ring); });
}

void Session::setPort(const dish_net::DatagramPort next) {
    if (!tx) {
        port = next;
        return;
    }
    betweenDatagrams(*this, [this, next](SessionTxQueue::Ring& ring) {
        sendAllThatIsIn(*this, ring);
        port = next;
    });
}

void Session::setObserver(const SendObserver next) {
    if (!tx) {
        observer = next;
        observeEnabled.store(next.fn != nullptr, std::memory_order_release);
        return;
    }
    betweenDatagrams(*this, [this, next](SessionTxQueue::Ring& ring) {
        sendAllThatIsIn(*this, ring);
        observer = next;
        observeEnabled.store(next.fn != nullptr, std::memory_order_release);
    });
}

Material readMaterial(const Session& s) {
    for (;;) {
        const uint32_t before = s.gen.load(std::memory_order_acquire);
        if ((before & 1u) != 0) {
            std::this_thread::yield();
            continue;
        }
        uint64_t raw[MATERIAL_WORDS];
        for (size_t i = 0; i < MATERIAL_WORDS; i++) {
            raw[i] = s.material[i].load(std::memory_order_acquire);
        }
        if (s.gen.load(std::memory_order_relaxed) == before) return materialOf(raw);
    }
}

void setConnectionParams(const SessionRef& ref, const uint8_t token[4], const uint8_t key[32],
                         const int32_t protocolVersion) {
    if (!ref) return;
    Session& s = *ref.entry;
    if (!s.open.load(std::memory_order_acquire) ||
        sessionStampHandle(s.sessionStamp.load(std::memory_order_acquire)) != ref.handle || !s.tx) {
        return;
    }
    betweenDatagrams(
        s, [&s, handle = ref.handle, token, key, protocolVersion](SessionTxQueue::Ring& ring) {
            if (s.senderMaterial.handle != handle || s.senderMaterial.sock < 0) return;
            memcpy(s.senderMaterial.token, token, 4);
            memcpy(s.senderMaterial.key, key, 32);
            storeMaterial(s, s.senderMaterial);
            // Counters and audio streams restart with each (token, sessionKey) pair (contract
            // §Crypto).
            s.counter.store(1, std::memory_order_release);
            s.protocolVersion.store(protocolVersion, std::memory_order_relaxed);
            s.lastRxCounter.store(0, std::memory_order_relaxed);
            s.missedAcks.store(0, std::memory_order_relaxed);
            s.connectionAlive.store(true, std::memory_order_relaxed);
            s.heartbeatAck.store(0, std::memory_order_release);
            s.closeReason.store(-1, std::memory_order_relaxed);
            s.pointerRefused.store(0, std::memory_order_relaxed);
            s.screenEpoch.store(packScreenEpoch(handle, false, 0U), std::memory_order_release);
            s.sessionMode.store(0, std::memory_order_release);
            s.oversizeLogged.store(false, std::memory_order_relaxed);
            advanceAudioEpoch(s);
            // Discard queued old-session datagrams before bumping sessionEpoch so >kMostPerCall
            // stale items never wake the overflow sender thread needlessly; any concurrent
            // straggler still carrying the old epoch is dropped by sealAndSendItem().
            discardAllThatIsIn(ring);
            const uint32_t nextEpoch = nextSessionEpoch(s);
            s.sessionStamp.store(packSessionStamp(handle, nextEpoch), std::memory_order_release);
        });
}

void setScreenEpoch(const SessionRef& ref, const bool granted, const uint32_t epoch) {
    if (!ref) return;
    Session& s = *ref.entry;
    uint64_t cur = s.screenEpoch.load(std::memory_order_acquire);
    while (screenEpochHandle(cur) == ref.handle) {
        const uint64_t next = packScreenEpoch(ref.handle, granted, epoch);
        if (s.screenEpoch.compare_exchange_weak(cur, next, std::memory_order_acq_rel,
                                                std::memory_order_acquire)) {
            return;
        }
    }
}

ScreenEpoch screenEpochOf(const Session& s) {
    const uint64_t packed = s.screenEpoch.load(std::memory_order_acquire);
    const bool granted = (packed & SCREEN_GRANTED_BIT) != 0U;
    return ScreenEpoch{granted, granted ? dish_bits::low32(packed) : 0U};
}

SessionTable::~SessionTable() {
    for (const std::atomic<int32_t>& handle : handles_) {
        const int32_t open = handle.load();
        if (open != 0) close(open);
    }
}

int SessionTable::open(const char* ip, const int port) {
    sockaddr_in dest = {};
    // An unparseable address (e.g. an IPv6 literal from mDNS) must fail the
    // connect, not silently stream every packet to 0.0.0.0.
    if (!dish_net::ipv4Destination(ip, port, dest)) {
        dish_log::error("openSocket: not an IPv4 literal, refusing");
        return -1;
    }
    const int sock = dish_net::openSessionSocket();
    if (sock < 0) return -1;

    int index = -1;
    int32_t handle = 0;
    {
        std::lock_guard<TrackedMutex> lock(openMtx_);
        for (size_t i = 0; i < MAX_SESSIONS && index < 0; i++) {
            if (!reserved_[i]) index = static_cast<int>(i);
        }
        if (index >= 0) {
            reserved_[static_cast<size_t>(index)] = true;
            handle = nextHandle();
        }
    }
    if (index < 0) {
        dish_log::error("openSocket: all %u sessions are open, refusing", (unsigned)MAX_SESSIONS);
        dish_net::closeSocket(sock);
        return -1;
    }
    restartEntry(sessions_[static_cast<size_t>(index)], handle, sock, dest);
    handles_[static_cast<size_t>(index)].store(handle, std::memory_order_release);
    dish_log::info("UDP session %d opened -> port %d (TOS=0x%02X)", handle, port,
                   dish_net::kSessionTos);
    return handle;
}

void SessionTable::close(const int handle) {
    int index = -1;
    {
        std::lock_guard<TrackedMutex> lock(openMtx_);
        index = indexOf(handle);
        if (index < 0) return;
        handles_[static_cast<size_t>(index)].store(0, std::memory_order_release);
    }
    Session& s = sessions_[static_cast<size_t>(index)];
    s.heartbeat.stop();
    dish_net::wakeReceiver(readMaterial(s).sock);
    s.receiver.stop();
    // Retire audio and stop new producers from enqueueing work for this handle.
    s.audioHandle.store(0, std::memory_order_release);
    advanceAudioEpoch(s);
    s.screenEpoch.store(0, std::memory_order_release);
    s.open.store(false, std::memory_order_release);

    int sock = -1;
    if (s.tx) {
        betweenDatagrams(s, [&s, &sock](SessionTxQueue::Ring& ring) {
            // Drain everything left before close() on the old socket, then detach, wipe key
            // material, invalidate sessionStamp, and discard any late stragglers.
            sendAllThatIsIn(s, ring);
            sock = s.senderMaterial.sock;
            wipeMaterial(s.senderMaterial);
            storeMaterial(s, Material{});
            s.sessionStamp.store(0ULL, std::memory_order_release);
            discardAllThatIsIn(ring);
        });
        s.tx->setStopping(true);
        s.tx->handOver();
    } else {
        sock = s.senderMaterial.sock;
        wipeMaterial(s.senderMaterial);
        storeMaterial(s, Material{});
        s.sessionStamp.store(0ULL, std::memory_order_release);
    }
    s.sender.stop();
    if (s.tx) s.tx->drainHandOvers();

    if (sock >= 0) {
        blockingRegion("net.close");
        dish_net::closeSocket(sock);
    }
    {
        std::lock_guard<TrackedMutex> lock(openMtx_);
        reserved_[static_cast<size_t>(index)] = false;
    }
    dish_log::info("UDP session %d closed", handle);
}

SessionRef SessionTable::find(const int handle) {
    const int index = indexOf(handle);
    if (index < 0) return SessionRef{};
    return SessionRef{&sessions_[static_cast<size_t>(index)], handle};
}

bool SessionTable::stillOpen(const SessionRef& s) const {
    if (!s) return false;
    const auto index = static_cast<size_t>(s.entry - sessions_.data());
    return index < MAX_SESSIONS && handles_[index].load(std::memory_order_acquire) == s.handle;
}

void SessionTable::clearRtt() {
    for (size_t i = 0; i < MAX_SESSIONS; i++) {
        if (handles_[i].load(std::memory_order_acquire) != 0) hotpath::clearRtt(sessions_[i].rtt);
    }
}

int SessionTable::indexOf(const int handle) const {
    if (handle <= 0) return -1;
    for (size_t i = 0; i < MAX_SESSIONS; i++) {
        if (handles_[i].load(std::memory_order_acquire) == handle) return static_cast<int>(i);
    }
    return -1;
}

// Rising from 1 and never 0, which marks a free entry; past INT32_MAX it starts over, skipping any
// handle still open.
int32_t SessionTable::nextHandle() {
    for (;;) {
        lastHandle_ = lastHandle_ == INT32_MAX ? 1 : lastHandle_ + 1;
        if (indexOf(lastHandle_) < 0) return lastHandle_;
    }
}

} // namespace dish_session
