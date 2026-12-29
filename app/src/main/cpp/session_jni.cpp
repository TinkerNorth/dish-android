// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// SessionNative and SlotReportNative JNI exports: encrypted UDP session lifecycle,
// heartbeat/receive threads, and outbound input/audio/desktop datagrams.

#include <jni.h>
#include <sodium.h>

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <string>

#include "audio_codec.h"
#include "bits.h"
#include "gamepad_input.h"
#include "hotpath_latency.h"
#include "jni_helpers.h"
#include "log_port.h"
#include "message_tally.h"
#include "receive_path.h"
#include "send_counter.h"
#include "send_path.h"
#include "session_table.h"
#include "thread_priority.h"
#include "tracked_mutex.h"
#include "wire_encoders.h"

namespace {

constexpr size_t SESSION_TOKEN_BYTES = 4;
constexpr size_t SESSION_KEY_BYTES = 32;

// The session's receive thread: pure native, never attaches to the JVM, draining the socket at
// input priority until closeSocket stops it and handing feedback/audio/notices onto lock-free
// queues.
void receiveThread(const dish_session::SessionRef& s) {
    const ScopedThreadRole role(ThreadRole::Receive);
    dish::elevateCurrentThreadToInputPriority();
    dish_receive::runReceiveLoop(dish_jni::sessionTable(), s, dish_jni::jniFeedbackSink());
}

void heartbeatThread(const dish_session::SessionRef& s) {
    const ScopedThreadRole role(ThreadRole::Heartbeat);
    // Each ping holds its session's send gate, which the input threads wait on, so the thread runs
    // at their priority: a ping descheduled mid-send would hold every sender of the session.
    dish::elevateCurrentThreadToInputPriority();
    dish_log::info("Heartbeat thread started (sock=%d)", dish_session::readMaterial(*s).sock);
    dish_send::runHeartbeat(s, dish_jni::heartbeatIntervalMs());
    dish_log::info("Heartbeat thread stopped");
}

// A getter's read of an open session's state: the fallback for a handle that is not open, or that
// was closed while it read.
template <typename T, typename Read>
T readOpenSession(const jint handle, const T fallback, Read&& read) {
    dish_session::SessionTable& sessions = dish_jni::sessionTable();
    const dish_session::SessionRef s = sessions.find(handle);
    if (!s) return fallback;
    const T value = read(*s);
    return sessions.stillOpen(s) ? value : fallback;
}

} // namespace

extern "C" {

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_openSocket(JNIEnv* env,
                                                                                   jobject,
                                                                                   jstring ip,
                                                                                   jint port) {
    dish_jni::ensureSodiumInit();
    if (ip == nullptr || port < 1 || port > 65535) return -1;
    const std::string host = dish_jni::textOf(env, ip);
    if (host.empty()) return -1;
    return dish_jni::sessionTable().open(host.c_str(), static_cast<int>(port));
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_closeSocket(JNIEnv*,
                                                                                    jobject,
                                                                                    jint handle) {
    dish_jni::sessionTable().close(handle);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_setConnectionParams(
    JNIEnv* env, jobject, jint handle, jbyteArray tokenArr, jbyteArray keyArr,
    jint protocolVersion) {
    dish_jni::ensureSodiumInit();
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
    if (!s) return;
    uint8_t token[SESSION_TOKEN_BYTES] = {};
    uint8_t key[SESSION_KEY_BYTES] = {};
    if (!dish_jni::copyExactBytes(env, tokenArr, token, sizeof(token)) ||
        !dish_jni::copyExactBytes(env, keyArr, key, sizeof(key))) {
        sodium_memzero(token, sizeof(token));
        sodium_memzero(key, sizeof(key));
        return;
    }
    dish_session::setConnectionParams(s, token, key, static_cast<int32_t>(protocolVersion));
    sodium_memzero(token, sizeof(token));
    sodium_memzero(key, sizeof(key));
    dish_log::info("Session %d params set (protocol=%d)", handle,
                   static_cast<int>(protocolVersion));
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendReport(
    JNIEnv*, jobject, jint handle, jint controllerIndex, jint wB, jint bLT, jint bRT, jint sLX,
    jint sLY, jint sRX, jint sRY) {
    const ScopedThreadRole role(&dish_jni::uiOrResend);
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
    if (!s) return;
    dish_send::XUSB_REPORT report{};
    report.wButtons = dish_bits::low16(wB);
    report.bLeftTrigger = dish_bits::lowByte(bLT);
    report.bRightTrigger = dish_bits::lowByte(bRT);
    report.sThumbLX = static_cast<int16_t>(sLX);
    report.sThumbLY = static_cast<int16_t>(sLY);
    report.sThumbRX = static_cast<int16_t>(sRX);
    report.sThumbRY = static_cast<int16_t>(sRY);
    dish_send::sendGamepadReport(s, controllerIndex, report, 0);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendMotion(
    JNIEnv*, jobject, jint handle, jint controllerIndex, jshort gyroX, jshort gyroY, jshort gyroZ,
    jshort accelX, jshort accelY, jshort accelZ, jint timestampDeltaUs) {
    const ScopedThreadRole role(ThreadRole::Sensor);
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
    if (!s) return;
    const dish_send::MotionSample sample{
        {static_cast<int16_t>(gyroX), static_cast<int16_t>(gyroY), static_cast<int16_t>(gyroZ)},
        {static_cast<int16_t>(accelX), static_cast<int16_t>(accelY), static_cast<int16_t>(accelZ)},
        static_cast<uint32_t>(timestampDeltaUs)};
    dish_send::sendMotion(s, controllerIndex, sample);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendBattery(
    JNIEnv*, jobject, jint handle, jint controllerIndex, jint level, jint status) {
    const ScopedThreadRole role(ThreadRole::Battery);
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
    if (!s) return;
    dish_send::sendBattery(s, controllerIndex, level, status);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendTouchpad(
    JNIEnv*, jobject, jint handle, jint controllerIndex, jboolean f0Active, jboolean f1Active,
    jboolean buttonPressed, jboolean rightPressed, jboolean middlePressed, jint f0TrackingId,
    jshort f0x, jshort f0y, jint f1TrackingId, jshort f1x, jshort f1y, jlong eventTimeMs,
    jshort scrollDelta) {
    const ScopedThreadRole role(&dish_jni::uiOrResend);
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
    if (!s) return;
    gamepad::TouchpadState t;
    t.f0Active = f0Active == JNI_TRUE;
    t.f1Active = f1Active == JNI_TRUE;
    t.clickDown = buttonPressed == JNI_TRUE;
    t.f0Id = dish_bits::lowByte(f0TrackingId);
    t.f1Id = dish_bits::lowByte(f1TrackingId);
    t.f0X = static_cast<int16_t>(f0x);
    t.f0Y = static_cast<int16_t>(f0y);
    t.f1X = static_cast<int16_t>(f1x);
    t.f1Y = static_cast<int16_t>(f1y);
    const uint8_t idx = dish_bits::lowByte(controllerIndex);
    dish_send::sendTouchpadFrame(s, idx, t, rightPressed == JNI_TRUE, middlePressed == JNI_TRUE,
                                 dish_bits::low32(dish_bits::asUint64(eventTimeMs)),
                                 static_cast<int16_t>(scrollDelta));
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendPointer(
    JNIEnv*, jobject, jint handle, jint flagsAndButtons, jint trackingIds, jshort f0x, jshort f0y,
    jshort f1x, jshort f1y, jlong eventTimeMs, jshort scrollDelta) {
    const ScopedThreadRole role(&dish_jni::uiOrResend);
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
    if (!s) return JNI_FALSE;
    gamepad::TouchpadState t;
    t.f0Active = dish_bits::anyBit(flagsAndButtons, 0x01U);
    t.f1Active = dish_bits::anyBit(flagsAndButtons, 0x02U);
    t.clickDown = dish_bits::anyBit(flagsAndButtons, 0x04U);
    const bool rightPressed = dish_bits::anyBit(flagsAndButtons, 0x08U);
    const bool middlePressed = dish_bits::anyBit(flagsAndButtons, 0x10U);
    t.f0Id = dish_bits::lowByte(trackingIds);
    t.f1Id = dish_bits::byteOf(dish_bits::asUint32(trackingIds), 1U);
    t.f0X = static_cast<int16_t>(f0x);
    t.f0Y = static_cast<int16_t>(f0y);
    t.f1X = static_cast<int16_t>(f1x);
    t.f1Y = static_cast<int16_t>(f1y);
    const bool sent = dish_send::sendPointerFrame(
        s, t, rightPressed, middlePressed, dish_bits::low32(dish_bits::asUint64(eventTimeMs)),
        static_cast<int16_t>(scrollDelta));
    return sent ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendPointerV7(
    JNIEnv*, jobject, jint handle, jint flagsAndButtons, jint trackingIds, jint finger0XY,
    jint finger1XY, jlong eventTimeMs, jint scrollsPacked, jlong eventTimeUs) {
    const ScopedThreadRole role(&dish_jni::uiOrResend);
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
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
    const ScopedThreadRole role(&dish_jni::uiOrResend);
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
    if (!s) return JNI_FALSE;
    return dish_send::sendKeyboard(s, dish_bits::low16(hidUsage), dish_bits::lowByte(flags),
                                   dish_bits::lowByte(modifiers), dish_bits::low16(seq),
                                   dish_bits::low32(dish_bits::asUint64(eventTimeUs)))
               ? JNI_TRUE
               : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendText(
    JNIEnv* env, jobject, jint handle, jint seq, jbyteArray utf8) {
    const ScopedThreadRole role(&dish_jni::uiOrResend);
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
    if (!s || utf8 == nullptr) return JNI_FALSE;
    const jsize len = env->GetArrayLength(utf8);
    if (len <= 0 || static_cast<size_t>(len) > dish_wire::TEXT_MAX_UTF8_BYTES) return JNI_FALSE;
    uint8_t buf[dish_wire::TEXT_MAX_UTF8_BYTES];
    env->GetByteArrayRegion(utf8, 0, len, reinterpret_cast<jbyte*>(buf));
    if (env->ExceptionCheck() != JNI_FALSE) {
        env->ExceptionClear();
        return JNI_FALSE;
    }
    return dish_send::sendText(s, dish_bits::low16(seq), buf, static_cast<size_t>(len)) ? JNI_TRUE
                                                                                        : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendPointerAbs(
    JNIEnv*, jobject, jint handle, jint normX, jint normY, jint buttons, jint flags, jint wheelV,
    jint wheelH, jint seq, jlong eventTimeUs) {
    const ScopedThreadRole role(&dish_jni::uiOrResend);
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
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
    const ScopedThreadRole role(&dish_jni::uiOrResend);
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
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
    const ScopedThreadRole role(&dish_jni::uiOrResend);
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
    if (!s || packedContacts == nullptr || count <= 0 ||
        static_cast<size_t>(count) > dish_wire::TOUCH_MAX_CONTACTS) {
        return JNI_FALSE;
    }
    if (env->GetArrayLength(packedContacts) < count * 4) return JNI_FALSE;
    jint raw[dish_wire::TOUCH_MAX_CONTACTS * 4];
    env->GetIntArrayRegion(packedContacts, 0, count * 4, raw);
    if (env->ExceptionCheck() != JNI_FALSE) {
        env->ExceptionClear();
        return JNI_FALSE;
    }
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
    const ScopedThreadRole role(&dish_jni::uiOrResend);
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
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
    const ScopedThreadRole role(&dish_jni::uiOrResend);
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
    if (!s) return JNI_FALSE;
    uint8_t buf[dish_wire::CLIPBOARD_MAX_CHUNK_BYTES];
    size_t len = 0;
    if (chunk != nullptr) {
        const jsize n = env->GetArrayLength(chunk);
        if (n < 0 || static_cast<size_t>(n) > dish_wire::CLIPBOARD_MAX_CHUNK_BYTES) {
            return JNI_FALSE;
        }
        len = static_cast<size_t>(n);
        if (len > 0) {
            env->GetByteArrayRegion(chunk, 0, n, reinterpret_cast<jbyte*>(buf));
            if (env->ExceptionCheck() != JNI_FALSE) {
                env->ExceptionClear();
                return JNI_FALSE;
            }
        }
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
    const ScopedThreadRole role(&dish_jni::uiOrResend);
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
    if (!s) return JNI_FALSE;
    const dish_wire::SessionModePayload payload{dish_bits::lowByte(mode),
                                                dish_bits::lowByte(reason), dish_bits::low16(flags),
                                                dish_bits::low32(dish_bits::asUint64(screenEpoch))};
    return dish_send::sendSessionMode(s, payload) ? JNI_TRUE : JNI_FALSE;
}

// One 20 ms mono window straight from AudioRecord: encode it and put it on the wire as
// MSG_MIC_AUDIO. Called from the capture thread, so all of the work (Opus encode included) happens
// there rather than on the caller's.
JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_sendMicFrame(
    JNIEnv* env, jobject, jint handle, jint controllerIndex, jshortArray pcmMono) {
    const ScopedThreadRole role(ThreadRole::MicCapture);
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
    if (!s || pcmMono == nullptr) return JNI_FALSE;
    if (env->GetArrayLength(pcmMono) != dish_audio::AUDIO_FRAME_SAMPLES) return JNI_FALSE;
    int16_t pcm[dish_audio::AUDIO_FRAME_SAMPLES];
    env->GetShortArrayRegion(pcmMono, 0, dish_audio::AUDIO_FRAME_SAMPLES,
                             reinterpret_cast<jshort*>(pcm));
    if (env->ExceptionCheck() != JNI_FALSE) {
        env->ExceptionClear();
        return JNI_FALSE;
    }
    const uint8_t idx = dish_bits::lowByte(controllerIndex);
    return dish_send::sendMicFrame(s, idx, pcm) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_core_jni_SessionNative_startHeartbeat(JNIEnv*, jobject, jint handle) {
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
    if (!s) return;
    if (s->heartbeat.running()) return;
    s->missedAcks.store(0);
    s->connectionAlive.store(true);
    s->heartbeat.start([s] { heartbeatThread(s); });
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_stopHeartbeat(JNIEnv*,
                                                                                      jobject,
                                                                                      jint handle) {
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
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
        return static_cast<jlong>(dish_counter::sendCounterView(s.counter));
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
    dish_session::setScreenEpoch(dish_jni::sessionTable().find(handle), granted == JNI_TRUE,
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
    dish_jni::directFeedbackRouter().setGates(dish_bits::asUint32(mask));
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_startReceive(JNIEnv*,
                                                                                     jobject,
                                                                                     jint handle) {
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
    if (!s) return;
    s->receiver.start([s] { receiveThread(s); });
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_readSessionStats(
    JNIEnv* env, jobject, jint handle, jdoubleArray summaryOut10, jdoubleArray recentOut32) {
    if (summaryOut10 == nullptr || env->GetArrayLength(summaryOut10) < 10) return -1;
    const dish_session::SessionRef s = dish_jni::sessionTable().find(handle);
    if (!s) return -1;
    const hotpath::SessionStatsSnapshot snap =
        hotpath::readSessionStats(s->rtt, s->missedAcks.load(std::memory_order_relaxed));
    jdouble summary[10];
    hotpath::packPercentile(snap.rtt, summary);
    summary[7] = static_cast<jdouble>(snap.pings);
    summary[8] = static_cast<jdouble>(snap.acks);
    summary[9] = static_cast<jdouble>(snap.missed);
    env->SetDoubleArrayRegion(summaryOut10, 0, 10, summary);
    if (env->ExceptionCheck() != JNI_FALSE) {
        env->ExceptionClear();
        return -1;
    }
    if (recentOut32 != nullptr && snap.recentCount > 0) {
        const jsize cap = env->GetArrayLength(recentOut32);
        const auto copyCount =
            static_cast<jsize>(std::min(snap.recentCount, static_cast<size_t>(std::max(cap, 0))));
        if (copyCount > 0) {
            env->SetDoubleArrayRegion(recentOut32, 0, copyCount, snap.recentUs.data());
            if (env->ExceptionCheck() != JNI_FALSE) {
                env->ExceptionClear();
                return -1;
            }
        }
        return copyCount;
    }
    return static_cast<jint>(snap.recentCount);
}

// The session's sent[0..4] and received[5..13] counts by message kind; null once closed.
JNIEXPORT jlongArray JNICALL Java_com_tinkernorth_dish_core_jni_SessionNative_sessionMessageCounts(
    JNIEnv* env, jobject, jint handle) {
    dish_session::SessionTable& sessions = dish_jni::sessionTable();
    const dish_session::SessionRef s = sessions.find(handle);
    if (!s) return nullptr;
    jlong counts[dish_tally::TOTAL_KINDS] = {};
    for (size_t i = 0; i < dish_tally::SENT_KINDS; i++) {
        counts[i] = static_cast<jlong>(s->sentByKind[i].load(std::memory_order_relaxed));
    }
    for (size_t i = 0; i < dish_tally::RECEIVED_KINDS; i++) {
        counts[dish_tally::SENT_KINDS + i] =
            static_cast<jlong>(s->receivedByKind[i].load(std::memory_order_relaxed));
    }
    if (!sessions.stillOpen(s)) return nullptr;
    constexpr auto total = static_cast<jsize>(dish_tally::TOTAL_KINDS);
    jlongArray const out = env->NewLongArray(total);
    if (out != nullptr) env->SetLongArrayRegion(out, 0, total, counts);
    return out;
}

JNIEXPORT jlong JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_getSlotSendCount(
    JNIEnv*, jobject, jint handle, jint controllerIndex) {
    return readOpenSession<jlong>(handle, 0, [controllerIndex](const dish_session::Session& s) {
        return static_cast<jlong>(s.sentByCtrl[dish_session::controllerSlot(controllerIndex)].load(
            std::memory_order_relaxed));
    });
}

JNIEXPORT jlong JNICALL Java_com_tinkernorth_dish_core_jni_SlotReportNative_getSlotMotionCount(
    JNIEnv*, jobject, jint handle, jint controllerIndex) {
    return readOpenSession<jlong>(handle, 0, [controllerIndex](const dish_session::Session& s) {
        return static_cast<jlong>(
            s.motionByCtrl[dish_session::controllerSlot(controllerIndex)].load(
                std::memory_order_relaxed));
    });
}

} // extern "C"
