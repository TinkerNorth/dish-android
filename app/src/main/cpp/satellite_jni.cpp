// SPDX-License-Identifier: LGPL-3.0-or-later

#include <jni.h>
#include <android/log.h>
#include <android/input.h>
#include <android/keycodes.h>
#include <android/looper.h>
#include <game-activity/GameActivity.h>
#include <game-activity/GameActivityEvents.h>
#include <game-activity/native_app_glue/android_native_app_glue.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <netinet/in.h>
#include <arpa/inet.h>
#include <unistd.h>
#include <errno.h>
#include <string.h>
#include <time.h>
#include <stdint.h>
#include <atomic>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <utility>
#include <vector>
#include <sodium.h>

#include "audio_codec.h"
#include "audio_jitter.h"
#include "bits.h"
#include "bridge_connection_ids.h"
#include "bridge_queue.h"
#include "dispatch.h"
#include "feedback_queue.h"
#include "gamepad_input.h"
#include "hotpath_latency.h"
#include "receive_path.h"
#include "send_counter.h"
#include "send_path.h"
#include "session_table.h"
#include "slot_table.h"
#include "speaker_queue.h"
#include "thread_priority.h"
#include "tracked_mutex.h"
#include "usb_host.h"
#include "usb_parsers.h"
#include "wire_encoders.h"

#define TAG "SatelliteJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

using dish_bridge::BridgeConnectionId;
using dish_slots::BridgeReport;
using dish_slots::SlotKind;

static std::atomic<int> g_heartbeatIntervalMs{dish_send::HEARTBEAT_INTERVAL_DEFAULT_MS};
// Lock-free gate mask for Direct-USB feedback bypass on the receive thread:
// bit 0 = rumble, bit 1 = lightbar, bit 2 = triggerEffects, bit 3 = playerLeds, bit 4 = micLed.
static constexpr uint32_t DIRECT_GATE_RUMBLE = 1U << 0U;
static constexpr uint32_t DIRECT_GATE_LIGHTBAR = 1U << 1U;
static constexpr uint32_t DIRECT_GATE_TRIGGERS = 1U << 2U;
static constexpr uint32_t DIRECT_GATE_PLAYER_LEDS = 1U << 3U;
static constexpr uint32_t DIRECT_GATE_MIC_LED = 1U << 4U;
static std::atomic<uint32_t> g_directFeedbackGates{0x1FU};

static JavaVM* g_jvm = nullptr;
static jclass g_btBridgeClass = nullptr;
static jmethodID g_btDispatchMethod = nullptr;

static jclass g_moonlightBridgeClass = nullptr;
static jmethodID g_moonlightDispatchMethod = nullptr;
static jmethodID g_moonlightMotionMethod = nullptr;
static jmethodID g_moonlightTouchMethod = nullptr;

static jclass g_rumbleBridgeClass = nullptr;
static jmethodID g_rumbleDispatchMethod = nullptr;
static jclass g_feedbackBridgeClass = nullptr;
static jmethodID g_feedbackLightbarMethod = nullptr;
static jmethodID g_feedbackTriggerEffectsMethod = nullptr;
static jmethodID g_feedbackPlayerLedsMethod = nullptr;
static jmethodID g_feedbackMicLedMethod = nullptr;
static jmethodID g_feedbackPointerRefusedMethod = nullptr;
static jmethodID g_feedbackScreenStateMethod = nullptr;

static jclass g_speakerAudioBridgeClass = nullptr;
static jmethodID g_speakerAudioFrameMethod = nullptr;

static jclass g_micMuteBridgeClass = nullptr;
static jmethodID g_micMutePadMethod = nullptr;

static jclass g_steamBleBridgeClass = nullptr;
static jmethodID g_steamBleWriteMethod = nullptr;

// The input threads hand Bluetooth and Moonlight reports and the pads' mic-mute edges to the
// bridge thread, and the receive thread hands speaker audio and controller feedback to their own
// dispatch threads, through lock-free queues (bridge_queue.h, speaker_queue.h, feedback_queue.h).
static dish_bridge::BridgeQueue g_bridgeQueue;
static dish_session::SessionTable g_sessionTable;
static dish_slots::SlotTable g_slotTable(g_sessionTable, g_bridgeQueue);
static dish_receive::SpeakerQueue g_speakerQueue;
static dish_receive::FeedbackQueue g_feedbackQueue;

static int32_t directUsbTargetFor(const int handle, const uint8_t ctrlIdx, const uint32_t gateBit) {
    if ((g_directFeedbackGates.load(std::memory_order_relaxed) & gateBit) == 0U) return 0;
    const int32_t deviceId = g_slotTable.findSatelliteDevice(handle, ctrlIdx);
    if (deviceId == 0 || !usbhost::isClaimedDevice(deviceId)) return 0;
    return deviceId;
}

static uint16_t safeDirectRumbleDurationMs(const uint16_t strong, const uint16_t weak,
                                           const uint16_t durationMs) {
    if (strong == 0U && weak == 0U) return 0U;
    static constexpr uint16_t kDefaultMs = 250U;
    static constexpr uint16_t kMaxMs = 5000U;
    if (durationMs == 0U) return kDefaultMs;
    return durationMs > kMaxMs ? kMaxMs : durationMs;
}

static std::thread g_bridgeDispatchThread;
static std::atomic<bool> g_bridgeDispatchRunning{false};
static std::thread g_audioDispatchThread;
static std::atomic<bool> g_audioDispatchRunning{false};
static std::thread g_feedbackDispatchThread;
static std::atomic<bool> g_feedbackDispatchRunning{false};

static void callMicMuteUpcall(JNIEnv* env, const int32_t deviceId, const bool muted) {
    if (g_micMuteBridgeClass == nullptr || g_micMutePadMethod == nullptr) return;
    env->CallStaticVoidMethod(g_micMuteBridgeClass, g_micMutePadMethod, (jint)deviceId,
                              (jboolean)muted);
    if (env->ExceptionCheck() != JNI_FALSE) env->ExceptionClear();
}

static void callPointerRefusedUpcall(JNIEnv* env, const int32_t handle, const bool refused) {
    if (g_feedbackBridgeClass == nullptr || g_feedbackPointerRefusedMethod == nullptr) return;
    env->CallStaticVoidMethod(g_feedbackBridgeClass, g_feedbackPointerRefusedMethod, (jint)handle,
                              (jboolean)refused);
    if (env->ExceptionCheck() != JNI_FALSE) env->ExceptionClear();
}

// The epoch is a u32; Kotlin takes it as a long, which holds every value.
static void callScreenStateUpcall(JNIEnv* env, const int32_t handle, const uint32_t epoch) {
    if (g_feedbackBridgeClass == nullptr || g_feedbackScreenStateMethod == nullptr) return;
    env->CallStaticVoidMethod(g_feedbackBridgeClass, g_feedbackScreenStateMethod, (jint)handle,
                              (jlong)epoch);
    if (env->ExceptionCheck() != JNI_FALSE) env->ExceptionClear();
}

// Which static method carries this report. Answers false when the class or the method never
// resolved, which is the honest answer for a bridge Kotlin has not installed.
static bool bridgeTargetFor(const BridgeReport& r, jclass& outCls, jmethodID& outMethod) {
    const bool isMoonlight = r.kind == dish_slots::SLOT_MOONLIGHT;
    outCls = isMoonlight ? g_moonlightBridgeClass : g_btBridgeClass;
    outMethod = isMoonlight ? g_moonlightDispatchMethod : g_btDispatchMethod;
    if (isMoonlight && r.payload == BridgeReport::MOTION) outMethod = g_moonlightMotionMethod;
    if (isMoonlight && r.payload == BridgeReport::TOUCH) outMethod = g_moonlightTouchMethod;
    return outCls != nullptr && outMethod != nullptr;
}

// A Moonlight session carries up to four pads on one stream, so its upcall also names which pad
// the report belongs to; the Bluetooth link is one pad by nature.
static void callBridgeUpcall(JNIEnv* env, jclass cls, jmethodID method, jstring connId,
                             const BridgeReport& r) {
    const bool isMoonlight = r.kind == dish_slots::SLOT_MOONLIGHT;
    const bool isMotion = isMoonlight && r.payload == BridgeReport::MOTION;
    const bool isTouch = isMoonlight && r.payload == BridgeReport::TOUCH;

    if (isMotion) {
        env->CallStaticVoidMethod(cls, method, connId, (jint)r.controllerNumber, (jint)r.gyro[0],
                                  (jint)r.gyro[1], (jint)r.gyro[2], (jint)r.accel[0],
                                  (jint)r.accel[1], (jint)r.accel[2], (jint)r.timestampDeltaUs);
        return;
    }
    if (isTouch) {
        env->CallStaticVoidMethod(
            cls, method, connId, (jint)r.controllerNumber, (jboolean)r.touch.f0Active,
            (jint)r.touch.f0Id, (jint)r.touch.f0X, (jint)r.touch.f0Y, (jboolean)r.touch.f1Active,
            (jint)r.touch.f1Id, (jint)r.touch.f1X, (jint)r.touch.f1Y, (jboolean)r.touch.clickDown);
        return;
    }
    if (isMoonlight) {
        env->CallStaticVoidMethod(cls, method, connId, (jint)r.controllerNumber, (jint)r.wButtons,
                                  (jint)r.bLT, (jint)r.bRT, (jint)r.sLX, (jint)r.sLY, (jint)r.sRX,
                                  (jint)r.sRY);
        return;
    }
    env->CallStaticVoidMethod(cls, method, connId, (jint)r.wButtons, (jint)r.bLT, (jint)r.bRT,
                              (jint)r.sLX, (jint)r.sLY, (jint)r.sRX, (jint)r.sRY);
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
static constexpr size_t BRIDGE_CONNECTION_REFS = 8;

// Bridge thread only.
static dish_bridge::ConnectionRefCache<jstring, BRIDGE_CONNECTION_REFS> g_bridgeConnectionRefs;

static void dispatchBridgeReport(JNIEnv* env, const BridgeReport& r) {
    jclass cls = nullptr;
    jmethodID method = nullptr;
    if (!bridgeTargetFor(r, cls, method)) return;

    JniConnectionRefs refs{env};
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
static JNIEnv* attachDispatchThread(const char* what) {
    JNIEnv* env = nullptr;
    const bool attached = g_jvm != nullptr && g_jvm->AttachCurrentThread(&env, nullptr) == JNI_OK;
    if (attached && env != nullptr) return env;
    LOGE("%s: AttachCurrentThread failed", what);
    return nullptr;
}

// The bridge queue's items, made into the Kotlin upcalls on the bridge thread.
class JniBridgeConsumer final : public dish_bridge::BridgeConsumer {
  public:
    explicit JniBridgeConsumer(JNIEnv* env) : env_(env) {}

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

static void bridgeDispatchLoop() {
    const ScopedThreadRole role(ThreadRole::Bridge);
    JNIEnv* env = attachDispatchThread("bridgeDispatchLoop");
    if (env == nullptr) return;
    dish::elevateCurrentThreadToInputPriority();
    LOGI("Bridge dispatch thread started");
    JniBridgeConsumer consumer(env);
    while (g_bridgeQueue.waitForWork()) g_bridgeQueue.drain(consumer);
    JniConnectionRefs refs{env};
    g_bridgeConnectionRefs.releaseAll(refs);
    g_jvm->DetachCurrentThread();
    LOGI("Bridge dispatch thread stopped");
}

static void startBridgeDispatchThread() {
    bool was = g_bridgeDispatchRunning.exchange(true, std::memory_order_relaxed);
    if (was) return;
    g_bridgeDispatchThread = std::thread(bridgeDispatchLoop);
}

static void deliverSpeakerPcm(JNIEnv* env, jshortArray reusableBuffer, int handle, uint8_t ctrlIdx,
                              int lane, const int16_t* pcm, bool concealed) {
    if (g_speakerAudioBridgeClass == nullptr || g_speakerAudioFrameMethod == nullptr ||
        reusableBuffer == nullptr) {
        return;
    }
    // SpeakerEngine writes the window synchronously to AudioTrack without retaining the array, so
    // the audio dispatch thread reuses a single global jshortArray with zero per-frame allocation.
    env->SetShortArrayRegion(reusableBuffer, 0, dish_audio::AUDIO_SPEAKER_FRAME_SAMPLES,
                             reinterpret_cast<const jshort*>(pcm));
    env->CallStaticVoidMethod(g_speakerAudioBridgeClass, g_speakerAudioFrameMethod, (jint)handle,
                              (jint)ctrlIdx, (jint)lane, reusableBuffer, (jboolean)concealed);
    if (env->ExceptionCheck() != JNI_FALSE) env->ExceptionClear();
}

// Decoded speaker and haptic audio, made into the Kotlin upcalls on the audio dispatch thread.
class JniSpeakerSink final : public dish_receive::SpeakerSink {
  public:
    JniSpeakerSink(JNIEnv* env, jshortArray reusableBuffer) : env_(env), buffer_(reusableBuffer) {}

    void pcm(const int handle, const uint8_t ctrlIdx, const int lane, const int16_t* pcm,
             const bool concealed) override {
        deliverSpeakerPcm(env_, buffer_, handle, ctrlIdx, lane, pcm, concealed);
    }

  private:
    JNIEnv* const env_;
    jshortArray const buffer_;
};

static void audioDispatchLoop() {
    const ScopedThreadRole role(ThreadRole::AudioDispatch);
    JNIEnv* env = attachDispatchThread("audioDispatchLoop");
    if (env == nullptr) return;
    // Named for its first caller; the value it sets is URGENT_AUDIO niceness, which is exactly
    // what a 20 ms decode cadence wants.
    dish::elevateCurrentThreadToInputPriority();
    jshortArray localBuf = env->NewShortArray(dish_audio::AUDIO_SPEAKER_FRAME_SAMPLES);
    jshortArray globalBuf = nullptr;
    if (localBuf != nullptr) {
        globalBuf = static_cast<jshortArray>(env->NewGlobalRef(localBuf));
        env->DeleteLocalRef(localBuf);
    } else if (env->ExceptionCheck() != JNI_FALSE) {
        env->ExceptionClear();
    }
    LOGI("Speaker audio dispatch thread started");
    JniSpeakerSink sink(env, globalBuf);
    while (g_speakerQueue.waitForWork()) g_speakerQueue.drain(g_sessionTable, sink);
    if (globalBuf != nullptr) env->DeleteGlobalRef(globalBuf);
    g_jvm->DetachCurrentThread();
    LOGI("Speaker audio dispatch thread stopped");
}

static void startAudioDispatchThread() {
    bool was = g_audioDispatchRunning.exchange(true, std::memory_order_relaxed);
    if (was) return;
    g_audioDispatchThread = std::thread(audioDispatchLoop);
}

// The feedback dispatch thread's consumer: runs all rumble/lightbar/trigger-effect/LED JNI upcalls
// off the URGENT_AUDIO receive thread. Trigger-effect arrays are kept immutable so DirectSurfaces
// can retain the array reference without copying; unchanged payloads reuse the last global array
// for zero allocations in steady state.
class JniFeedbackConsumer final : public dish_receive::FeedbackConsumer {
  public:
    explicit JniFeedbackConsumer(JNIEnv* env) : env_(env) {}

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
        env_->CallStaticVoidMethod(g_rumbleBridgeClass, g_rumbleDispatchMethod, (jint)handle,
                                   (jint)ctrlIdx, (jint)strong, (jint)weak, (jint)durationMs);
        if (env_->ExceptionCheck() != JNI_FALSE) env_->ExceptionClear();
    }

    void lightbar(const int handle, const dish_wire::LightbarPayload& lb) override {
        if (g_feedbackBridgeClass == nullptr || g_feedbackLightbarMethod == nullptr) return;
        env_->CallStaticVoidMethod(g_feedbackBridgeClass, g_feedbackLightbarMethod, (jint)handle,
                                   (jint)lb.ctrlIdx, (jint)lb.r, (jint)lb.g, (jint)lb.b);
        if (env_->ExceptionCheck() != JNI_FALSE) env_->ExceptionClear();
    }

    void triggerEffects(const int handle, const uint8_t ctrlIdx, const uint8_t* blocks) override {
        if (g_feedbackBridgeClass == nullptr || g_feedbackTriggerEffectsMethod == nullptr) return;
        jbyteArray array = arrayForTriggerBlocks(blocks);
        if (array == nullptr) return;
        env_->CallStaticVoidMethod(g_feedbackBridgeClass, g_feedbackTriggerEffectsMethod,
                                   (jint)handle, (jint)ctrlIdx, array);
        if (env_->ExceptionCheck() != JNI_FALSE) env_->ExceptionClear();
    }

    void playerLeds(const int handle, const dish_wire::PlayerLedsPayload& leds) override {
        if (g_feedbackBridgeClass == nullptr || g_feedbackPlayerLedsMethod == nullptr) return;
        env_->CallStaticVoidMethod(g_feedbackBridgeClass, g_feedbackPlayerLedsMethod, (jint)handle,
                                   (jint)leds.ctrlIdx, (jint)leds.ledMask);
        if (env_->ExceptionCheck() != JNI_FALSE) env_->ExceptionClear();
    }

    void micLed(const int handle, const dish_wire::MicLedPayload& led) override {
        if (g_feedbackBridgeClass == nullptr || g_feedbackMicLedMethod == nullptr) return;
        env_->CallStaticVoidMethod(g_feedbackBridgeClass, g_feedbackMicLedMethod, (jint)handle,
                                   (jint)led.ctrlIdx, (jint)led.state);
        if (env_->ExceptionCheck() != JNI_FALSE) env_->ExceptionClear();
    }

  private:
    jbyteArray arrayForTriggerBlocks(const uint8_t* blocks) {
        if (lastTriggerArray_ != nullptr &&
            memcmp(lastTriggerBlocks_, blocks, sizeof(lastTriggerBlocks_)) == 0) {
            return lastTriggerArray_;
        }
        jbyteArray local = env_->NewByteArray(dish_wire::TRIGGER_EFFECTS_PAYLOAD_BYTES);
        if (local == nullptr) {
            if (env_->ExceptionCheck() != JNI_FALSE) env_->ExceptionClear();
            return nullptr;
        }
        env_->SetByteArrayRegion(local, 0, dish_wire::TRIGGER_EFFECTS_PAYLOAD_BYTES,
                                 reinterpret_cast<const jbyte*>(blocks));
        auto* global = static_cast<jbyteArray>(env_->NewGlobalRef(local));
        env_->DeleteLocalRef(local);
        if (global == nullptr) {
            if (env_->ExceptionCheck() != JNI_FALSE) env_->ExceptionClear();
            return nullptr;
        }
        if (lastTriggerArray_ != nullptr) env_->DeleteGlobalRef(lastTriggerArray_);
        lastTriggerArray_ = global;
        memcpy(lastTriggerBlocks_, blocks, sizeof(lastTriggerBlocks_));
        return lastTriggerArray_;
    }

    JNIEnv* const env_;
    jbyteArray lastTriggerArray_ = nullptr;
    uint8_t lastTriggerBlocks_[dish_wire::TRIGGER_EFFECTS_PAYLOAD_BYTES] = {};
};

static void feedbackDispatchLoop() {
    const ScopedThreadRole role(ThreadRole::Feedback);
    JNIEnv* env = attachDispatchThread("feedbackDispatchLoop");
    if (env == nullptr) return;
    dish::elevateCurrentThreadToInputPriority();
    LOGI("Feedback dispatch thread started");
    {
        JniFeedbackConsumer consumer(env);
        while (g_feedbackQueue.waitForWork()) g_feedbackQueue.drain(consumer);
    }
    g_jvm->DetachCurrentThread();
    LOGI("Feedback dispatch thread stopped");
}

static void startFeedbackDispatchThread() {
    bool was = g_feedbackDispatchRunning.exchange(true, std::memory_order_relaxed);
    if (was) return;
    g_feedbackDispatchThread = std::thread(feedbackDispatchLoop);
}

// The receive path's sink: pure lock-free copy-in to the feedback, speaker, and bridge queues.
// Zero JNI calls ever execute on the receive thread.
class JniFeedbackSink final : public dish_receive::FeedbackSink {
  public:
    void rumble(const int handle, const uint8_t ctrlIdx, const uint16_t strong, const uint16_t weak,
                const uint16_t durationMs) override {
        const int32_t directDev = directUsbTargetFor(handle, ctrlIdx, DIRECT_GATE_RUMBLE);
        if (directDev != 0) {
            usbhost::sendRumble(directDev, strong, weak,
                                safeDirectRumbleDurationMs(strong, weak, durationMs));
            return;
        }
        if (g_rumbleBridgeClass == nullptr) return;
        g_feedbackQueue.pushRumble(handle, ctrlIdx, strong, weak, durationMs);
    }

    void lightbar(const int handle, const dish_wire::LightbarPayload& lb) override {
        const int32_t directDev = directUsbTargetFor(handle, lb.ctrlIdx, DIRECT_GATE_LIGHTBAR);
        if (directDev != 0) {
            usbhost::sendLightbar(directDev, lb.r, lb.g, lb.b);
            return;
        }
        if (g_feedbackBridgeClass == nullptr) return;
        g_feedbackQueue.pushLightbar(handle, lb);
    }

    void triggerEffects(const int handle, const uint8_t ctrlIdx, const uint8_t* blocks) override {
        const int32_t directDev = directUsbTargetFor(handle, ctrlIdx, DIRECT_GATE_TRIGGERS);
        if (directDev != 0) {
            usbhost::sendTriggerEffects(directDev, blocks,
                                        blocks + usbparsers::TRIGGER_EFFECT_BLOCK_LEN);
            return;
        }
        if (g_feedbackBridgeClass == nullptr) return;
        g_feedbackQueue.pushTriggerEffects(handle, ctrlIdx, blocks);
    }

    void playerLeds(const int handle, const dish_wire::PlayerLedsPayload& leds) override {
        const int32_t directDev = directUsbTargetFor(handle, leds.ctrlIdx, DIRECT_GATE_PLAYER_LEDS);
        if (directDev != 0) {
            usbhost::sendPlayerLeds(directDev, leds.ledMask);
            return;
        }
        if (g_feedbackBridgeClass == nullptr) return;
        g_feedbackQueue.pushPlayerLeds(handle, leds);
    }

    void micLed(const int handle, const dish_wire::MicLedPayload& led) override {
        const int32_t directDev = directUsbTargetFor(handle, led.ctrlIdx, DIRECT_GATE_MIC_LED);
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
               const uint8_t* opus, const size_t opusLen) override {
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

namespace dispatch {

void prewarmDevice(int32_t deviceId) { g_slotTable.prewarmDevice(deviceId); }

void applyUsbReport(int32_t deviceId, const gamepad::DeviceState& nu) {
    g_slotTable.applyUsbReport(deviceId, nu);
}

void resetAndPublish(int32_t deviceId) { g_slotTable.resetAndPublish(deviceId); }

void forgetDevice(int32_t deviceId) { g_slotTable.forgetDevice(deviceId); }

// Called on the USB reader thread, which is not attached to the JVM: hand the edge to the bridge
// thread (which is) rather than attaching per press. Nothing here touches the wire; the mute bit
// is already in the report the decoder produced.
void applyPadMicMute(int32_t deviceId, bool muted) { g_bridgeQueue.pushMicMute(deviceId, muted); }

void applyUsbFrame(int32_t deviceId, const dish_slots::UsbFrame& frame) {
    g_slotTable.applyUsbFrame(deviceId, frame);
}

} // namespace dispatch

namespace {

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
            jbyteArray local = current->NewByteArray(len);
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
        jbyteArray local = current->NewByteArray(len);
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

} // namespace

namespace dispatch {

bool writeBlePad(const int32_t padId, const uint8_t target, const uint8_t* bytes,
                 const size_t len) {
    JvmAttachment& attachment = attachmentOfThisThread();
    JNIEnv* env = attachment.env();
    const bool bridged =
        env != nullptr && g_steamBleBridgeClass != nullptr && g_steamBleWriteMethod != nullptr;
    if (!bridged) return false;
    const BleWriteBuffer buffer = attachment.acquireBleBuffer(env, static_cast<jsize>(len));
    if (buffer.array == nullptr) return false;
    env->SetByteArrayRegion(buffer.array, 0, static_cast<jsize>(len),
                            reinterpret_cast<const jbyte*>(bytes));
    const jboolean written = env->CallStaticBooleanMethod(
        g_steamBleBridgeClass, g_steamBleWriteMethod, (jint)padId, (jint)target, buffer.array);
    if (buffer.isLocal) env->DeleteLocalRef(buffer.array);
    if (env->ExceptionCheck() != JNI_FALSE) {
        env->ExceptionClear();
        return false;
    }
    return written == JNI_TRUE;
}

} // namespace dispatch

static inline float axisCur(const GameActivityMotionEvent* ev, int axis) {
    if (ev->pointerCount == 0) return 0.f;
    return ev->pointers[0].axisValues[axis];
}

// Returning true consumes the event so it can't trigger incidental View focus navigation.
static bool isGamepadSource(const int32_t source) {
    return dish_bits::hasAllBits(source, AINPUT_SOURCE_GAMEPAD) ||
           dish_bits::hasAllBits(source, AINPUT_SOURCE_JOYSTICK);
}

static_assert(gamepad::KEY_ACTION_DOWN == AKEY_EVENT_ACTION_DOWN &&
                  gamepad::KEY_ACTION_UP == AKEY_EVENT_ACTION_UP,
              "gamepad_input.h mirrors the NDK's key actions");
static_assert(gamepad::MOTION_ACTION_MOVE == AMOTION_EVENT_ACTION_MOVE &&
                  gamepad::MOTION_ACTION_CANCEL == AMOTION_EVENT_ACTION_CANCEL,
              "gamepad_input.h mirrors the NDK's motion actions");

static bool gamepadKeyFilter(const GameActivityKeyEvent* ev) {
    if (!isGamepadSource(ev->source)) return false;
    const ScopedThreadRole role(ThreadRole::UiInput);
    return g_slotTable.applyFrameworkKey(ev->deviceId, ev->keyCode, ev->action);
}

// Latest sample wins: historicals are intermediate states the next apply overwrites anyway.
static gamepad::FrameworkAxes joystickSampleOf(const GameActivityMotionEvent* ev) {
    return gamepad::FrameworkAxes{
        axisCur(ev, AMOTION_EVENT_AXIS_X),        axisCur(ev, AMOTION_EVENT_AXIS_Y),
        axisCur(ev, AMOTION_EVENT_AXIS_Z),        axisCur(ev, AMOTION_EVENT_AXIS_RZ),
        axisCur(ev, AMOTION_EVENT_AXIS_RX),       axisCur(ev, AMOTION_EVENT_AXIS_RY),
        axisCur(ev, AMOTION_EVENT_AXIS_HAT_X),    axisCur(ev, AMOTION_EVENT_AXIS_HAT_Y),
        axisCur(ev, AMOTION_EVENT_AXIS_LTRIGGER), axisCur(ev, AMOTION_EVENT_AXIS_RTRIGGER),
        axisCur(ev, AMOTION_EVENT_AXIS_BRAKE),    axisCur(ev, AMOTION_EVENT_AXIS_GAS),
    };
}

static bool gamepadMotionFilter(const GameActivityMotionEvent* ev) {
    const bool isJoystick = dish_bits::hasAllBits(ev->source, AINPUT_SOURCE_JOYSTICK);
    if (!isJoystick) return false;
    const int32_t action = dish_bits::maskedBits(ev->action, AMOTION_EVENT_ACTION_MASK);
    const ScopedThreadRole role(ThreadRole::UiInput);
    g_slotTable.applyFrameworkMotion(ev->deviceId, action, joystickSampleOf(ev));
    return true;
}

static uint64_t nowMs() {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000u + (uint64_t)ts.tv_nsec / 1000000u;
}

// The on-screen pad and the captured touchpad send from the UI thread and heal from their own
// resend threads through the same entry points; the UI thread is the process's first, tid == pid.
static ThreadRole uiOrResend() {
    return gettid() == getpid() ? ThreadRole::UiInput : ThreadRole::Resend;
}

// The session's receive thread: pure native, never attaches to the JVM, draining the socket at
// input priority until closeSocket stops it and handing feedback/audio/notices onto lock-free
// queues.
static void receiveThread(const dish_session::SessionRef& s) {
    const ScopedThreadRole role(ThreadRole::Receive);
    dish::elevateCurrentThreadToInputPriority();
    JniFeedbackSink sink;
    dish_receive::runReceiveLoop(g_sessionTable, s, sink);
}

static void heartbeatThread(const dish_session::SessionRef& s) {
    const ScopedThreadRole role(ThreadRole::Heartbeat);
    // Each ping holds its session's send gate, which the input threads wait on, so the thread runs
    // at their priority: a ping descheduled mid-send would hold every sender of the session.
    dish::elevateCurrentThreadToInputPriority();
    LOGI("Heartbeat thread started (sock=%d)", dish_session::readMaterial(*s).sock);
    dish_send::runHeartbeat(s, g_heartbeatIntervalMs);
    LOGI("Heartbeat thread stopped");
}

// GameActivity only fills AXIS_X/Y by default; opt-in to every axis the motion filter reads.
static void enableGamepadAxes() {
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_Z);
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_RZ);
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_RX);
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_RY);
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_LTRIGGER);
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_RTRIGGER);
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_BRAKE);
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_GAS);
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_HAT_X);
    GameActivityPointerAxes_enableAxis(AMOTION_EVENT_AXIS_HAT_Y);
}

// Answers whether the loop should run again: a looper error or a destroy request ends it.
static bool pumpLooperOnce(struct android_app* app) {
    int events = 0;
    struct android_poll_source* source = nullptr;
    const int result = ALooper_pollOnce(-1, nullptr, &events, (void**)&source);
    if (result == ALOOPER_POLL_ERROR) {
        LOGE("ALooper_pollOnce returned ALOOPER_POLL_ERROR");
        return false;
    }
    if (source != nullptr) source->process(source->app, source);
    return app->destroyRequested == 0;
}

// The filters consume every event inline on the input thread, so the buffers are only drained
// here; nothing reads them.
static void drainInputBuffers(struct android_app* app) {
    struct android_input_buffer* ib = android_app_swap_input_buffers(app);
    if (ib == nullptr) return;
    if (ib->motionEventsCount > 0) android_app_clear_motion_events(ib);
    if (ib->keyEventsCount > 0) android_app_clear_key_events(ib);
}

void android_main(struct android_app* app) {
    LOGI("android_main started (filter-inline input mode)");
    enableGamepadAxes();
    app->keyEventFilter = gamepadKeyFilter;
    app->motionEventFilter = gamepadMotionFilter;

    while (app->destroyRequested == 0) {
        if (!pumpLooperOnce(app)) break;
        drainInputBuffers(app);
    }
    LOGI("android_main: destroy requested, exiting");
}

// A getter's read of an open session's state: the fallback for a handle that is not open, or that
// was closed while it read.
template <typename T, typename Read>
static T readOpenSession(const jint handle, const T fallback, Read&& read) {
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s) return fallback;
    const T value = read(*s);
    return g_sessionTable.stillOpen(s) ? value : fallback;
}

extern "C" {

static std::once_flag g_sodiumInit;
static void initSodium() {
    if (sodium_init() < 0) {
        LOGE("sodium_init() failed!");
        return;
    }
    LOGI("libsodium initialized");
}
static void ensureSodiumInit() { std::call_once(g_sodiumInit, initSodium); }

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_openSocket(JNIEnv* env,
                                                                                   jobject,
                                                                                   jstring ip,
                                                                                   jint port) {
    ensureSodiumInit();
    const char* s = env->GetStringUTFChars(ip, nullptr);
    const int handle = g_sessionTable.open(s, (int)port);
    env->ReleaseStringUTFChars(ip, s);
    return handle;
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_closeSocket(JNIEnv*,
                                                                                    jobject,
                                                                                    jint handle) {
    g_sessionTable.close(handle);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_setConnectionParams(
    JNIEnv* env, jobject, jint handle, jbyteArray tokenArr, jbyteArray keyArr,
    jint protocolVersion) {
    ensureSodiumInit();
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s) return;
    jbyte* tokenBytes = env->GetByteArrayElements(tokenArr, nullptr);
    jbyte* keyBytes = env->GetByteArrayElements(keyArr, nullptr);
    dish_session::setConnectionParams(s, reinterpret_cast<const uint8_t*>(tokenBytes),
                                      reinterpret_cast<const uint8_t*>(keyBytes),
                                      (int32_t)protocolVersion);
    env->ReleaseByteArrayElements(tokenArr, tokenBytes, JNI_ABORT);
    env->ReleaseByteArrayElements(keyArr, keyBytes, JNI_ABORT);
    LOGI("Session %d params set (protocol=%d)", handle, (int)protocolVersion);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendReport(
    JNIEnv*, jobject, jint handle, jint controllerIndex, jint wB, jint bLT, jint bRT, jint sLX,
    jint sLY, jint sRX, jint sRY) {
    const ScopedThreadRole role(&uiOrResend);
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s) return;
    dish_send::XUSB_REPORT report{};
    report.wButtons = dish_bits::low16(wB);
    report.bLeftTrigger = dish_bits::lowByte(bLT);
    report.bRightTrigger = dish_bits::lowByte(bRT);
    report.sThumbLX = (int16_t)sLX;
    report.sThumbLY = (int16_t)sLY;
    report.sThumbRX = (int16_t)sRX;
    report.sThumbRY = (int16_t)sRY;
    dish_send::sendGamepadReport(s, controllerIndex, report, 0);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendMotion(
    JNIEnv*, jobject, jint handle, jint controllerIndex, jshort gyroX, jshort gyroY, jshort gyroZ,
    jshort accelX, jshort accelY, jshort accelZ, jint timestampDeltaUs) {
    const ScopedThreadRole role(ThreadRole::Sensor);
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s) return;
    const dish_send::MotionSample sample{{(int16_t)gyroX, (int16_t)gyroY, (int16_t)gyroZ},
                                         {(int16_t)accelX, (int16_t)accelY, (int16_t)accelZ},
                                         (uint32_t)timestampDeltaUs};
    dish_send::sendMotion(s, controllerIndex, sample);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendBattery(
    JNIEnv*, jobject, jint handle, jint controllerIndex, jint level, jint status) {
    const ScopedThreadRole role(ThreadRole::Battery);
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s) return;
    dish_send::sendBattery(s, controllerIndex, level, status);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendTouchpad(
    JNIEnv*, jobject, jint handle, jint controllerIndex, jboolean f0Active, jboolean f1Active,
    jboolean buttonPressed, jboolean rightPressed, jboolean middlePressed, jint f0TrackingId,
    jshort f0x, jshort f0y, jint f1TrackingId, jshort f1x, jshort f1y, jlong eventTimeMs,
    jshort scrollDelta) {
    const ScopedThreadRole role(&uiOrResend);
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s) return;
    gamepad::TouchpadState t;
    t.f0Active = f0Active == JNI_TRUE;
    t.f1Active = f1Active == JNI_TRUE;
    t.clickDown = buttonPressed == JNI_TRUE;
    t.f0Id = dish_bits::lowByte(f0TrackingId);
    t.f1Id = dish_bits::lowByte(f1TrackingId);
    t.f0X = (int16_t)f0x;
    t.f0Y = (int16_t)f0y;
    t.f1X = (int16_t)f1x;
    t.f1Y = (int16_t)f1y;
    const uint8_t idx = dish_bits::lowByte(controllerIndex);
    dish_send::sendTouchpadFrame(s, idx, t, rightPressed == JNI_TRUE, middlePressed == JNI_TRUE,
                                 dish_bits::low32(dish_bits::asUint64(eventTimeMs)),
                                 (int16_t)scrollDelta);
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendPointer(
    JNIEnv*, jobject, jint handle, jint flagsAndButtons, jint trackingIds, jshort f0x, jshort f0y,
    jshort f1x, jshort f1y, jlong eventTimeMs, jshort scrollDelta) {
    const ScopedThreadRole role(&uiOrResend);
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s) return JNI_FALSE;
    gamepad::TouchpadState t;
    t.f0Active = dish_bits::anyBit(flagsAndButtons, 0x01U);
    t.f1Active = dish_bits::anyBit(flagsAndButtons, 0x02U);
    t.clickDown = dish_bits::anyBit(flagsAndButtons, 0x04U);
    const bool rightPressed = dish_bits::anyBit(flagsAndButtons, 0x08U);
    const bool middlePressed = dish_bits::anyBit(flagsAndButtons, 0x10U);
    t.f0Id = dish_bits::lowByte(trackingIds);
    t.f1Id = dish_bits::byteOf(dish_bits::asUint32(trackingIds), 1U);
    t.f0X = (int16_t)f0x;
    t.f0Y = (int16_t)f0y;
    t.f1X = (int16_t)f1x;
    t.f1Y = (int16_t)f1y;
    const bool sent = dish_send::sendPointerFrame(
        s, t, rightPressed, middlePressed, dish_bits::low32(dish_bits::asUint64(eventTimeMs)),
        (int16_t)scrollDelta);
    return sent ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendPointerV7(
    JNIEnv*, jobject, jint handle, jint flagsAndButtons, jint trackingIds, jint finger0XY,
    jint finger1XY, jlong eventTimeMs, jint scrollsPacked, jlong eventTimeUs) {
    const ScopedThreadRole role(&uiOrResend);
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s) return JNI_FALSE;
    gamepad::TouchpadState t;
    t.f0Active = dish_bits::anyBit(flagsAndButtons, 0x01U);
    t.f1Active = dish_bits::anyBit(flagsAndButtons, 0x02U);
    t.clickDown = dish_bits::anyBit(flagsAndButtons, 0x04U);
    const bool rightPressed = dish_bits::anyBit(flagsAndButtons, 0x08U);
    const bool middlePressed = dish_bits::anyBit(flagsAndButtons, 0x10U);
    t.f0Id = dish_bits::lowByte(trackingIds);
    t.f1Id = dish_bits::byteOf(dish_bits::asUint32(trackingIds), 1U);
    const uint32_t f0 = dish_bits::asUint32(finger0XY);
    const uint32_t f1 = dish_bits::asUint32(finger1XY);
    t.f0X = static_cast<int16_t>(f0 & 0xFFFFU);
    t.f0Y = static_cast<int16_t>((f0 >> 16U) & 0xFFFFU);
    t.f1X = static_cast<int16_t>(f1 & 0xFFFFU);
    t.f1Y = static_cast<int16_t>((f1 >> 16U) & 0xFFFFU);
    const uint32_t packed = dish_bits::asUint32(scrollsPacked);
    const auto scrollV = static_cast<int16_t>(packed & 0xFFFFU);
    const auto scrollH = static_cast<int16_t>((packed >> 16U) & 0xFFFFU);
    const bool sent = dish_send::sendPointerV7Frame(
        s, t, rightPressed, middlePressed, dish_bits::low32(dish_bits::asUint64(eventTimeMs)),
        scrollV, scrollH, dish_bits::low32(dish_bits::asUint64(eventTimeUs)));
    return sent ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendKeyboard(
    JNIEnv*, jobject, jint handle, jint hidUsage, jint flags, jint modifiers, jint seq,
    jlong eventTimeUs) {
    const ScopedThreadRole role(&uiOrResend);
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s) return JNI_FALSE;
    return dish_send::sendKeyboard(s, dish_bits::low16(hidUsage), dish_bits::lowByte(flags),
                                   dish_bits::lowByte(modifiers), dish_bits::low16(seq),
                                   dish_bits::low32(dish_bits::asUint64(eventTimeUs)))
               ? JNI_TRUE
               : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendText(
    JNIEnv* env, jobject, jint handle, jint seq, jbyteArray utf8) {
    const ScopedThreadRole role(&uiOrResend);
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s || utf8 == nullptr) return JNI_FALSE;
    const jsize len = env->GetArrayLength(utf8);
    if (len <= 0 || static_cast<size_t>(len) > dish_wire::TEXT_MAX_UTF8_BYTES) return JNI_FALSE;
    uint8_t buf[dish_wire::TEXT_MAX_UTF8_BYTES];
    env->GetByteArrayRegion(utf8, 0, len, reinterpret_cast<jbyte*>(buf));
    return dish_send::sendText(s, dish_bits::low16(seq), buf, static_cast<size_t>(len)) ? JNI_TRUE
                                                                                        : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendPointerAbs(
    JNIEnv*, jobject, jint handle, jint normX, jint normY, jint buttons, jint flags, jint wheelV,
    jint wheelH, jint seq, jlong eventTimeUs) {
    const ScopedThreadRole role(&uiOrResend);
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s) return JNI_FALSE;
    return dish_send::sendPointerAbs(s, dish_bits::low16(normX), dish_bits::low16(normY),
                                     dish_bits::lowByte(buttons), dish_bits::lowByte(flags),
                                     static_cast<int16_t>(wheelV), static_cast<int16_t>(wheelH),
                                     dish_bits::low16(seq),
                                     dish_bits::low32(dish_bits::asUint64(eventTimeUs)))
               ? JNI_TRUE
               : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendPointerRel(
    JNIEnv*, jobject, jint handle, jint dx, jint dy, jint buttons, jint flags, jint wheelV,
    jint wheelH, jlong eventTimeUs) {
    const ScopedThreadRole role(&uiOrResend);
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s) return JNI_FALSE;
    return dish_send::sendPointerRel(s, static_cast<int16_t>(dx), static_cast<int16_t>(dy),
                                     dish_bits::lowByte(buttons), dish_bits::lowByte(flags),
                                     static_cast<int16_t>(wheelV), static_cast<int16_t>(wheelH),
                                     dish_bits::low32(dish_bits::asUint64(eventTimeUs)))
               ? JNI_TRUE
               : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendTouch(
    JNIEnv* env, jobject, jint handle, jint flags, jint count, jintArray packedContacts) {
    const ScopedThreadRole role(&uiOrResend);
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s || packedContacts == nullptr || count <= 0 ||
        static_cast<size_t>(count) > dish_wire::TOUCH_MAX_CONTACTS) {
        return JNI_FALSE;
    }
    if (env->GetArrayLength(packedContacts) < count * 4) return JNI_FALSE;
    jint raw[dish_wire::TOUCH_MAX_CONTACTS * 4];
    env->GetIntArrayRegion(packedContacts, 0, count * 4, raw);
    dish_wire::TouchContactWire contacts[dish_wire::TOUCH_MAX_CONTACTS];
    for (int i = 0; i < count; ++i) {
        const uint32_t w0 = dish_bits::asUint32(raw[i * 4 + 0]);
        const uint32_t w1 = dish_bits::asUint32(raw[i * 4 + 1]);
        const uint32_t w2 = dish_bits::asUint32(raw[i * 4 + 2]);
        const uint32_t w3 = dish_bits::asUint32(raw[i * 4 + 3]);
        contacts[i].pointerId = w0;
        contacts[i].eventType = static_cast<uint8_t>(w1 & 0xFFU);
        contacts[i].rotationDeg = static_cast<uint8_t>((w1 >> 8U) & 0xFFU);
        contacts[i].normX = static_cast<uint16_t>(w2 & 0xFFFFU);
        contacts[i].normY = static_cast<uint16_t>((w2 >> 16U) & 0xFFFFU);
        contacts[i].pressure = static_cast<uint16_t>(w3 & 0xFFFFU);
        contacts[i].contactRadius = static_cast<uint16_t>((w3 >> 16U) & 0xFFFFU);
    }
    return dish_send::sendTouch(s, dish_bits::lowByte(flags), contacts, static_cast<size_t>(count))
               ? JNI_TRUE
               : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendPen(
    JNIEnv*, jobject, jint handle, jint eventTypeAndTool, jint normX, jint normY, jint pressure,
    jint tiltXDeg, jint tiltYDeg, jint rotationDeg, jlong eventTimeUs) {
    const ScopedThreadRole role(&uiOrResend);
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s) return JNI_FALSE;
    const uint32_t packed = dish_bits::asUint32(eventTypeAndTool);
    return dish_send::sendPen(s, static_cast<uint8_t>(packed & 0xFFU),
                              static_cast<uint8_t>((packed >> 8U) & 0xFFU), dish_bits::low16(normX),
                              dish_bits::low16(normY), dish_bits::low16(pressure),
                              static_cast<int16_t>(tiltXDeg), static_cast<int16_t>(tiltYDeg),
                              dish_bits::low16(rotationDeg),
                              dish_bits::low32(dish_bits::asUint64(eventTimeUs)))
               ? JNI_TRUE
               : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendClipboard(
    JNIEnv* env, jobject, jint handle, jlong transferId, jint chunkIdx, jint chunkTotal,
    jint flagsAndMime, jbyteArray chunk) {
    const ScopedThreadRole role(&uiOrResend);
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s) return JNI_FALSE;
    uint8_t buf[dish_wire::CLIPBOARD_MAX_CHUNK_BYTES];
    size_t len = 0;
    if (chunk != nullptr) {
        const jsize n = env->GetArrayLength(chunk);
        if (n < 0 || static_cast<size_t>(n) > dish_wire::CLIPBOARD_MAX_CHUNK_BYTES) {
            return JNI_FALSE;
        }
        len = static_cast<size_t>(n);
        if (len > 0) env->GetByteArrayRegion(chunk, 0, n, reinterpret_cast<jbyte*>(buf));
    }
    const uint32_t packed = dish_bits::asUint32(flagsAndMime);
    return dish_send::sendClipboard(s, dish_bits::low32(dish_bits::asUint64(transferId)),
                                    dish_bits::low16(chunkIdx), dish_bits::low16(chunkTotal),
                                    static_cast<uint8_t>(packed & 0xFFU),
                                    static_cast<uint8_t>((packed >> 8U) & 0xFFU), buf, len)
               ? JNI_TRUE
               : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendSessionMode(
    JNIEnv*, jobject, jint handle, jint mode, jint reason, jint flags, jlong screenEpoch) {
    const ScopedThreadRole role(&uiOrResend);
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s) return JNI_FALSE;
    const dish_wire::SessionModePayload payload{dish_bits::lowByte(mode),
                                                dish_bits::lowByte(reason), dish_bits::low16(flags),
                                                dish_bits::low32(dish_bits::asUint64(screenEpoch))};
    return dish_send::sendSessionMode(s, payload) ? JNI_TRUE : JNI_FALSE;
}

// One 20 ms mono window straight from AudioRecord: encode it and put it on the
// wire as MSG_MIC_AUDIO. Called from the capture thread, so all of the work
// (Opus encode included) happens there rather than on the caller's.
JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendMicFrame(
    JNIEnv* env, jobject, jint handle, jint controllerIndex, jshortArray pcmMono) {
    const ScopedThreadRole role(ThreadRole::MicCapture);
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s || pcmMono == nullptr) return JNI_FALSE;
    if (env->GetArrayLength(pcmMono) != dish_audio::AUDIO_FRAME_SAMPLES) return JNI_FALSE;
    int16_t pcm[dish_audio::AUDIO_FRAME_SAMPLES];
    env->GetShortArrayRegion(pcmMono, 0, dish_audio::AUDIO_FRAME_SAMPLES,
                             reinterpret_cast<jshort*>(pcm));
    const uint8_t idx = dish_bits::lowByte(controllerIndex);
    return dish_send::sendMicFrame(s, idx, pcm) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_core_jni_SessionNative_startHeartbeat(JNIEnv*, jobject, jint handle) {
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s) return;
    if (s->heartbeat.running()) return;
    s->missedAcks.store(0);
    s->connectionAlive.store(true);
    s->heartbeat.start([s] { heartbeatThread(s); });
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_stopHeartbeat(JNIEnv*,
                                                                                      jobject,
                                                                                      jint handle) {
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s) return;
    s->heartbeat.stop();
}

JNIEXPORT jboolean JNICALL
Java_com_tinkernorth_dish_core_jni_SessionNative_isConnectionAlive(JNIEnv*, jobject, jint handle) {
    return readOpenSession<jboolean>(handle, JNI_FALSE, [](const dish_session::Session& s) {
        return s.connectionAlive.load() ? JNI_TRUE : JNI_FALSE;
    });
}

JNIEXPORT jlong JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_getPackedHeartbeatAck(
    JNIEnv*, jobject, const jint handle) {
    return readOpenSession<jlong>(handle, 0, [](const dish_session::Session& s) {
        return static_cast<jlong>(s.heartbeatAck.load(std::memory_order_acquire));
    });
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_getSessionCloseReason(
    JNIEnv*, jobject, jint handle) {
    return readOpenSession<jint>(handle, -1, [](const dish_session::Session& s) {
        return s.closeReason.load(std::memory_order_acquire);
    });
}

JNIEXPORT jlong JNICALL
Java_com_tinkernorth_dish_core_jni_SessionNative_getSendCounter(JNIEnv*, jobject, jint handle) {
    return readOpenSession<jlong>(handle, 0, [](const dish_session::Session& s) {
        return (jlong)dish_counter::sendCounterView(s.counter);
    });
}

JNIEXPORT jboolean JNICALL
Java_com_tinkernorth_dish_core_jni_SessionNative_isPointerRefused(JNIEnv*, jobject, jint handle) {
    return readOpenSession<jboolean>(handle, JNI_FALSE, [](const dish_session::Session& s) {
        return s.pointerRefused.load(std::memory_order_acquire) != 0 ? JNI_TRUE : JNI_FALSE;
    });
}

// The session's `screen` grant and the screen epoch last read, which its heartbeat then names.
JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_setScreenEpoch(
    JNIEnv*, jobject, jint handle, jboolean granted, jlong epoch) {
    dish_session::setScreenEpoch(g_sessionTable.find(handle), granted == JNI_TRUE,
                                 dish_bits::low32(dish_bits::asUint64(epoch)));
}

JNIEXPORT jlong JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_getPackedSessionMode(
    JNIEnv*, jobject, const jint handle) {
    return readOpenSession<jlong>(handle, 0, [](const dish_session::Session& s) {
        return static_cast<jlong>(s.sessionMode.load(std::memory_order_acquire));
    });
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_setDirectFeedbackGates(
    JNIEnv*, jobject, const jint mask) {
    g_directFeedbackGates.store(dish_bits::asUint32(mask) & 0x1FU, std::memory_order_relaxed);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_startReceive(JNIEnv*,
                                                                                     jobject,
                                                                                     jint handle) {
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s) return;
    s->receiver.start([s] { receiveThread(s); });
}

static std::atomic<bool> g_discoveryCancelled{false};

JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_core_jni_SessionNative_resetDiscoveryCancel(JNIEnv*, jobject) {
    g_discoveryCancelled.store(false, std::memory_order_release);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_cancelDiscovery(JNIEnv*,
                                                                                        jobject) {
    g_discoveryCancelled.store(true, std::memory_order_release);
}

JNIEXPORT jstring JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_discoverServers(
    JNIEnv* env, jobject, jint discPort, jint timeoutMs) {
    if (g_discoveryCancelled.load(std::memory_order_acquire)) { return env->NewStringUTF("[]"); }
    int sock = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
    if (sock < 0) return env->NewStringUTF("[]");
    int reuse = 1;
    setsockopt(sock, SOL_SOCKET, SO_REUSEADDR, &reuse, sizeof(reuse));
    struct sockaddr_in ba = {};
    ba.sin_family = AF_INET;
    ba.sin_port = htons((uint16_t)discPort);
    ba.sin_addr.s_addr = INADDR_ANY;
    if (bind(sock, (struct sockaddr*)&ba, sizeof(ba)) < 0) {
        LOGE("discovery bind() failed: %s", strerror(errno));
        close(sock);
        return env->NewStringUTF("[]");
    }
    struct timeval tv = {0, 100000};
    setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));
    std::string result = "[";
    bool first = true;
    std::vector<std::string> seen;
    const uint64_t deadline = nowMs() + (uint64_t)timeoutMs;
    while (nowMs() < deadline && !g_discoveryCancelled.load(std::memory_order_acquire)) {
        char buf[1024];
        struct sockaddr_in from = {};
        socklen_t fl = sizeof(from);
        int n = (int)recvfrom(sock, buf, sizeof(buf) - 1, 0, (struct sockaddr*)&from, &fl);
        if (g_discoveryCancelled.load(std::memory_order_acquire)) break;
        if (n <= 0) continue;
        buf[n] = '\0';
        if (strstr(buf, "\"service\":\"satellite\"") == nullptr) continue;
        char ip[INET_ADDRSTRLEN];
        inet_ntop(AF_INET, &from.sin_addr, ip, sizeof(ip));
        bool dup = false;
        for (auto& s : seen) {
            if (s == ip) {
                dup = true;
                break;
            }
        }
        if (dup) continue;
        seen.push_back(ip);
        std::string beacon(buf, (size_t)n);
        size_t cp = beacon.rfind('}');
        if (cp == std::string::npos) continue;
        std::string entry = beacon.substr(0, cp) + ",\"ip\":\"" + ip + "\"}";
        if (!first) result += ',';
        first = false;
        result += entry;
        LOGI("Discovered: %s", ip);
    }
    close(sock);
    result += ']';
    return env->NewStringUTF(result.c_str());
}

JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_bindPhysicalSlotSatellite(
    JNIEnv*, jobject, jint deviceId, jint sessionHandle, jint controllerIndex) {
    const ScopedThreadRole role(ThreadRole::Binding);
    g_slotTable.bindSatellite(deviceId, sessionHandle, controllerIndex);
}

// An empty id names no connection, as a missing one does: the slot then publishes nothing.
static BridgeConnectionId bridgeConnectionIdOf(const char* utf) {
    if (utf == nullptr || utf[0] == '\0') return nullptr;
    return std::make_shared<const std::string>(utf);
}

static void bindPhysicalSlotBridge(JNIEnv* env, jint deviceId, jstring connectionId, SlotKind kind,
                                   jint controllerIndex) {
    const ScopedThreadRole role(ThreadRole::Binding);
    const char* cstr = env->GetStringUTFChars(connectionId, nullptr);
    BridgeConnectionId id = bridgeConnectionIdOf(cstr);
    if (cstr != nullptr) env->ReleaseStringUTFChars(connectionId, cstr);
    g_slotTable.bindBridge(deviceId, std::move(id), kind, controllerIndex);
}

JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_bindPhysicalSlotBluetooth(
    JNIEnv* env, jobject, jint deviceId, jstring connectionId) {
    bindPhysicalSlotBridge(env, deviceId, connectionId, dish_slots::SLOT_BLUETOOTH, -1);
}

JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_bindPhysicalSlotMoonlight(
    JNIEnv* env, jobject, jint deviceId, jstring connectionId, jint controllerNumber) {
    bindPhysicalSlotBridge(env, deviceId, connectionId, dish_slots::SLOT_MOONLIGHT,
                           controllerNumber);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_unbindPhysicalSlot(
    JNIEnv*, jobject, jint deviceId) {
    const ScopedThreadRole role(ThreadRole::Binding);
    g_slotTable.unbind(deviceId);
}

JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_clearAllPhysicalSlots(JNIEnv*, jobject) {
    const ScopedThreadRole role(ThreadRole::Binding);
    g_slotTable.clearAll();
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_forgetPhysicalDevice(
    JNIEnv*, jobject, jint deviceId) {
    dispatch::forgetDevice((int32_t)deviceId);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_setDeviceDeadzones(
    JNIEnv*, jobject, jint deviceId, jfloat flatX, jfloat flatY, jfloat flatZ, jfloat flatRZ) {
    g_slotTable.setDeadzones(deviceId, flatX, flatY, flatZ, flatRZ);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_setDeviceQuirk(
    JNIEnv*, jobject, jint deviceId, jint quirk) {
    g_slotTable.setQuirk(deviceId, dish_bits::lowByte(quirk));
}

// Activity-level dispatch is needed because GameActivity's SurfaceView sits below the
// input layer that synthesizes DPAD keys from stick motion on some controllers.
JNIEXPORT jboolean JNICALL
Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_processGamepadKeyEvent(
    JNIEnv*, jobject, jint deviceId, jint /*source*/, jint action, jint keyCode) {
    // Source bits are unreliable; gate on the mapped-keycode check instead.
    const ScopedThreadRole role(ThreadRole::UiInput);
    const bool consumed = g_slotTable.applyFrameworkKey(deviceId, keyCode, action);
    return consumed ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_processGamepadMotionEvent(
    JNIEnv*, jobject, jint deviceId, jint source, jint action, jfloat x, jfloat y, jfloat z,
    jfloat rz, jfloat rx, jfloat ry, jfloat hatX, jfloat hatY, jfloat lTrigger, jfloat rTrigger,
    jfloat brake, jfloat gas) {
    if (!dish_bits::hasAllBits(source, AINPUT_SOURCE_JOYSTICK)) return JNI_FALSE;
    const int32_t maskedAction = dish_bits::maskedBits(action, AMOTION_EVENT_ACTION_MASK);
    const gamepad::FrameworkAxes sample{x,    y,    z,        rz,       rx,    ry,
                                        hatX, hatY, lTrigger, rTrigger, brake, gas};
    const ScopedThreadRole role(ThreadRole::UiInput);
    g_slotTable.applyFrameworkMotion(deviceId, maskedAction, sample);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_releasePhysicalReport(
    JNIEnv*, jobject, jint deviceId) {
    // Cold focus-loss / teardown reset; tagged Other so it never pollutes UiInput hot-path stats.
    const ScopedThreadRole role(ThreadRole::Other);
    g_slotTable.resetAndPublish((int32_t)deviceId);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_setPlayInterceptFlags(
    JNIEnv*, jobject, jboolean active, jboolean desktopMode, jboolean overlayOpen) {
    const ScopedThreadRole role(ThreadRole::Other);
    g_slotTable.setPlayInterceptFlags(active != JNI_FALSE, desktopMode != JNI_FALSE,
                                      overlayOpen != JNI_FALSE);
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_pollPlayChordAndTimers(
    JNIEnv*, jobject, jlong nowNs) {
    const ScopedThreadRole role(ThreadRole::UiInput);
    return static_cast<jint>(g_slotTable.pollPlayChordAndTimers(static_cast<uint64_t>(nowNs)));
}

JNIEXPORT jboolean JNICALL
Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_readDesktopPadSnapshot(JNIEnv* env, jobject,
                                                                             jintArray out7) {
    if (out7 == nullptr || env->GetArrayLength(out7) < 7) return JNI_FALSE;
    dish_slots::DesktopPadSnapshot snap{};
    if (!g_slotTable.readDesktopPadSnapshot(snap)) return JNI_FALSE;
    jint values[7] = {
        static_cast<jint>(snap.wButtons), static_cast<jint>(snap.bLT),
        static_cast<jint>(snap.bRT),      static_cast<jint>(snap.sLX),
        static_cast<jint>(snap.sLY),      static_cast<jint>(snap.sRX),
        static_cast<jint>(snap.sRY),
    };
    env->SetIntArrayRegion(out7, 0, 7, values);
    return JNI_TRUE;
}

// A bridge method that is missing degrades to a silent bridge rather than a pending exception:
// the miss is logged once here and cleared, so a person's app never crashes for it. A release
// build cannot ship with one missing: scripts/check_jni_keeps.py fails it on its dex.
static jmethodID resolveStaticMethod(JNIEnv* env, const jclass cls, const char* owner,
                                     const char* name, const char* signature) {
    const jmethodID method = env->GetStaticMethodID(cls, name, signature);
    if (method != nullptr) return method;
    LOGE("%s.%s not found", owner, name);
    env->ExceptionClear();
    return nullptr;
}

// Class registration cannot live in JNI_OnLoad: FindClass there uses the system loader, not the
// app's.
JNIEXPORT void JNICALL Java_com_tinkernorth_dish_hotpath_input_BluetoothGamepadBridge_nativeInstall(
    JNIEnv* env, jclass bridgeCls) {
    if (g_btBridgeClass == nullptr) { g_btBridgeClass = (jclass)env->NewGlobalRef(bridgeCls); }
    if (g_btDispatchMethod == nullptr) {
        g_btDispatchMethod = resolveStaticMethod(env, g_btBridgeClass, "BluetoothGamepadBridge",
                                                 "dispatchReport", "(Ljava/lang/String;IIIIIII)V");
    }
    startBridgeDispatchThread();
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_hotpath_input_MoonlightGamepadBridge_nativeInstall(
    JNIEnv* env, jclass bridgeCls) {
    if (g_moonlightBridgeClass == nullptr) {
        g_moonlightBridgeClass = (jclass)env->NewGlobalRef(bridgeCls);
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
        g_rumbleBridgeClass = (jclass)env->NewGlobalRef(bridgeCls);
    }
    if (g_rumbleDispatchMethod == nullptr) {
        g_rumbleDispatchMethod = resolveStaticMethod(env, g_rumbleBridgeClass, "RumbleBridge",
                                                     "dispatchRumble", "(IIIII)V");
    }
    startFeedbackDispatchThread();
}

// The claim is a Kotlin UsbInterfaceClaim; its fields are read by name (proguard-rules.pro
// keeps them). A missing field means the two sides disagree, which is a build defect, not a
// device condition: the attach is refused rather than guessed at.
struct ClaimFields {
    jint interfaceNumber;
    jint epIn;
    jint epInMaxPacket;
    jint epOut;
    jint ifClass;
    jint ifSubclass;
    jint ifProtocol;
    jboolean receiverSlot;
};

static bool readClaimField(JNIEnv* env, jclass cls, jobject claim, const char* name, jint* out) {
    jfieldID id = env->GetFieldID(cls, name, "I");
    if (id == nullptr) {
        env->ExceptionClear();
        LOGE("attachUsbDevice: UsbInterfaceClaim.%s missing", name);
        return false;
    }
    *out = env->GetIntField(claim, id);
    return true;
}

static bool readClaimFlag(JNIEnv* env, jclass cls, jobject claim, const char* name, jboolean* out) {
    jfieldID id = env->GetFieldID(cls, name, "Z");
    if (id == nullptr) {
        env->ExceptionClear();
        LOGE("attachUsbDevice: UsbInterfaceClaim.%s missing", name);
        return false;
    }
    *out = env->GetBooleanField(claim, id);
    return true;
}

static bool readClaim(JNIEnv* env, jobject claim, ClaimFields* out) {
    jclass cls = env->GetObjectClass(claim);
    bool ok = readClaimField(env, cls, claim, "interfaceNumber", &out->interfaceNumber) &&
              readClaimField(env, cls, claim, "endpointIn", &out->epIn) &&
              readClaimField(env, cls, claim, "endpointInMaxPacket", &out->epInMaxPacket) &&
              readClaimField(env, cls, claim, "endpointOut", &out->epOut) &&
              readClaimField(env, cls, claim, "interfaceClass", &out->ifClass) &&
              readClaimField(env, cls, claim, "interfaceSubclass", &out->ifSubclass) &&
              readClaimField(env, cls, claim, "interfaceProtocol", &out->ifProtocol) &&
              readClaimFlag(env, cls, claim, "receiverSlot", &out->receiverSlot);
    env->DeleteLocalRef(cls);
    return ok;
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_attachUsbDevice(
    JNIEnv* env, jobject, jint fd, jint vid, jint pid, jobject claim) {
    ClaimFields c{};
    if (claim == nullptr || !readClaim(env, claim, &c)) return 0;
    int dupFd = dup(fd);
    if (dupFd < 0) {
        LOGE("attachUsbDevice: dup(%d) failed: %s", fd, strerror(errno));
        return 0;
    }
    usbhost::AttachResult r = usbhost::attachDevice(
        dupFd, dish_bits::low16(vid), dish_bits::low16(pid), c.interfaceNumber,
        dish_bits::lowByte(c.epIn), dish_bits::low16(c.epInMaxPacket), dish_bits::lowByte(c.epOut),
        dish_bits::lowByte(c.ifClass), dish_bits::lowByte(c.ifSubclass),
        dish_bits::lowByte(c.ifProtocol), c.receiverSlot == JNI_TRUE);
    return r.ok ? (jint)r.syntheticDeviceId : 0;
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_detachUsbDevice(
    JNIEnv*, jobject, jint syntheticDeviceId) {
    usbhost::detachDevice((int32_t)syntheticDeviceId);
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_SteamBleNative_attachBlePad(
    JNIEnv*, jobject, jint vid, jint pid, jint inputReportId) {
    const usbhost::AttachResult r = usbhost::attachBlePad(
        dish_bits::low16(vid), dish_bits::low16(pid), dish_bits::lowByte(inputReportId));
    return r.ok ? (jint)r.syntheticDeviceId : 0;
}

JNIEXPORT jboolean JNICALL
Java_com_tinkernorth_dish_core_jni_SteamBleNative_startBlePad(JNIEnv*, jobject, jint padId) {
    return usbhost::startBlePad((int32_t)padId) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SteamBleNative_detachBlePad(
    JNIEnv*, jobject, jint padId, jboolean restore) {
    usbhost::detachBlePad((int32_t)padId, restore == JNI_TRUE);
}

// The Bluetooth LE input path's one JNI call: the notification copied onto the stack, then decoded
// and sent on the calling binder thread, as a USB poller sends its URB, under the poller's role.
JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SteamBleNative_processBleReport(
    JNIEnv* env, jobject, jint padId, jbyteArray value) {
    const ScopedThreadRole role(ThreadRole::UsbPoller);
    if (value == nullptr) return;
    uint8_t bytes[usbparsers::BLE_REPORT_MAX_BYTES - 1];
    const jsize given = env->GetArrayLength(value);
    const jsize kept = given < (jsize)sizeof(bytes) ? given : (jsize)sizeof(bytes);
    env->GetByteArrayRegion(value, 0, kept, reinterpret_cast<jbyte*>(bytes));
    usbhost::deliverBleReport((int32_t)padId, bytes, (size_t)kept);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_sendUsbRumble(
    JNIEnv*, jobject, jint syntheticDeviceId, jint strong, jint weak, jint durationMs) {
    usbhost::sendRumble((int32_t)syntheticDeviceId, dish_bits::low16(strong),
                        dish_bits::low16(weak), dish_bits::low16(durationMs));
}

JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_hotpath_input_FeedbackBridge_nativeInstall(JNIEnv* env, jclass cls) {
    if (g_feedbackBridgeClass == nullptr) {
        g_feedbackBridgeClass = (jclass)env->NewGlobalRef(cls);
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
        g_steamBleBridgeClass = (jclass)env->NewGlobalRef(cls);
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
    if (g_micMuteBridgeClass == nullptr) { g_micMuteBridgeClass = (jclass)env->NewGlobalRef(cls); }
    if (g_micMutePadMethod == nullptr) {
        g_micMutePadMethod = resolveStaticMethod(env, g_micMuteBridgeClass, "MicMuteBridge",
                                                 "dispatchPadMicMute", "(IZ)V");
    }
    startBridgeDispatchThread();
}

// Speaker audio has its own bridge rather than riding FeedbackBridge: it is a
// continuous stream with a queue and a thread behind it, not a coalesced
// last-value-wins signal, and its sink is an audio engine rather than an
// actuator router.
JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_hotpath_audio_SpeakerAudioBridge_nativeInstall(JNIEnv* env, jclass cls) {
    if (g_speakerAudioBridgeClass == nullptr) {
        g_speakerAudioBridgeClass = (jclass)env->NewGlobalRef(cls);
    }
    if (g_speakerAudioFrameMethod == nullptr) {
        g_speakerAudioFrameMethod =
            resolveStaticMethod(env, g_speakerAudioBridgeClass, "SpeakerAudioBridge",
                                "dispatchAudioFrame", "(III[SZ)V");
    }
    startAudioDispatchThread();
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_sendUsbTriggerRumble(
    JNIEnv*, jobject, jint syntheticDeviceId, jint leftMag, jint rightMag, jint durationMs) {
    usbhost::sendTriggerRumble((int32_t)syntheticDeviceId, dish_bits::low16(leftMag),
                               dish_bits::low16(rightMag), dish_bits::low16(durationMs));
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_sendUsbLightbar(
    JNIEnv*, jobject, jint syntheticDeviceId, jint r, jint g, jint b) {
    usbhost::sendLightbar((int32_t)syntheticDeviceId, dish_bits::lowByte(r), dish_bits::lowByte(g),
                          dish_bits::lowByte(b));
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_sendUsbPlayerLeds(
    JNIEnv*, jobject, jint syntheticDeviceId, jint ledMask) {
    usbhost::sendPlayerLeds((int32_t)syntheticDeviceId, dish_bits::lowByte(ledMask));
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_sendUsbTriggerEffects(
    JNIEnv* env, jobject, jint syntheticDeviceId, jbyteArray blocks) {
    if (blocks == nullptr) return;
    if (env->GetArrayLength(blocks) < 2 * usbparsers::TRIGGER_EFFECT_BLOCK_LEN) return;
    uint8_t buf[2 * usbparsers::TRIGGER_EFFECT_BLOCK_LEN];
    env->GetByteArrayRegion(blocks, 0, sizeof(buf), (jbyte*)buf);
    // Wire order left then right (contract 0x0010).
    usbhost::sendTriggerEffects((int32_t)syntheticDeviceId, buf,
                                buf + usbparsers::TRIGGER_EFFECT_BLOCK_LEN);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_sendUsbMicMuteLed(
    JNIEnv*, jobject, jint syntheticDeviceId, jint state) {
    usbhost::sendMicMuteLed((int32_t)syntheticDeviceId, dish_bits::lowByte(state));
}

JNIEXPORT jstring JNICALL Java_com_tinkernorth_dish_core_jni_ModelTableNative_lookupKnownModelName(
    JNIEnv* env, jobject, jint vid, jint pid) {
    const usbparsers::KnownDevice* k =
        usbparsers::lookupModel(dish_bits::low16(vid), dish_bits::low16(pid));
    // A served row carries no name: the JVM names it from the controller database's strings.
    const bool hasAName = k != nullptr && k->name != nullptr;
    return env->NewStringUTF(hasAName ? k->name : "");
}

// The active controller database's rows, as parallel arrays; a row this build cannot apply is
// left out, and arrays of unequal length hand down nothing. Startup and every update only.
JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_ModelTableNative_setServedModels(
    JNIEnv* env, jobject, jintArray vids, jintArray pids, jintArray parsers, jintArray inits,
    jintArray orders, jbooleanArray verified) {
    const jsize n = env->GetArrayLength(vids);
    const bool sameLength = env->GetArrayLength(pids) == n && env->GetArrayLength(parsers) == n &&
                            env->GetArrayLength(inits) == n && env->GetArrayLength(orders) == n &&
                            env->GetArrayLength(verified) == n;
    if (!sameLength) return;
    std::vector<jint> v((size_t)n), p((size_t)n), parser((size_t)n), init((size_t)n),
        order((size_t)n);
    std::vector<jboolean> isVerified((size_t)n);
    env->GetIntArrayRegion(vids, 0, n, v.data());
    env->GetIntArrayRegion(pids, 0, n, p.data());
    env->GetIntArrayRegion(parsers, 0, n, parser.data());
    env->GetIntArrayRegion(inits, 0, n, init.data());
    env->GetIntArrayRegion(orders, 0, n, order.data());
    env->GetBooleanArrayRegion(verified, 0, n, isVerified.data());
    std::vector<usbparsers::ServedDevice> rows;
    rows.reserve((size_t)n);
    for (size_t i = 0; i < (size_t)n; i++) {
        usbparsers::ServedDevice row;
        const bool applicable = usbparsers::servedDeviceOf(v[i], p[i], parser[i], init[i], order[i],
                                                           isVerified[i] == JNI_TRUE, row);
        if (applicable) rows.push_back(row);
    }
    usbparsers::setServedDevices(rows.data(), rows.size());
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_ModelTableNative_isKnownFastLaneModel(
    JNIEnv*, jobject, jint vid, jint pid) {
    return usbparsers::isVerifiedFastLane(dish_bits::low16(vid), dish_bits::low16(pid)) ? JNI_TRUE
                                                                                        : JNI_FALSE;
}

// Every model predicate reads the same way: look the pad up; an unknown model has nothing.
static jboolean modelPredicate(const jint vid, const jint pid,
                               bool (*const predicate)(usbparsers::Parser)) {
    const usbparsers::KnownDevice* k =
        usbparsers::lookupModel(dish_bits::low16(vid), dish_bits::low16(pid));
    if (k == nullptr) return JNI_FALSE;
    return predicate(k->parser) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_ModelTableNative_modelHasImu(
    JNIEnv*, jobject, jint vid, jint pid) {
    return modelPredicate(vid, pid, usbparsers::parserHasImu);
}

JNIEXPORT jboolean JNICALL
Java_com_tinkernorth_dish_core_jni_ModelTableNative_modelExpectsFrameworkGamepad(JNIEnv*, jobject,
                                                                                 jint vid,
                                                                                 jint pid) {
    return usbparsers::modelExpectsFrameworkGamepad(dish_bits::low16(vid), dish_bits::low16(pid))
               ? JNI_TRUE
               : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_setTrackpadPick(
    JNIEnv*, jobject, jint syntheticDeviceId, jint pick) {
    const bool known = pick >= static_cast<jint>(gamepad::TrackpadPick::STICK) &&
                       pick <= static_cast<jint>(gamepad::TrackpadPick::OFF);
    if (!known) return;
    usbhost::setTrackpadPick((int32_t)syntheticDeviceId, static_cast<gamepad::TrackpadPick>(pick));
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_ModelTableNative_modelSteamTrackpads(
    JNIEnv*, jobject, jint vid, jint pid) {
    return static_cast<jint>(
        usbparsers::modelSteamTrackpads(dish_bits::low16(vid), dish_bits::low16(pid)));
}

JNIEXPORT jboolean JNICALL
Java_com_tinkernorth_dish_core_jni_ModelTableNative_modelHasExtendedButtons(JNIEnv*, jobject,
                                                                            jint vid, jint pid) {
    return usbparsers::modelHasExtendedButtons(dish_bits::low16(vid), dish_bits::low16(pid))
               ? JNI_TRUE
               : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_ModelTableNative_modelHasRumble(
    JNIEnv*, jobject, jint vid, jint pid) {
    return modelPredicate(vid, pid, usbparsers::parserHasRumble);
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_ModelTableNative_modelHasLightbar(
    JNIEnv*, jobject, jint vid, jint pid) {
    return modelPredicate(vid, pid, usbparsers::parserHasLightbar);
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_ModelTableNative_modelHasPlayerLeds(
    JNIEnv*, jobject, jint vid, jint pid) {
    return modelPredicate(vid, pid, usbparsers::parserHasPlayerLeds);
}

JNIEXPORT jboolean JNICALL
Java_com_tinkernorth_dish_core_jni_ModelTableNative_modelHasTriggerEffects(JNIEnv*, jobject,
                                                                           jint vid, jint pid) {
    return modelPredicate(vid, pid, usbparsers::parserHasTriggerEffects);
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_ModelTableNative_modelHasMicMuteLed(
    JNIEnv*, jobject, jint vid, jint pid) {
    return modelPredicate(vid, pid, usbparsers::parserHasMicMuteLed);
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_ModelTableNative_modelHasHapticLanes(
    JNIEnv*, jobject, jint vid, jint pid) {
    return modelPredicate(vid, pid, usbparsers::parserHasHapticLanes);
}

JNIEXPORT jboolean JNICALL
Java_com_tinkernorth_dish_core_jni_ModelTableNative_modelHasTriggerRumble(JNIEnv*, jobject,
                                                                          jint vid, jint pid) {
    return modelPredicate(vid, pid, usbparsers::parserHasTriggerRumble);
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_ModelTableNative_modelHasTouchpad(
    JNIEnv*, jobject, jint vid, jint pid) {
    return modelPredicate(vid, pid, usbparsers::parserHasTouchpad);
}

JNIEXPORT jboolean JNICALL
Java_com_tinkernorth_dish_core_jni_ModelTableNative_modelFrameworkRumbleUnreliable(JNIEnv*, jobject,
                                                                                   jint vid,
                                                                                   jint pid) {
    return modelPredicate(vid, pid, usbparsers::parserFrameworkRumbleUnreliable);
}

JNIEXPORT jlong JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_getDeviceUrbCount(
    JNIEnv*, jobject, jint deviceId) {
    return (jlong)usbhost::getUrbCount((int32_t)deviceId);
}

JNIEXPORT jlong JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_getDeviceMotionCount(
    JNIEnv*, jobject, jint deviceId) {
    return (jlong)usbhost::getMotionCount((int32_t)deviceId);
}

JNIEXPORT jlong JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_getDeviceUrbErrorCount(
    JNIEnv*, jobject, jint deviceId) {
    return (jlong)usbhost::getUrbErrorCount((int32_t)deviceId);
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_getDirectPadBattery(
    JNIEnv*, jobject, jint deviceId) {
    return (jint)usbhost::getPadBattery((int32_t)deviceId);
}

JNIEXPORT jboolean JNICALL
Java_com_tinkernorth_dish_core_jni_UsbDirectNative_isUsbPadLinked(JNIEnv*, jobject, jint deviceId) {
    return usbhost::isPadLinked((int32_t)deviceId) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_deviceInfoJson(
    JNIEnv* env, jobject, jint deviceId) {
    return env->NewStringUTF(usbhost::deviceInfoJson((int32_t)deviceId).c_str());
}

// {recorded, route, endpoint, reportId, ok, err, ageMs} of the pad's last output write.
JNIEXPORT jlongArray JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_lastWriteVerdict(
    JNIEnv* env, jobject, jint deviceId) {
    const usbhost::LastWrite last = usbhost::lastWrite((int32_t)deviceId);
    const usbparsers::WriteVerdict& v = last.verdict;
    const jlong fields[] = {v.recorded ? 1 : 0, (jlong)v.route, (jlong)v.endpoint,
                            (jlong)v.reportId,  v.ok ? 1 : 0,   (jlong)v.err,
                            (jlong)last.ageMs};
    const auto n = static_cast<jsize>(sizeof(fields) / sizeof(fields[0]));
    jlongArray out = env->NewLongArray(n);
    if (out != nullptr) env->SetLongArrayRegion(out, 0, n, fields);
    return out;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_armReportCapture(
    JNIEnv*, jobject, jint deviceId) {
    return usbhost::armReportCapture((int32_t)deviceId) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_capturedReportsJson(
    JNIEnv* env, jobject, jint deviceId) {
    return env->NewStringUTF(usbhost::capturedReportsJson((int32_t)deviceId).c_str());
}

JNIEXPORT jstring JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_deviceLatencyJson(
    JNIEnv* env, jobject, jint deviceId) {
    return env->NewStringUTF(hotpath::deviceLatencyJson((int32_t)deviceId).c_str());
}

JNIEXPORT jstring JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_sessionStatsJson(
    JNIEnv* env, jobject, jint handle) {
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s) return env->NewStringUTF("");
    return env->NewStringUTF(
        hotpath::sessionStatsJson(s->rtt, s->missedAcks.load(std::memory_order_relaxed)).c_str());
}

// The session's sent and received counts by message kind (message_tally.h); "" once closed.
JNIEXPORT jstring JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_sessionMessageCountsJson(
    JNIEnv* env, jobject, jint handle) {
    const dish_session::SessionRef s = g_sessionTable.find(handle);
    if (!s) return env->NewStringUTF("");
    uint32_t sent[dish_tally::SENT_KINDS] = {};
    uint32_t received[dish_tally::RECEIVED_KINDS] = {};
    for (size_t i = 0; i < dish_tally::SENT_KINDS; i++) {
        sent[i] = s->sentByKind[i].load(std::memory_order_relaxed);
    }
    for (size_t i = 0; i < dish_tally::RECEIVED_KINDS; i++) {
        received[i] = s->receivedByKind[i].load(std::memory_order_relaxed);
    }
    if (!g_sessionTable.stillOpen(s)) return env->NewStringUTF("");
    return env->NewStringUTF(dish_tally::messageCountsJson(sent, received).c_str());
}

JNIEXPORT jlong JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_getSlotSendCount(
    JNIEnv*, jobject, jint handle, jint controllerIndex) {
    return readOpenSession<jlong>(handle, 0, [controllerIndex](const dish_session::Session& s) {
        return (jlong)s.sentByCtrl[dish_session::controllerSlot(controllerIndex)].load(
            std::memory_order_relaxed);
    });
}

JNIEXPORT jlong JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_getSlotMotionCount(
    JNIEnv*, jobject, jint handle, jint controllerIndex) {
    return readOpenSession<jlong>(handle, 0, [controllerIndex](const dish_session::Session& s) {
        return (jlong)s.motionByCtrl[dish_session::controllerSlot(controllerIndex)].load(
            std::memory_order_relaxed);
    });
}

// Opt-in hot-path latency benchmark (stage 1 USB-direct + stage 2 heartbeat RTT).
// Off by default; see hotpath_latency.h and satellite tools/bench/README.md.
JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_InstrumentationNative_setHotPathBench(
    JNIEnv*, jobject, jboolean on) {
    hotpath::setEnabled(on == JNI_TRUE);
}

JNIEXPORT jstring JNICALL Java_com_tinkernorth_dish_core_jni_InstrumentationNative_hotPathBenchJson(
    JNIEnv* env, jobject, jboolean reset) {
    return env->NewStringUTF(hotpath::statsJson(reset == JNI_TRUE).c_str());
}

// Densify heartbeat pings for RTT measurement while the diagnostics latency panel is
// open. The RTT window is dropped on enable so the readout reflects probe-era samples,
// not the idle-radio tail accumulated before the panel opened.
JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_InstrumentationNative_setLatencyProbe(
    JNIEnv*, jobject, jboolean on) {
    g_heartbeatIntervalMs.store(on == JNI_TRUE ? dish_send::HEARTBEAT_INTERVAL_PROBE_MS
                                               : dish_send::HEARTBEAT_INTERVAL_DEFAULT_MS,
                                std::memory_order_relaxed);
    if (on != JNI_TRUE) return;
    hotpath::resetRttWindow();
    g_sessionTable.clearRtt();
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_InstrumentationNative_setInputInspection(
    JNIEnv*, jobject, jboolean on) {
    g_slotTable.setInspecting(on == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_core_jni_InstrumentationNative_refreshDeviceStates(JNIEnv*, jobject) {
    g_slotTable.refreshMirrors();
}

JNIEXPORT jstring JNICALL Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_deviceStateJson(
    JNIEnv* env, jobject, jint deviceId) {
    char buf[gamepad::kDeviceStateJsonCap];
    const size_t n = g_slotTable.formatDeviceState((int32_t)deviceId, buf, sizeof(buf));
    return env->NewStringUTF(n > 0 ? buf : "");
}

JNIEXPORT jlong JNICALL
Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_getDeviceInputEventCount(JNIEnv*, jobject,
                                                                               jint deviceId) {
    return (jlong)g_slotTable.frameworkEventCount((int32_t)deviceId);
}
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    g_jvm = vm;
    return JNI_VERSION_1_6;
}
