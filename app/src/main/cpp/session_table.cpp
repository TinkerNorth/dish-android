// SPDX-License-Identifier: LGPL-3.0-or-later

#include "session_table.h"

#include <errno.h>
#include <string.h>

#include <cstdint>
#include <thread>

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

// Seqlock write so the receive thread reads the material tear-free. Called only by the sender
// thread (during live Rekey) or by open/close while the sender thread is stopped.
void storeMaterial(Session& s, const Material& m) {
    uint64_t raw[MATERIAL_WORDS] = {};
    memcpy(raw, &m, sizeof(m));
    s.gen.fetch_add(1, std::memory_order_acq_rel);
    for (size_t i = 0; i < MATERIAL_WORDS; i++) {
        s.material[i].store(raw[i], std::memory_order_release);
    }
    s.gen.fetch_add(1, std::memory_order_release);
}

// Single-writer tally bump on the sender thread (no atomic RMW needed).
void bumpSenderTally(std::atomic<uint32_t>& tally) {
    tally.store(tally.load(std::memory_order_relaxed) + 1, std::memory_order_relaxed);
}

void countSentMeta(Session& s, const TxFrameMeta& meta) {
    const size_t controller = dish_bits::u32(meta.controller) & CTRL_INDEX_MASK;
    const auto tally = static_cast<dish_send::Tally>(meta.tally);
    if (tally == dish_send::Tally::Gamepad) bumpSenderTally(s.sentByCtrl[controller]);
    if (tally == dish_send::Tally::Motion) bumpSenderTally(s.motionByCtrl[controller]);
    const int kind = dish_tally::sentKindOf(meta.msgType);
    if (kind != dish_tally::NO_KIND) bumpSenderTally(s.sentByKind[kind]);
}

void sendOneFrame(Session& s, const Material& m, const TxItem& item, const uint8_t index) {
    const TxFrameMeta& meta = item.meta[index];
    uint32_t counter = 0;
    if (!dish_counter::acquireSendCounter(s.counter, &counter)) return;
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

    const bool needTimestamp =
        (meta.closesStage1 && item.stage1ReapNs != 0 && hotpath::enabled()) ||
        s.observer.fn != nullptr;
    const int64_t sentNs = needTimestamp ? hotpath::nowMonotonicNs() : 0;
    if (meta.closesStage1 && item.stage1ReapNs != 0 && sentNs != 0) {
        hotpath::recordStage1(item.stage1DeviceId, item.stage1ReapNs, sentNs);
    }
    if (s.observer.fn != nullptr) {
        s.observer.fn(s.observer.context, meta.msgType, meta.controller, index, item.count,
                      softDrop, error, item.enqueuedNs, sentNs);
    }
}

void applyRekey(Session& s, const TxItem& item) {
    if (s.senderMaterial.handle != item.handle) return;
    memcpy(s.senderMaterial.token, item.token, 4);
    memcpy(s.senderMaterial.key, item.key, 32);
    storeMaterial(s, s.senderMaterial);
    // Counters and audio streams restart with each (token, sessionKey) pair (contract §Crypto).
    s.counter.store(1, std::memory_order_release);
    s.protocolVersion.store(item.protocolVersion, std::memory_order_relaxed);
    s.lastRxCounter.store(0, std::memory_order_relaxed);
    s.missedAcks.store(0, std::memory_order_relaxed);
    s.connectionAlive.store(true, std::memory_order_relaxed);
    s.heartbeatAck.store(0, std::memory_order_release);
    s.closeReason.store(-1, std::memory_order_relaxed);
    s.pointerRefused.store(0, std::memory_order_relaxed);
    s.screenEpoch.store(packScreenEpoch(item.handle, false, 0U), std::memory_order_release);
    s.sessionMode.store(0, std::memory_order_release);
    s.audioEpoch.fetch_add(1, std::memory_order_release);
}

void processTxItem(Session& s, const TxItem& item) {
    switch (item.kind) {
    case TxItem::Kind::Data: {
        const Material& m = s.senderMaterial;
        if (m.handle != item.handle || m.sock < 0) return;
        for (uint8_t i = 0; i < item.count; ++i) sendOneFrame(s, m, item, i);
        return;
    }
    case TxItem::Kind::Rekey:
        applyRekey(s, item);
        s.tx->completeControl(item.controlTicket);
        return;
    case TxItem::Kind::SetPort:
        s.port = item.port;
        s.tx->completeControl(item.controlTicket);
        return;
    case TxItem::Kind::SetObserver:
        s.observer = item.observer;
        s.observeEnabled.store(item.observer.fn != nullptr, std::memory_order_release);
        s.tx->completeControl(item.controlTicket);
        return;
    case TxItem::Kind::Fence:
        s.tx->completeControl(item.controlTicket);
        return;
    }
}

void runSendLoop(Session* s) {
    const ScopedThreadRole role(ThreadRole::Send);
#ifdef __ANDROID__
    dish::elevateCurrentThreadToInputPriority();
#endif
    SessionTxQueue& tx = *s->tx;
    const auto consume = [s](const TxItem& item) { processTxItem(*s, item); };
    while (tx.waitForWork()) {
        while (tx.tryConsume(consume)) {}
    }
    // Drain anything pushed right before stop so close() lets in-flight items finish.
    while (tx.tryConsume(consume)) {}
    tx.markStopped();
}

// What a new session starts from in an entry an earlier one may have used. The entry is reserved
// and its handle not yet published, so only a stale reference can be looking, and every reader
// checks the handle before it trusts the rest.
void restartEntry(Session& s, const int32_t handle, const int sock, const sockaddr_in& dest) {
    s.heartbeat.stop();
    s.receiver.stop();
    if (s.tx) s.tx->requestStop();
    s.sender.stop();
    if (!s.tx) s.tx = std::make_unique<SessionTxQueue>();
    if (!s.audioStorage) s.audioStorage = std::make_unique<SessionAudio>();
    s.tx->resetForOpen();

    s.missedAcks.store(0);
    s.connectionAlive.store(true);
    s.lastPingNs.store(0);
    s.lastRxCounter.store(0);
    s.heartbeatAck.store(0, std::memory_order_release);
    s.closeReason.store(-1);
    s.pointerRefused.store(0);
    s.screenEpoch.store(packScreenEpoch(handle, false, 0U), std::memory_order_release);
    s.sessionMode.store(0, std::memory_order_release);
    hotpath::clearRtt(s.rtt);
    s.rtt.pings.store(0);
    s.rtt.acks.store(0);
    for (std::atomic<uint32_t>& sent : s.sentByCtrl) sent.store(0);
    for (std::atomic<uint32_t>& motion : s.motionByCtrl) motion.store(0);
    for (std::atomic<uint32_t>& sent : s.sentByKind) sent.store(0);
    for (std::atomic<uint32_t>& received : s.receivedByKind) received.store(0);
    s.sendErrors.store(0);
    s.audioEpoch.fetch_add(1, std::memory_order_release);
    s.audioHandle.store(handle, std::memory_order_release);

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
    s.openHandle.store(handle, std::memory_order_release);
    Session* const entry = &s;
    s.sender.start([entry] { runSendLoop(entry); });
}

} // namespace

void SessionTxQueue::resetForOpen() {
    const std::lock_guard<TrackedMutex> lock(controlMtx_);
    stopping_.store(false, std::memory_order_seq_cst);
    stopped_.store(false, std::memory_order_seq_cst);
    TxItem stale;
    while (ring_.tryPop(stale)) {}
    nextTicket_.store(0, std::memory_order_seq_cst);
    completedTicket_.store(0, std::memory_order_seq_cst);
    dropped_.store(0, std::memory_order_relaxed);
}

bool SessionTxQueue::tryPushData(const TxItem& item) noexcept {
    if (stopping_.load(std::memory_order_acquire)) return false;
    if (ring_.approxDepth() >= DATA_HIGH_WATER || !ring_.tryPush(item)) {
        dropped_.fetch_add(1, std::memory_order_relaxed);
        return false;
    }
    wake_.notify();
    return true;
}

void SessionTxQueue::pushControlAndWait(TxItem item) {
    const std::lock_guard<TrackedMutex> lock(controlMtx_);
    if (stopping_.load(std::memory_order_seq_cst) || stopped_.load(std::memory_order_seq_cst)) {
        return;
    }
    const uint64_t ticket = nextTicket_.fetch_add(1, std::memory_order_acq_rel) + 1;
    item.controlTicket = ticket;
    while (!ring_.tryPush(item)) {
        if (stopping_.load(std::memory_order_seq_cst) || stopped_.load(std::memory_order_seq_cst)) {
            return;
        }
        std::this_thread::yield();
    }
    wake_.notify();
    // Both completedTicket_/stopped_ and WorkerWake::sleeping_ use seq_cst to preserve the Dekker
    // handshake without lost wakeups, and the while loop absorbs any surplus semaphore token from
    // a prior raced notify() so the barrier never returns before this ticket executes.
    const auto done = [this, ticket] {
        return completedTicket_.load(std::memory_order_seq_cst) >= ticket ||
               stopped_.load(std::memory_order_seq_cst);
    };
    while (!done()) { controlDone_.sleepUnless(done); }
}

bool SessionTxQueue::waitForWork() {
    wake_.sleepUnless([this] { return hasWork(); });
    return !(stopping_.load(std::memory_order_seq_cst) && ring_.empty());
}

void SessionTxQueue::completeControl(const uint64_t ticket) noexcept {
    completedTicket_.store(ticket, std::memory_order_seq_cst);
    controlDone_.notify();
}

void SessionTxQueue::requestStop() noexcept {
    stopping_.store(true, std::memory_order_seq_cst);
    wake_.notify();
}

void SessionTxQueue::markStopped() noexcept {
    stopped_.store(true, std::memory_order_seq_cst);
    controlDone_.notify();
}

void Session::flushTx() {
    if (!tx) return;
    TxItem fence;
    fence.kind = TxItem::Kind::Fence;
    tx->pushControlAndWait(fence);
}

void Session::setPort(const dish_net::DatagramPort next) {
    if (!tx) {
        port = next;
        return;
    }
    TxItem item;
    item.kind = TxItem::Kind::SetPort;
    item.port = next;
    tx->pushControlAndWait(item);
}

void Session::setObserver(const SendObserver next) {
    if (!tx) {
        observer = next;
        observeEnabled.store(next.fn != nullptr, std::memory_order_release);
        return;
    }
    TxItem item;
    item.kind = TxItem::Kind::SetObserver;
    item.observer = next;
    tx->pushControlAndWait(item);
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
    if (s.openHandle.load(std::memory_order_acquire) != ref.handle || !s.tx) return;
    TxItem item;
    item.kind = TxItem::Kind::Rekey;
    item.handle = ref.handle;
    memcpy(item.token, token, 4);
    memcpy(item.key, key, 32);
    item.protocolVersion = protocolVersion;
    s.tx->pushControlAndWait(item);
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
    // Retire audio and stop producers from enqueueing new work for this handle.
    s.audioHandle.store(0, std::memory_order_release);
    s.audioEpoch.fetch_add(1, std::memory_order_release);
    s.screenEpoch.store(0, std::memory_order_release);
    s.openHandle.store(0, std::memory_order_release);
    // Let the sender thread finish any in-flight/queued datagrams before closing the socket.
    if (s.tx) s.tx->requestStop();
    s.sender.stop();

    const int sock = s.senderMaterial.sock;
    s.senderMaterial = Material{};
    storeMaterial(s, Material{});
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
