// SPDX-License-Identifier: LGPL-3.0-or-later

#pragma once

#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <type_traits>

#include "audio_codec.h"
#include "audio_jitter.h"
#include "bits.h"
#include "heartbeat_thread.h"
#include "hotpath_latency.h"
#include "message_tally.h"
#include "mpmc_ring.h"
#include "tracked_mutex.h"
#include "udp_socket.h"
#include "wire_encoders.h"
#include "worker_wake.h"

namespace dish_session {

// A session addresses its pads by a 4-bit controller index (contract §Session).
inline constexpr int MAX_CONTROLLERS = 16;
inline constexpr uint32_t CTRL_INDEX_MASK = static_cast<uint32_t>(MAX_CONTROLLERS) - 1U;

// The controller slot an index from Kotlin lands on: its low bits, whatever its sign.
inline constexpr uint32_t controllerSlot(const int32_t index) {
    return dish_bits::asUint32(index) & CTRL_INDEX_MASK;
}

// The sessions the app holds at once: one per satellite it streams to.
inline constexpr size_t MAX_SESSIONS = 8;

// Bit layout of Session::heartbeatAck (0 = no enriched ack seen this session):
//   bit 63      : present (1 once an enriched ack has landed)
//   bit 40      : backendAvailable (0 or 1)
//   bits 32..39 : totalActiveControllers (u8)
//   bits 16..31 : serverEpoch (u16)
//   bits 0..15  : activeBitmap (u16)
inline constexpr uint64_t HEARTBEAT_ACK_PRESENT_BIT = uint64_t{1} << 63U;
inline constexpr uint32_t HEARTBEAT_ACK_BACKEND_SHIFT = 40;
inline constexpr uint32_t HEARTBEAT_ACK_ACTIVE_SHIFT = 32;
inline constexpr uint32_t HEARTBEAT_ACK_EPOCH_SHIFT = 16;
inline constexpr uint64_t HEARTBEAT_ACK_BACKEND_MASK = 1U;
inline constexpr uint64_t HEARTBEAT_ACK_ACTIVE_MASK = 0xFFU;
inline constexpr uint64_t HEARTBEAT_ACK_U16_MASK = 0xFFFFU;

inline constexpr uint64_t packHeartbeatAck(const bool backendAvailable, const uint8_t totalActive,
                                           const uint16_t epoch, const uint16_t activeBitmap) {
    return HEARTBEAT_ACK_PRESENT_BIT |
           (static_cast<uint64_t>(backendAvailable ? 1U : 0U) << HEARTBEAT_ACK_BACKEND_SHIFT) |
           (static_cast<uint64_t>(totalActive) << HEARTBEAT_ACK_ACTIVE_SHIFT) |
           (static_cast<uint64_t>(epoch) << HEARTBEAT_ACK_EPOCH_SHIFT) |
           static_cast<uint64_t>(activeBitmap);
}

inline constexpr bool heartbeatAckPresent(const uint64_t packed) {
    return (packed & HEARTBEAT_ACK_PRESENT_BIT) != 0U;
}

inline constexpr int32_t heartbeatAckVigemAvailable(const uint64_t packed) {
    if (!heartbeatAckPresent(packed)) return -1;
    return static_cast<int32_t>((packed >> HEARTBEAT_ACK_BACKEND_SHIFT) &
                                HEARTBEAT_ACK_BACKEND_MASK);
}

inline constexpr int32_t heartbeatAckActiveControllers(const uint64_t packed) {
    if (!heartbeatAckPresent(packed)) return -1;
    return static_cast<int32_t>((packed >> HEARTBEAT_ACK_ACTIVE_SHIFT) & HEARTBEAT_ACK_ACTIVE_MASK);
}

inline constexpr int32_t heartbeatAckServerEpoch(const uint64_t packed) {
    if (!heartbeatAckPresent(packed)) return -1;
    return static_cast<int32_t>((packed >> HEARTBEAT_ACK_EPOCH_SHIFT) & HEARTBEAT_ACK_U16_MASK);
}

inline constexpr int32_t heartbeatAckActiveBitmap(const uint64_t packed) {
    if (!heartbeatAckPresent(packed)) return -1;
    return static_cast<int32_t>(packed & HEARTBEAT_ACK_U16_MASK);
}

// Bit layout of Session::screenEpoch:
//   bits 33..63 : the open session's handle (31-bit positive int32_t, 0 once closed)
//   bit 32      : granted (the session holds the `screen` host feature)
//   bits 0..31  : the PC's screen epoch as last read, 0 before the first read
inline constexpr uint32_t SCREEN_HANDLE_SHIFT = 33U;
inline constexpr uint64_t SCREEN_GRANTED_BIT = uint64_t{1} << 32U;

inline constexpr uint64_t packScreenEpoch(const int32_t handle, const bool granted,
                                          const uint32_t epoch) {
    if (handle <= 0) return 0U;
    return (static_cast<uint64_t>(static_cast<uint32_t>(handle)) << SCREEN_HANDLE_SHIFT) |
           (granted ? SCREEN_GRANTED_BIT : 0U) | (granted ? dish_bits::u64(epoch) : 0U);
}

inline constexpr int32_t screenEpochHandle(const uint64_t packed) {
    return static_cast<int32_t>(packed >> SCREEN_HANDLE_SHIFT);
}

inline constexpr uint64_t SESSION_MODE_PRESENT_BIT = uint64_t{1} << 63U;
inline constexpr uint32_t SESSION_MODE_VALUE_SHIFT = 48U;
inline constexpr uint32_t SESSION_MODE_REASON_SHIFT = 40U;
inline constexpr uint32_t SESSION_MODE_FLAGS_SHIFT = 32U;

inline constexpr uint64_t packSessionMode(const uint8_t mode, const uint8_t reason,
                                          const uint16_t flags, const uint32_t screenEpoch) {
    return SESSION_MODE_PRESENT_BIT | (static_cast<uint64_t>(mode) << SESSION_MODE_VALUE_SHIFT) |
           (static_cast<uint64_t>(reason) << SESSION_MODE_REASON_SHIFT) |
           (static_cast<uint64_t>(flags & 0xFFU) << SESSION_MODE_FLAGS_SHIFT) |
           static_cast<uint64_t>(screenEpoch);
}

struct ScreenEpoch {
    bool granted = false;
    uint32_t epoch = 0;
};

// Per-controller outbound mic state; reset lazily when Session::audioEpoch advances on re-key or
// session reuse. `inUse` is a wait-free try-claim so an overlapping route-switch frame from two
// MicEngine Recorder threads drops cleanly instead of racing on libopus state.
struct MicAudioSlot {
    std::atomic<bool> inUse{false};
    std::unique_ptr<dish_audio::OpusStreamEncoder> encoder;
    uint16_t seq = 0;
    uint32_t epoch = 0;
};

// Per-controller inbound speaker + haptic decode state, owned solely by the AudioDispatch thread;
// reset lazily when Session::audioEpoch advances, with zero locks.
struct SpeakerAudioSlot {
    dish_audio::AudioJitterWindow speakerWindow;
    std::unique_ptr<dish_audio::OpusStreamDecoder> speakerDecoder;
    dish_audio::AudioJitterWindow hapticWindow;
    std::unique_ptr<dish_audio::OpusStreamDecoder> hapticDecoder;
    uint32_t epoch = 0;
};

// Heap-allocated once per opened session entry so SessionTable stays small on the stack while
// MicCapture and AudioDispatch run on separate cache lines with zero locks and zero maps.
struct SessionAudio {
    alignas(64) std::array<MicAudioSlot, MAX_CONTROLLERS> mic{};
    alignas(64) std::array<SpeakerAudioSlot, MAX_CONTROLLERS> speaker{};
};

// What a datagram is sealed and addressed with, as the cold path or sender thread publishes it.
// A handle of 0 is an entry no session holds.
struct Material {
    int32_t handle = 0;
    int32_t sock = -1;
    uint8_t token[4] = {};
    uint8_t key[32] = {}; // per-session key (HKDF-derived in Kotlin), never the pairing key
    sockaddr_in dest = {};
};
static_assert(std::is_trivially_copyable_v<Material>, "the material is published as words");
inline constexpr size_t MATERIAL_WORDS =
    (sizeof(Material) + sizeof(uint64_t) - 1) / sizeof(uint64_t);

// Maximum framed messages carried back-to-back in one TX ring entry (a full USB URB carries
// gamepad + motion + touch = 3 messages).
inline constexpr size_t TX_MAX_BATCH = 3;
inline constexpr size_t TX_BUFFER_BYTES =
    dish_wire::INNER_HEADER_BYTES + dish_wire::MAX_INNER_PAYLOAD_BYTES;

struct TxFrameMeta {
    uint16_t offset = 0;
    uint16_t innerLen = 0;
    uint16_t msgType = 0;
    uint8_t tally = 0;
    uint8_t controller = 0;
    bool closesStage1 = false;
};

// Optional hook installed by bench_send_path to measure end-to-end producer -> sendto latency.
using SendObserverFn = void (*)(void* context, uint16_t msgType, uint8_t controller,
                                uint8_t indexInBatch, uint8_t batchSize, bool softDrop, bool error,
                                int64_t enqueuedNs, int64_t sentNs);

struct SendObserver {
    SendObserverFn fn = nullptr;
    void* context = nullptr;
};

// One item on the session's lock-free MPSC TX ring: either a batch of 1..3 framed datagrams from
// a hot producer, or a cold control message (re-key, port swap, flush fence) processed in strict
// FIFO order by the session's dedicated sender thread.
struct TxItem {
    enum class Kind : uint8_t { Data, Rekey, SetPort, SetObserver, Fence };

    Kind kind = Kind::Data;
    int32_t handle = 0;
    uint8_t count = 0;
    uint64_t controlTicket = 0;
    TxFrameMeta meta[TX_MAX_BATCH] = {};
    uint8_t data[TX_BUFFER_BYTES] = {};
    int32_t stage1DeviceId = 0;
    int64_t stage1ReapNs = 0;
    int64_t enqueuedNs = 0;
    // Rekey payload
    uint8_t token[4] = {};
    uint8_t key[32] = {};
    int32_t protocolVersion = 1;
    // SetPort / SetObserver payload
    dish_net::DatagramPort port{};
    SendObserver observer{};
};
static_assert(std::is_trivially_copyable_v<TxItem>, "TxItem copies whole through MpmcRing");

// Per-session lock-free MPSC TX ring feeding the session's dedicated sender thread. Hot producers
// only call tryPushData() (zero locks, zero spin-waiting on sendto()); cold control callers
// serialize on controlMtx_ so only one cold caller sleeps on controlDone_ at a time.
class SessionTxQueue {
  public:
    static constexpr size_t CAPACITY = 256;
    // Reserve the last 4 slots for cold control items so a flood of data never starves
    // re-key/flush.
    static constexpr size_t DATA_HIGH_WATER = CAPACITY - 4;

    SessionTxQueue() = default;
    SessionTxQueue(const SessionTxQueue&) = delete;
    SessionTxQueue& operator=(const SessionTxQueue&) = delete;

    void resetForOpen();
    bool tryPushData(const TxItem& item) noexcept;
    // Zero-copy hot producer path: writes only active meta + exact payload bytes directly into the
    // ring cell instead of zero-initializing and copying 1476 bytes per 22-byte input packet.
    template <typename Writer> bool tryEmplaceData(Writer&& write) noexcept {
        if (stopping_.load(std::memory_order_acquire)) return false;
        if (ring_.approxDepth() >= DATA_HIGH_WATER ||
            !ring_.tryEmplace(std::forward<Writer>(write))) {
            dropped_.fetch_add(1, std::memory_order_relaxed);
            return false;
        }
        wake_.notify();
        return true;
    }
    void pushControlAndWait(TxItem item);
    bool waitForWork();
    bool tryPop(TxItem& out) noexcept { return ring_.tryPop(out); }
    template <typename Reader> bool tryConsume(Reader&& read) noexcept {
        return ring_.tryConsume(std::forward<Reader>(read));
    }
    void completeControl(uint64_t ticket) noexcept;
    void requestStop() noexcept;
    void markStopped() noexcept;
    uint64_t dropped() const noexcept { return dropped_.load(std::memory_order_relaxed); }

  private:
    bool hasWork() const noexcept {
        return stopping_.load(std::memory_order_seq_cst) || !ring_.empty();
    }

    TrackedMutex controlMtx_{"session.control"};
    dish_hot::MpmcRing<TxItem, CAPACITY> ring_;
    dish_hot::WorkerWake wake_;
    dish_hot::WorkerWake controlDone_;
    std::atomic<bool> stopping_{false};
    std::atomic<bool> stopped_{true};
    std::atomic<uint64_t> nextTicket_{0};
    std::atomic<uint64_t> completedTicket_{0};
    std::atomic<uint64_t> dropped_{0};
};

struct Session {
    // Published under a seqlock (gen odd while writing), read tear-free by the receive thread.
    std::atomic<uint32_t> gen{0};
    std::atomic<uint64_t> material[MATERIAL_WORDS] = {};

    // The handle currently open in this entry, 0 once closed. Hot producers check this before
    // pushing into tx, and the sender thread checks its private senderMaterial.handle.
    alignas(64) std::atomic<int32_t> openHandle{0};
    // 64-bit so exhaustion goes silent instead of wrapping (send_counter.h). Owned by sender thread
    // once open (tests may set it before sending or after flushTx()).
    std::atomic<uint64_t> counter{1};
    // Negotiated at session PUT; picks which MSG_TOUCHPAD / MSG_GAMEPAD_DATA frame is encoded.
    std::atomic<int32_t> protocolVersion{1};
    // Owned by the sender thread once open; tests swap via setPort() / setObserver().
    dish_net::DatagramPort port;
    SendObserver observer;
    // Sender-thread-only mirror of Material so the sender never needs a seqlock read.
    Material senderMaterial;
    std::atomic<uint32_t> sentByCtrl[MAX_CONTROLLERS] = {};
    std::atomic<uint32_t> motionByCtrl[MAX_CONTROLLERS] = {};
    std::atomic<uint32_t> sentByKind[dish_tally::SENT_KINDS] = {};
    std::atomic<uint32_t> sendErrors{0};
    // Non-null when an observer is installed, letting hot producers skip timestamping otherwise.
    std::atomic<bool> observeEnabled{false};

    // Dedicated lock-free TX ring and sender thread (allocated once on first open of this entry).
    std::unique_ptr<SessionTxQueue> tx;
    dish::HeartbeatThread sender;

    // Written by the heartbeat and receive threads, read by the JNI getters.
    alignas(64) std::atomic<int> missedAcks{0};
    std::atomic<bool> connectionAlive{true};
    std::atomic<int64_t> lastPingNs{0};

    // Downstream replay guard (server → client direction).
    std::atomic<uint32_t> lastRxCounter{0};
    // Written by the receive thread alone, once per datagram that opened.
    std::atomic<uint32_t> receivedByKind[dish_tally::RECEIVED_KINDS] = {};

    // Latest enriched heartbeat-ack material packed into one 64-bit word (0 = none seen this
    // session) so pollOccupancy and diagnostics read all four fields tear-free in a single load.
    std::atomic<uint64_t> heartbeatAck{0};

    // CLOSE_REASON_* from MSG_SESSION_CLOSE; -1 = none. Terminal for the session.
    std::atomic<int32_t> closeReason{-1};

    // Protocol 5 MSG_POINTER_REFUSED: 1 = UIPI refused active, 0 = clear.
    std::atomic<int8_t> pointerRefused{0};

    // Protocol 6: handle + `screen` grant + epoch in one atomic word (ABA-free CAS).
    std::atomic<uint64_t> screenEpoch{0};

    // Protocol 7: packed MSG_SESSION_MODE snapshot:
    // bit 63 = present, bits 48..55 = mode, bits 40..47 = reason, bits 32..39 = flags low byte,
    // bits 0..31 = screenEpoch.
    std::atomic<uint64_t> sessionMode{0};

    hotpath::RttStats rtt;

    dish::HeartbeatThread heartbeat;
    // The receive thread: started once the session is live, stopped by close before the socket
    // goes, so a receive never reads a closed or reused descriptor.
    dish::HeartbeatThread receiver;

    // Lock-free per-controller audio state (MicCapture owns mic[], AudioDispatch owns speaker[]).
    // Allocated once on first open of this entry; audioEpoch advances on open, re-key and close.
    std::unique_ptr<SessionAudio> audioStorage;
    std::atomic<int32_t> audioHandle{0};
    std::atomic<uint32_t> audioEpoch{0};

    // Cold-path helpers (tests & setup): drain all queued datagrams through the sender thread,
    // or swap the DatagramPort / bench observer without racing the sender thread.
    void flushTx();
    void setPort(dish_net::DatagramPort next);
    void setObserver(SendObserver next);
    uint64_t txDropped() const noexcept { return tx ? tx->dropped() : 0; }
};

// A session as its handle names it: the table entry and the handle a sender expects to find in it.
// Senders check the handle before pushing and the sender thread checks it before sealing, so a
// reference outliving its session sends nothing.
struct SessionRef {
    Session* entry = nullptr;
    int32_t handle = 0;

    explicit operator bool() const { return entry != nullptr; }
    Session* operator->() const { return entry; }
    Session& operator*() const { return *entry; }
};

// The material as a thread without exclusive ownership reads it: under the seqlock.
Material readMaterial(const Session& s);

// A new (token, key) pair: queued through the TX ring in strict FIFO order so all earlier
// datagrams seal under the old key and the counters, replay guard, ack state and audio streams
// restart cleanly under the new key (contract §Crypto).
void setConnectionParams(const SessionRef& ref, const uint8_t token[4], const uint8_t key[32],
                         int32_t protocolVersion);

// The session's `screen` grant and the epoch its client last read. Pure lock-free CAS keyed by
// handle; does nothing for a closed session whose entry may already be another's.
void setScreenEpoch(const SessionRef& ref, bool granted, uint32_t epoch);

ScreenEpoch screenEpochOf(const Session& s);

// MAX_SESSIONS fixed entries and a packed line of their handles that find scans without a lock.
class SessionTable {
  public:
    SessionTable() = default;
    ~SessionTable();
    SessionTable(const SessionTable&) = delete;
    SessionTable& operator=(const SessionTable&) = delete;

    // The new session's handle, or -1 when ip is not an IPv4 literal, no socket opens or every
    // entry is taken. Handles rise and are never reused.
    int open(const char* ip, int port);

    // Stops the heartbeat, receiver, and sender thread, retires audio and closes the socket;
    // an unknown handle is ignored.
    void close(int handle);

    // Lock-free; empty for a handle that is not open.
    SessionRef find(int handle);

    // Whether the handle still names the session find answered for it: a getter that read an
    // entry's state checks this afterwards, so a close in between never answers for a newer one.
    bool stillOpen(const SessionRef& s) const;

    void clearRtt();

  private:
    int indexOf(int handle) const;
    int32_t nextHandle();

    // Serialises open and close; the senders and the receive loop never take it.
    TrackedMutex openMtx_{"session.table"};
    // Under openMtx_: an entry is reserved from its open until its close has closed the socket.
    std::array<bool, MAX_SESSIONS> reserved_ = {};
    int32_t lastHandle_ = 0;
    // The open handles, published last at open and cleared first at close.
    std::array<std::atomic<int32_t>, MAX_SESSIONS> handles_ = {};
    std::array<Session, MAX_SESSIONS> sessions_;
};

} // namespace dish_session
