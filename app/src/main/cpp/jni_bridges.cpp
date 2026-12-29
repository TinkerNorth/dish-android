// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// JVM lifecycle (JNI_OnLoad), process-wide native tables/queues, upcall bridge installation,
// dispatch threads (Bridge, AudioDispatch, Feedback), and dispatch::* entry points.

#include <jni.h>
#include <sodium.h>

#include <atomic>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>

#include "audio_codec.h"
#include "bridge_connection_ids.h"
#include "bridge_queue.h"
#include "direct_feedback_router.h"
#include "dispatch.h"
#include "feedback_queue.h"
#include "jni_helpers.h"
#include "log_port.h"
#include "receive_path.h"
#include "send_path.h"
#include "session_table.h"
#include "slot_table.h"
#include "speaker_queue.h"
#include "thread_priority.h"
#include "tracked_mutex.h"
#include "usb_host.h"
#include "usb_parsers.h"
#include "wire_encoders.h"

namespace {

using dish_slots::BridgeReport;

JavaVM* g_jvm = nullptr;
jclass g_btBridgeClass = nullptr;
jmethodID g_btDispatchMethod = nullptr;

jclass g_moonlightBridgeClass = nullptr;
jmethodID g_moonlightDispatchMethod = nullptr;
jmethodID g_moonlightMotionMethod = nullptr;
jmethodID g_moonlightTouchMethod = nullptr;

jclass g_rumbleBridgeClass = nullptr;
jmethodID g_rumbleDispatchMethod = nullptr;
jclass g_feedbackBridgeClass = nullptr;
jmethodID g_feedbackLightbarMethod = nullptr;
jmethodID g_feedbackTriggerEffectsMethod = nullptr;
jmethodID g_feedbackPlayerLedsMethod = nullptr;
jmethodID g_feedbackMicLedMethod = nullptr;
jmethodID g_feedbackPointerRefusedMethod = nullptr;
jmethodID g_feedbackScreenStateMethod = nullptr;

jclass g_speakerAudioBridgeClass = nullptr;
jmethodID g_speakerAudioFrameMethod = nullptr;

jclass g_micMuteBridgeClass = nullptr;
jmethodID g_micMutePadMethod = nullptr;

jclass g_steamBleBridgeClass = nullptr;
jmethodID g_steamBleWriteMethod = nullptr;

std::atomic<int> g_heartbeatIntervalMs{dish_send::HEARTBEAT_INTERVAL_DEFAULT_MS};
dish_direct::DirectFeedbackRouter g_directFeedbackRouter;

// The input threads hand Bluetooth and Moonlight reports and the pads' mic-mute edges to the
// bridge thread, and the receive thread hands speaker audio and controller feedback to their own
// dispatch threads, through lock-free queues (bridge_queue.h, speaker_queue.h, feedback_queue.h).
dish_bridge::BridgeQueue g_bridgeQueue;
dish_session::SessionTable g_sessionTable;
dish_slots::SlotTable g_slotTable(g_sessionTable, g_bridgeQueue);
dish_receive::SpeakerQueue g_speakerQueue;
dish_receive::FeedbackQueue g_feedbackQueue;

std::thread g_bridgeDispatchThread;
std::atomic<bool> g_bridgeDispatchRunning{false};
std::thread g_audioDispatchThread;
std::atomic<bool> g_audioDispatchRunning{false};
std::thread g_feedbackDispatchThread;
std::atomic<bool> g_feedbackDispatchRunning{false};

std::once_flag g_sodiumInit;

void initSodium() {
    if (sodium_init() < 0) {
        dish_log::error("sodium_init() failed!");
        return;
    }
    dish_log::info("libsodium initialized");
}

int32_t directUsbTargetFor(const int handle, const uint8_t ctrlIdx, const uint32_t gateBit) {
    return g_directFeedbackRouter.targetDeviceFor(
        handle, ctrlIdx, gateBit,
        [](const int h, const uint8_t idx) { return g_slotTable.findSatelliteDevice(h, idx); },
        [](const int32_t deviceId) { return usbhost::isClaimedDevice(deviceId); });
}

void callMicMuteUpcall(JNIEnv* const env, const int32_t deviceId, const bool muted) {
    if (g_micMuteBridgeClass == nullptr || g_micMutePadMethod == nullptr) return;
    env->CallStaticVoidMethod(g_micMuteBridgeClass, g_micMutePadMethod, static_cast<jint>(deviceId),
                              static_cast<jboolean>(muted));
    if (env->ExceptionCheck() != JNI_FALSE) env->ExceptionClear();
}

void callPointerRefusedUpcall(JNIEnv* const env, const int32_t handle, const bool refused) {
    if (g_feedbackBridgeClass == nullptr || g_feedbackPointerRefusedMethod == nullptr) return;
    env->CallStaticVoidMethod(g_feedbackBridgeClass, g_feedbackPointerRefusedMethod,
                              static_cast<jint>(handle), static_cast<jboolean>(refused));
    if (env->ExceptionCheck() != JNI_FALSE) env->ExceptionClear();
}

// The epoch is a u32; Kotlin takes it as a long, which holds every value.
void callScreenStateUpcall(JNIEnv* const env, const int32_t handle, const uint32_t epoch) {
    if (g_feedbackBridgeClass == nullptr || g_feedbackScreenStateMethod == nullptr) return;
    env->CallStaticVoidMethod(g_feedbackBridgeClass, g_feedbackScreenStateMethod,
                              static_cast<jint>(handle), static_cast<jlong>(epoch));
    if (env->ExceptionCheck() != JNI_FALSE) env->ExceptionClear();
}

// Which static method carries this report. Answers false when the class or the method never
// resolved, which is the honest answer for a bridge Kotlin has not installed.
bool bridgeTargetFor(const BridgeReport& r, jclass& outCls, jmethodID& outMethod) {
    const bool isMoonlight = r.kind == dish_slots::SLOT_MOONLIGHT;
    outCls = isMoonlight ? g_moonlightBridgeClass : g_btBridgeClass;
    outMethod = isMoonlight ? g_moonlightDispatchMethod : g_btDispatchMethod;
    if (isMoonlight && r.payload == BridgeReport::MOTION) outMethod = g_moonlightMotionMethod;
    if (isMoonlight && r.payload == BridgeReport::TOUCH) outMethod = g_moonlightTouchMethod;
    return outCls != nullptr && outMethod != nullptr;
}

// A Moonlight session carries up to four pads on one stream, so its upcall also names which pad
// the report belongs to; the Bluetooth link is one pad by nature.
void callBridgeUpcall(JNIEnv* const env, const jclass cls, const jmethodID method,
                      const jstring connId, const BridgeReport& r) {
    const bool isMoonlight = r.kind == dish_slots::SLOT_MOONLIGHT;
    const bool isMotion = isMoonlight && r.payload == BridgeReport::MOTION;
    const bool isTouch = isMoonlight && r.payload == BridgeReport::TOUCH;

    if (isMotion) {
        env->CallStaticVoidMethod(cls, method, connId, static_cast<jint>(r.controllerNumber),
                                  static_cast<jint>(r.gyro[0]), static_cast<jint>(r.gyro[1]),
                                  static_cast<jint>(r.gyro[2]), static_cast<jint>(r.accel[0]),
                                  static_cast<jint>(r.accel[1]), static_cast<jint>(r.accel[2]),
                                  static_cast<jint>(r.timestampDeltaUs));
        return;
    }
    if (isTouch) {
        env->CallStaticVoidMethod(
            cls, method, connId, static_cast<jint>(r.controllerNumber),
            static_cast<jboolean>(r.touch.f0Active), static_cast<jint>(r.touch.f0Id),
            static_cast<jint>(r.touch.f0X), static_cast<jint>(r.touch.f0Y),
            static_cast<jboolean>(r.touch.f1Active), static_cast<jint>(r.touch.f1Id),
            static_cast<jint>(r.touch.f1X), static_cast<jint>(r.touch.f1Y),
            static_cast<jboolean>(r.touch.clickDown));
        return;
    }
    if (isMoonlight) {
        env->CallStaticVoidMethod(cls, method, connId, static_cast<jint>(r.controllerNumber),
                                  static_cast<jint>(r.wButtons), static_cast<jint>(r.bLT),
                                  static_cast<jint>(r.bRT), static_cast<jint>(r.sLX),
                                  static_cast<jint>(r.sLY), static_cast<jint>(r.sRX),
                                  static_cast<jint>(r.sRY));
        return;
    }
    env->CallStaticVoidMethod(cls, method, connId, static_cast<jint>(r.wButtons),
                              static_cast<jint>(r.bLT), static_cast<jint>(r.bRT),
                              static_cast<jint>(r.sLX), static_cast<jint>(r.sLY),
                              static_cast<jint>(r.sRX), static_cast<jint>(r.sRY));
}

// The connection-id cache's refs: a global ref to a Java string per bind, made and released on the
// bridge thread, the one thread that upcalls with them.
struct JniConnectionRefs {
    JNIEnv* const env;

    jstring make(const std::string& id) const {
        const jstring local = env->NewStringUTF(id.c_str());
        if (local == nullptr) return nullptr;
        const auto global = static_cast<jstring>(env->NewGlobalRef(local));
        env->DeleteLocalRef(local);
        return global;
    }

    void release(const jstring ref) const { env->DeleteGlobalRef(ref); }
};

// Eight binds at once keep a string each; a ninth takes an entry over in turn, which stays correct.
constexpr size_t BRIDGE_CONNECTION_REFS = 8;

// Bridge thread only.
dish_bridge::ConnectionRefCache<jstring, BRIDGE_CONNECTION_REFS> g_bridgeConnectionRefs;

void dispatchBridgeReport(JNIEnv* const env, const BridgeReport& r) {
    jclass cls = nullptr;
    jmethodID method = nullptr;
    if (!bridgeTargetFor(r, cls, method)) return;

    const JniConnectionRefs refs{env};
    const jstring connId = g_bridgeConnectionRefs.refFor(
        r.connection,
        [](const uint32_t connection) { return g_slotTable.bridgeConnectionId(connection); }, refs);
    if (connId == nullptr) {
        if (env->ExceptionCheck() != JNI_FALSE) env->ExceptionClear();
        return;
    }
    callBridgeUpcall(env, cls, method, connId, r);
    if (env->ExceptionCheck() != JNI_FALSE) env->ExceptionClear();
}

// Attaches the calling thread to the JVM for the life of a dispatch loop. Null means the attach
// failed, which that loop cannot recover from.
JNIEnv* attachDispatchThread(const char* const what) {
    JNIEnv* env = nullptr;
    const bool attached = g_jvm != nullptr && g_jvm->AttachCurrentThread(&env, nullptr) == JNI_OK;
    if (attached && env != nullptr) return env;
    dish_log::error("%s: AttachCurrentThread failed", what);
    return nullptr;
}

// The bridge queue's items, made into the Kotlin upcalls on the bridge thread.
class JniBridgeConsumer final : public dish_bridge::BridgeConsumer {
  public:
    explicit JniBridgeConsumer(JNIEnv* const env) : env_(env) {}

    void report(const BridgeReport& report) override { dispatchBridgeReport(env_, report); }

    void micMute(const int32_t deviceId, const bool muted) override {
        callMicMuteUpcall(env_, deviceId, muted);
    }

    void pointerRefused(const int32_t handle, const bool refused) override {
        callPointerRefusedUpcall(env_, handle, refused);
    }

    void screenState(const int32_t handle, const uint32_t epoch) override {
        callScreenStateUpcall(env_, handle, epoch);
    }

  private:
    JNIEnv* const env_;
};

void bridgeDispatchLoop() {
    const ScopedThreadRole role(ThreadRole::Bridge);
    JNIEnv* const env = attachDispatchThread("bridgeDispatchLoop");
    if (env == nullptr) return;
    dish::elevateCurrentThreadToInputPriority();
    dish_log::info("Bridge dispatch thread started");
    JniBridgeConsumer consumer(env);
    while (g_bridgeQueue.waitForWork()) g_bridgeQueue.drain(consumer);
    const JniConnectionRefs refs{env};
    g_bridgeConnectionRefs.releaseAll(refs);
    g_jvm->DetachCurrentThread();
    dish_log::info("Bridge dispatch thread stopped");
}

void startBridgeDispatchThread() {
    const bool was = g_bridgeDispatchRunning.exchange(true, std::memory_order_relaxed);
    if (was) return;
    g_bridgeDispatchThread = std::thread(bridgeDispatchLoop);
}

void deliverSpeakerPcm(JNIEnv* const env, const jshortArray reusableBuffer, const int handle,
                       const uint8_t ctrlIdx, const int lane, const int16_t* const pcm,
                       const bool concealed) {
    if (g_speakerAudioBridgeClass == nullptr || g_speakerAudioFrameMethod == nullptr ||
        reusableBuffer == nullptr) {
        return;
    }
    // SpeakerEngine writes the window synchronously to AudioTrack without retaining the array, so
    // the audio dispatch thread reuses a single global jshortArray with zero per-frame allocation.
    env->SetShortArrayRegion(reusableBuffer, 0, dish_audio::AUDIO_SPEAKER_FRAME_SAMPLES,
                             reinterpret_cast<const jshort*>(pcm));
    env->CallStaticVoidMethod(g_speakerAudioBridgeClass, g_speakerAudioFrameMethod,
                              static_cast<jint>(handle), static_cast<jint>(ctrlIdx),
                              static_cast<jint>(lane), reusableBuffer,
                              static_cast<jboolean>(concealed));
    if (env->ExceptionCheck() != JNI_FALSE) env->ExceptionClear();
}

// Decoded speaker and haptic audio, made into the Kotlin upcalls on the audio dispatch thread.
class JniSpeakerSink final : public dish_receive::SpeakerSink {
  public:
    JniSpeakerSink(JNIEnv* const env, const jshortArray reusableBuffer)
        : env_(env), buffer_(reusableBuffer) {}

    void pcm(const int handle, const uint8_t ctrlIdx, const int lane, const int16_t* const pcm,
             const bool concealed) override {
        deliverSpeakerPcm(env_, buffer_, handle, ctrlIdx, lane, pcm, concealed);
    }

  private:
    JNIEnv* const env_;
    jshortArray const buffer_;
};

void audioDispatchLoop() {
    const ScopedThreadRole role(ThreadRole::AudioDispatch);
    JNIEnv* const env = attachDispatchThread("audioDispatchLoop");
    if (env == nullptr) return;
    // Named for its first caller; the value it sets is URGENT_AUDIO niceness, which is exactly
    // what a 20 ms decode cadence wants.
    dish::elevateCurrentThreadToInputPriority();
    jshortArray const localBuf = env->NewShortArray(dish_audio::AUDIO_SPEAKER_FRAME_SAMPLES);
    jshortArray globalBuf = nullptr;
    if (localBuf != nullptr) {
        globalBuf = static_cast<jshortArray>(env->NewGlobalRef(localBuf));
        env->DeleteLocalRef(localBuf);
    } else if (env->ExceptionCheck() != JNI_FALSE) {
        env->ExceptionClear();
    }
    dish_log::info("Speaker audio dispatch thread started");
    JniSpeakerSink sink(env, globalBuf);
    while (g_speakerQueue.waitForWork()) g_speakerQueue.drain(g_sessionTable, sink);
    if (globalBuf != nullptr) env->DeleteGlobalRef(globalBuf);
    g_jvm->DetachCurrentThread();
    dish_log::info("Speaker audio dispatch thread stopped");
}

void startAudioDispatchThread() {
    const bool was = g_audioDispatchRunning.exchange(true, std::memory_order_relaxed);
    if (was) return;
    g_audioDispatchThread = std::thread(audioDispatchLoop);
}

// The feedback dispatch thread's consumer: runs all rumble/lightbar/trigger-effect/LED JNI upcalls
// off the URGENT_AUDIO receive thread. Trigger-effect arrays are kept immutable so DirectSurfaces
// can retain the array reference without copying; unchanged payloads reuse the last global array
// for zero allocations in steady state.
class JniFeedbackConsumer final : public dish_receive::FeedbackConsumer {
  public:
    explicit JniFeedbackConsumer(JNIEnv* const env) : env_(env) {}

    ~JniFeedbackConsumer() {
        if (lastTriggerArray_ != nullptr) {
            env_->DeleteGlobalRef(lastTriggerArray_);
            lastTriggerArray_ = nullptr;
        }
    }

    JniFeedbackConsumer(const JniFeedbackConsumer&) = delete;
    JniFeedbackConsumer& operator=(const JniFeedbackConsumer&) = delete;

    void rumble(const int handle, const uint8_t ctrlIdx, const uint16_t strong, const uint16_t weak,
                const uint16_t durationMs) override {
        if (g_rumbleBridgeClass == nullptr || g_rumbleDispatchMethod == nullptr) return;
        env_->CallStaticVoidMethod(g_rumbleBridgeClass, g_rumbleDispatchMethod,
                                   static_cast<jint>(handle), static_cast<jint>(ctrlIdx),
                                   static_cast<jint>(strong), static_cast<jint>(weak),
                                   static_cast<jint>(durationMs));
        if (env_->ExceptionCheck() != JNI_FALSE) env_->ExceptionClear();
    }

    void lightbar(const int handle, const dish_wire::LightbarPayload& lb) override {
        if (g_feedbackBridgeClass == nullptr || g_feedbackLightbarMethod == nullptr) return;
        env_->CallStaticVoidMethod(g_feedbackBridgeClass, g_feedbackLightbarMethod,
                                   static_cast<jint>(handle), static_cast<jint>(lb.ctrlIdx),
                                   static_cast<jint>(lb.r), static_cast<jint>(lb.g),
                                   static_cast<jint>(lb.b));
        if (env_->ExceptionCheck() != JNI_FALSE) env_->ExceptionClear();
    }

    void triggerEffects(const int handle, const uint8_t ctrlIdx,
                        const uint8_t* const blocks) override {
        if (g_feedbackBridgeClass == nullptr || g_feedbackTriggerEffectsMethod == nullptr) return;
        jbyteArray const array = arrayForTriggerBlocks(blocks);
        if (array == nullptr) return;
        env_->CallStaticVoidMethod(g_feedbackBridgeClass, g_feedbackTriggerEffectsMethod,
                                   static_cast<jint>(handle), static_cast<jint>(ctrlIdx), array);
        if (env_->ExceptionCheck() != JNI_FALSE) env_->ExceptionClear();
    }

    void playerLeds(const int handle, const dish_wire::PlayerLedsPayload& leds) override {
        if (g_feedbackBridgeClass == nullptr || g_feedbackPlayerLedsMethod == nullptr) return;
        env_->CallStaticVoidMethod(g_feedbackBridgeClass, g_feedbackPlayerLedsMethod,
                                   static_cast<jint>(handle), static_cast<jint>(leds.ctrlIdx),
                                   static_cast<jint>(leds.ledMask));
        if (env_->ExceptionCheck() != JNI_FALSE) env_->ExceptionClear();
    }

    void micLed(const int handle, const dish_wire::MicLedPayload& led) override {
        if (g_feedbackBridgeClass == nullptr || g_feedbackMicLedMethod == nullptr) return;
        env_->CallStaticVoidMethod(g_feedbackBridgeClass, g_feedbackMicLedMethod,
                                   static_cast<jint>(handle), static_cast<jint>(led.ctrlIdx),
                                   static_cast<jint>(led.state));
        if (env_->ExceptionCheck() != JNI_FALSE) env_->ExceptionClear();
    }

  private:
    jbyteArray arrayForTriggerBlocks(const uint8_t* const blocks) {
        if (lastTriggerArray_ != nullptr &&
            std::memcmp(lastTriggerBlocks_, blocks, sizeof(lastTriggerBlocks_)) == 0) {
            return lastTriggerArray_;
        }
        jbyteArray const local = env_->NewByteArray(dish_wire::TRIGGER_EFFECTS_PAYLOAD_BYTES);
        if (local == nullptr) {
            if (env_->ExceptionCheck() != JNI_FALSE) env_->ExceptionClear();
            return nullptr;
        }
        env_->SetByteArrayRegion(local, 0, dish_wire::TRIGGER_EFFECTS_PAYLOAD_BYTES,
                                 reinterpret_cast<const jbyte*>(blocks));
        auto* const global = static_cast<jbyteArray>(env_->NewGlobalRef(local));
        env_->DeleteLocalRef(local);
        if (global == nullptr) {
            if (env_->ExceptionCheck() != JNI_FALSE) env_->ExceptionClear();
            return nullptr;
        }
        if (lastTriggerArray_ != nullptr) env_->DeleteGlobalRef(lastTriggerArray_);
        lastTriggerArray_ = global;
        std::memcpy(lastTriggerBlocks_, blocks, sizeof(lastTriggerBlocks_));
        return lastTriggerArray_;
    }

    JNIEnv* const env_;
    jbyteArray lastTriggerArray_ = nullptr;
    uint8_t lastTriggerBlocks_[dish_wire::TRIGGER_EFFECTS_PAYLOAD_BYTES] = {};
};

void feedbackDispatchLoop() {
    const ScopedThreadRole role(ThreadRole::Feedback);
    JNIEnv* const env = attachDispatchThread("feedbackDispatchLoop");
    if (env == nullptr) return;
    dish::elevateCurrentThreadToInputPriority();
    dish_log::info("Feedback dispatch thread started");
    {
        JniFeedbackConsumer consumer(env);
        while (g_feedbackQueue.waitForWork()) g_feedbackQueue.drain(consumer);
    }
    g_jvm->DetachCurrentThread();
    dish_log::info("Feedback dispatch thread stopped");
}

void startFeedbackDispatchThread() {
    const bool was = g_feedbackDispatchRunning.exchange(true, std::memory_order_relaxed);
    if (was) return;
    g_feedbackDispatchThread = std::thread(feedbackDispatchLoop);
}

// The receive path's sink: pure lock-free copy-in to the feedback, speaker, and bridge queues.
// Zero JNI calls ever execute on the receive thread.
class JniFeedbackSink final : public dish_receive::FeedbackSink {
  public:
    void rumble(const int handle, const uint8_t ctrlIdx, const uint16_t strong, const uint16_t weak,
                const uint16_t durationMs) override {
        const int32_t directDev =
            directUsbTargetFor(handle, ctrlIdx, dish_direct::DIRECT_GATE_RUMBLE);
        if (directDev != 0) {
            usbhost::sendRumble(directDev, strong, weak,
                                dish_direct::safeDirectRumbleDurationMs(strong, weak, durationMs));
            return;
        }
        if (g_rumbleBridgeClass == nullptr) return;
        g_feedbackQueue.pushRumble(handle, ctrlIdx, strong, weak, durationMs);
    }

    void lightbar(const int handle, const dish_wire::LightbarPayload& lb) override {
        const int32_t directDev =
            directUsbTargetFor(handle, lb.ctrlIdx, dish_direct::DIRECT_GATE_LIGHTBAR);
        if (directDev != 0) {
            usbhost::sendLightbar(directDev, lb.r, lb.g, lb.b);
            return;
        }
        if (g_feedbackBridgeClass == nullptr) return;
        g_feedbackQueue.pushLightbar(handle, lb);
    }

    void triggerEffects(const int handle, const uint8_t ctrlIdx,
                        const uint8_t* const blocks) override {
        const int32_t directDev =
            directUsbTargetFor(handle, ctrlIdx, dish_direct::DIRECT_GATE_TRIGGERS);
        if (directDev != 0) {
            usbhost::sendTriggerEffects(directDev, blocks,
                                        blocks + usbparsers::TRIGGER_EFFECT_BLOCK_LEN);
            return;
        }
        if (g_feedbackBridgeClass == nullptr) return;
        g_feedbackQueue.pushTriggerEffects(handle, ctrlIdx, blocks);
    }

    void playerLeds(const int handle, const dish_wire::PlayerLedsPayload& leds) override {
        const int32_t directDev =
            directUsbTargetFor(handle, leds.ctrlIdx, dish_direct::DIRECT_GATE_PLAYER_LEDS);
        if (directDev != 0) {
            usbhost::sendPlayerLeds(directDev, leds.ledMask);
            return;
        }
        if (g_feedbackBridgeClass == nullptr) return;
        g_feedbackQueue.pushPlayerLeds(handle, leds);
    }

    void micLed(const int handle, const dish_wire::MicLedPayload& led) override {
        const int32_t directDev =
            directUsbTargetFor(handle, led.ctrlIdx, dish_direct::DIRECT_GATE_MIC_LED);
        if (directDev != 0) {
            usbhost::sendMicMuteLed(directDev, led.state);
            return;
        }
        if (g_feedbackBridgeClass == nullptr) return;
        g_feedbackQueue.pushMicLed(handle, led);
    }

    // With no playback engine installed there is nothing to decode FOR, so the frame is dropped
    // before it costs a copy.
    void audio(const int handle, const int lane, const dish_wire::AudioFrameHeader& header,
               const uint8_t* const opus, const size_t opusLen) override {
        if (g_speakerAudioBridgeClass == nullptr) return;
        g_speakerQueue.push(handle, lane, header, opus, opusLen);
    }

    void pointerRefused(const int handle, const bool refused) override {
        g_bridgeQueue.pushPointerRefused(handle, refused);
    }

    void screenState(const int handle, const uint32_t epoch) override {
        g_bridgeQueue.pushScreenState(handle, epoch);
    }
};

// The JVM as a native thread making a Bluetooth LE pad's writes sees it: attached on its first
// write and detached when the thread ends. A JVM thread is attached already and stays so.
struct BleWriteBuffer {
    jbyteArray array = nullptr;
    bool isLocal = false;
};

class JvmAttachment {
  public:
    JvmAttachment() = default;
    JvmAttachment(const JvmAttachment&) = delete;
    JvmAttachment& operator=(const JvmAttachment&) = delete;

    ~JvmAttachment() {
        // On Android ART/Bionic, ART may destroy art::Thread before Bionic runs __cxa_thread_atexit
        // for JVM threads. Always query g_jvm->GetEnv instead of dereferencing a cached JNIEnv*.
        if (g_jvm != nullptr) {
            JNIEnv* liveEnv = nullptr;
            if (g_jvm->GetEnv(reinterpret_cast<void**>(&liveEnv), JNI_VERSION_1_6) == JNI_OK &&
                liveEnv != nullptr) {
                if (bleScratch_ != nullptr) {
                    liveEnv->DeleteGlobalRef(bleScratch_);
                    bleScratch_ = nullptr;
                }
                if (attachedHere_) g_jvm->DetachCurrentThread();
            }
        }
        bleScratch_ = nullptr;
        bleScratchLen_ = 0;
        env_ = nullptr;
    }

    JNIEnv* env() {
        if (attachedHere_) return env_;
        if (g_jvm == nullptr) return nullptr;
        JNIEnv* current = nullptr;
        if (g_jvm->GetEnv(reinterpret_cast<void**>(&current), JNI_VERSION_1_6) == JNI_OK &&
            current != nullptr) {
            return current;
        }
        if (g_jvm->AttachCurrentThread(&current, nullptr) != JNI_OK || current == nullptr) {
            return nullptr;
        }
        env_ = current;
        attachedHere_ = true;
        return env_;
    }

    // Reuses a global jbyteArray ONLY on native threads attached here (OutputWorker) so 25 Hz
    // rumble refreshes allocate nothing on the JVM heap once sized. Cold JVM threads (startBlePad /
    // detachBlePad) use a short-lived local jbyteArray so no GlobalRef is ever stranded across
    // ART thread teardown.
    BleWriteBuffer acquireBleBuffer(JNIEnv* const current, const jsize len) {
        if (current == nullptr) return {};
        if (!attachedHere_) {
            jbyteArray const local = current->NewByteArray(len);
            if (local == nullptr) {
                current->ExceptionClear();
                return {};
            }
            return {local, true};
        }
        if (bleScratch_ != nullptr && bleScratchLen_ == len) return {bleScratch_, false};
        if (bleScratch_ != nullptr) {
            current->DeleteGlobalRef(bleScratch_);
            bleScratch_ = nullptr;
            bleScratchLen_ = 0;
        }
        jbyteArray const local = current->NewByteArray(len);
        if (local == nullptr) {
            current->ExceptionClear();
            return {};
        }
        bleScratch_ = static_cast<jbyteArray>(current->NewGlobalRef(local));
        current->DeleteLocalRef(local);
        if (bleScratch_ == nullptr) {
            current->ExceptionClear();
            return {};
        }
        bleScratchLen_ = len;
        return {bleScratch_, false};
    }

  private:
    JNIEnv* env_ = nullptr;
    bool attachedHere_ = false;
    jbyteArray bleScratch_ = nullptr;
    jsize bleScratchLen_ = 0;
};

JvmAttachment& attachmentOfThisThread() {
    thread_local JvmAttachment attachment;
    return attachment;
}

// A bridge method that is missing degrades to a silent bridge rather than a pending exception:
// the miss is logged once here and cleared, so a person's app never crashes for it. A release
// build cannot ship with one missing: scripts/check_jni_keeps.py fails it on its dex.
jmethodID resolveStaticMethod(JNIEnv* const env, const jclass cls, const char* const owner,
                              const char* const name, const char* const signature) {
    const jmethodID method = env->GetStaticMethodID(cls, name, signature);
    if (method != nullptr) return method;
    dish_log::error("%s.%s not found", owner, name);
    env->ExceptionClear();
    return nullptr;
}

} // namespace

namespace dish_jni {

void ensureSodiumInit() { std::call_once(g_sodiumInit, initSodium); }

dish_bridge::BridgeQueue& bridgeQueue() { return g_bridgeQueue; }
dish_session::SessionTable& sessionTable() { return g_sessionTable; }
dish_slots::SlotTable& slotTable() { return g_slotTable; }
dish_receive::SpeakerQueue& speakerQueue() { return g_speakerQueue; }
dish_receive::FeedbackQueue& feedbackQueue() { return g_feedbackQueue; }
std::atomic<int>& heartbeatIntervalMs() { return g_heartbeatIntervalMs; }
dish_direct::DirectFeedbackRouter& directFeedbackRouter() { return g_directFeedbackRouter; }

dish_receive::FeedbackSink& jniFeedbackSink() {
    static JniFeedbackSink sink;
    return sink;
}

} // namespace dish_jni

namespace dispatch {

void prewarmDevice(const int32_t deviceId) { g_slotTable.prewarmDevice(deviceId); }

void applyUsbReport(const int32_t deviceId, const gamepad::DeviceState& nu) {
    g_slotTable.applyUsbReport(deviceId, nu);
}

void resetAndPublish(const int32_t deviceId) { g_slotTable.resetAndPublish(deviceId); }

void forgetDevice(const int32_t deviceId) { g_slotTable.forgetDevice(deviceId); }

// Called on the USB reader thread, which is not attached to the JVM: hand the edge to the bridge
// thread (which is) rather than attaching per press. Nothing here touches the wire; the mute bit
// is already in the report the decoder produced.
void applyPadMicMute(const int32_t deviceId, const bool muted) {
    g_bridgeQueue.pushMicMute(deviceId, muted);
}

void applyUsbFrame(const int32_t deviceId, const dish_slots::UsbFrame& frame) {
    g_slotTable.applyUsbFrame(deviceId, frame);
}

bool writeBlePad(const int32_t padId, const uint8_t target, const uint8_t* const bytes,
                 const size_t len) {
    JvmAttachment& attachment = attachmentOfThisThread();
    JNIEnv* const env = attachment.env();
    const bool bridged =
        env != nullptr && g_steamBleBridgeClass != nullptr && g_steamBleWriteMethod != nullptr;
    if (!bridged) return false;
    const BleWriteBuffer buffer = attachment.acquireBleBuffer(env, static_cast<jsize>(len));
    if (buffer.array == nullptr) return false;
    env->SetByteArrayRegion(buffer.array, 0, static_cast<jsize>(len),
                            reinterpret_cast<const jbyte*>(bytes));
    const jboolean written = env->CallStaticBooleanMethod(
        g_steamBleBridgeClass, g_steamBleWriteMethod, static_cast<jint>(padId),
        static_cast<jint>(target), buffer.array);
    if (buffer.isLocal) env->DeleteLocalRef(buffer.array);
    if (env->ExceptionCheck() != JNI_FALSE) {
        env->ExceptionClear();
        return false;
    }
    return written == JNI_TRUE;
}

} // namespace dispatch

extern "C" {

// Class registration cannot live in JNI_OnLoad: lookups there use the system loader, not the app's.
JNIEXPORT void JNICALL Java_com_tinkernorth_dish_hotpath_input_BluetoothGamepadBridge_nativeInstall(
    JNIEnv* env, jclass bridgeCls) {
    if (g_btBridgeClass == nullptr) {
        g_btBridgeClass = static_cast<jclass>(env->NewGlobalRef(bridgeCls));
    }
    if (g_btDispatchMethod == nullptr) {
        g_btDispatchMethod = resolveStaticMethod(env, g_btBridgeClass, "BluetoothGamepadBridge",
                                                 "dispatchReport", "(Ljava/lang/String;IIIIIII)V");
    }
    startBridgeDispatchThread();
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_hotpath_input_MoonlightGamepadBridge_nativeInstall(
    JNIEnv* env, jclass bridgeCls) {
    if (g_moonlightBridgeClass == nullptr) {
        g_moonlightBridgeClass = static_cast<jclass>(env->NewGlobalRef(bridgeCls));
    }
    if (g_moonlightDispatchMethod == nullptr) {
        g_moonlightDispatchMethod =
            resolveStaticMethod(env, g_moonlightBridgeClass, "MoonlightGamepadBridge",
                                "dispatchReport", "(Ljava/lang/String;IIIIIIII)V");
    }
    if (g_moonlightMotionMethod == nullptr) {
        g_moonlightMotionMethod =
            resolveStaticMethod(env, g_moonlightBridgeClass, "MoonlightGamepadBridge",
                                "dispatchMotion", "(Ljava/lang/String;IIIIIIII)V");
    }
    if (g_moonlightTouchMethod == nullptr) {
        g_moonlightTouchMethod =
            resolveStaticMethod(env, g_moonlightBridgeClass, "MoonlightGamepadBridge",
                                "dispatchTouch", "(Ljava/lang/String;IZIIIZIIIZ)V");
    }
    startBridgeDispatchThread();
}

JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_hotpath_input_RumbleBridge_nativeInstall(JNIEnv* env, jclass bridgeCls) {
    if (g_rumbleBridgeClass == nullptr) {
        g_rumbleBridgeClass = static_cast<jclass>(env->NewGlobalRef(bridgeCls));
    }
    if (g_rumbleDispatchMethod == nullptr) {
        g_rumbleDispatchMethod = resolveStaticMethod(env, g_rumbleBridgeClass, "RumbleBridge",
                                                     "dispatchRumble", "(IIIII)V");
    }
    startFeedbackDispatchThread();
}

JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_hotpath_input_FeedbackBridge_nativeInstall(JNIEnv* env, jclass cls) {
    if (g_feedbackBridgeClass == nullptr) {
        g_feedbackBridgeClass = static_cast<jclass>(env->NewGlobalRef(cls));
    }
    if (g_feedbackLightbarMethod == nullptr) {
        g_feedbackLightbarMethod = resolveStaticMethod(env, g_feedbackBridgeClass, "FeedbackBridge",
                                                       "dispatchLightbar", "(IIIII)V");
    }
    if (g_feedbackTriggerEffectsMethod == nullptr) {
        g_feedbackTriggerEffectsMethod = resolveStaticMethod(
            env, g_feedbackBridgeClass, "FeedbackBridge", "dispatchTriggerEffects", "(II[B)V");
    }
    if (g_feedbackPlayerLedsMethod == nullptr) {
        g_feedbackPlayerLedsMethod = resolveStaticMethod(
            env, g_feedbackBridgeClass, "FeedbackBridge", "dispatchPlayerLeds", "(III)V");
    }
    if (g_feedbackMicLedMethod == nullptr) {
        g_feedbackMicLedMethod = resolveStaticMethod(env, g_feedbackBridgeClass, "FeedbackBridge",
                                                     "dispatchMicLed", "(III)V");
    }
    if (g_feedbackPointerRefusedMethod == nullptr) {
        g_feedbackPointerRefusedMethod = resolveStaticMethod(
            env, g_feedbackBridgeClass, "FeedbackBridge", "dispatchPointerRefused", "(IZ)V");
    }
    if (g_feedbackScreenStateMethod == nullptr) {
        g_feedbackScreenStateMethod = resolveStaticMethod(
            env, g_feedbackBridgeClass, "FeedbackBridge", "dispatchScreenState", "(IJ)V");
    }
    startBridgeDispatchThread();
    startFeedbackDispatchThread();
}

// A Bluetooth LE Steam Controller's writes, going UP to the app's own GATT client from the pad's
// output worker (and from its claim and its release).
JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_hotpath_input_SteamBleBridge_nativeInstall(JNIEnv* env, jclass cls) {
    if (g_steamBleBridgeClass == nullptr) {
        g_steamBleBridgeClass = static_cast<jclass>(env->NewGlobalRef(cls));
    }
    if (g_steamBleWriteMethod == nullptr) {
        g_steamBleWriteMethod =
            resolveStaticMethod(env, g_steamBleBridgeClass, "SteamBleBridge", "write", "(II[B)Z");
    }
}

// The pad's own mic-mute button, going UP. FeedbackBridge carries what the host asked the pad to
// do; this is the pad telling the app what the user did to it, and the only signal on the USB
// input path that Kotlin needs by event rather than by report.
JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_hotpath_input_MicMuteBridge_nativeInstall(JNIEnv* env, jclass cls) {
    if (g_micMuteBridgeClass == nullptr) {
        g_micMuteBridgeClass = static_cast<jclass>(env->NewGlobalRef(cls));
    }
    if (g_micMutePadMethod == nullptr) {
        g_micMutePadMethod = resolveStaticMethod(env, g_micMuteBridgeClass, "MicMuteBridge",
                                                 "dispatchPadMicMute", "(IZ)V");
    }
    startBridgeDispatchThread();
}

// Speaker audio has its own bridge rather than riding FeedbackBridge: it is a continuous stream
// with a queue and a thread behind it, not a coalesced last-value-wins signal, and its sink is an
// audio engine rather than an actuator router.
JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_hotpath_audio_SpeakerAudioBridge_nativeInstall(JNIEnv* env, jclass cls) {
    if (g_speakerAudioBridgeClass == nullptr) {
        g_speakerAudioBridgeClass = static_cast<jclass>(env->NewGlobalRef(cls));
    }
    if (g_speakerAudioFrameMethod == nullptr) {
        g_speakerAudioFrameMethod =
            resolveStaticMethod(env, g_speakerAudioBridgeClass, "SpeakerAudioBridge",
                                "dispatchAudioFrame", "(III[SZ)V");
    }
    startAudioDispatchThread();
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    g_jvm = vm;
    return JNI_VERSION_1_6;
}

} // extern "C"
