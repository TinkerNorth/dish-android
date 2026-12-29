// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// PhysicalSlotNative, UsbDirectNative, and SteamBleNative JNI exports: physical controller slot
// bindings, framework input routing, Direct-USB device attach/detach/feedback, and Steam BLE pads.

#include <android/input.h>
#include <errno.h>
#include <jni.h>
#include <unistd.h>

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <memory>
#include <string>
#include <utility>

#include "bits.h"
#include "dispatch.h"
#include "gamepad_input.h"
#include "hotpath_latency.h"
#include "jni_helpers.h"
#include "log_port.h"
#include "slot_table.h"
#include "tracked_mutex.h"
#include "usb_host.h"
#include "usb_parsers.h"

namespace {

using dish_bridge::BridgeConnectionId;
using dish_slots::SlotKind;

// An empty id names no connection, as a missing one does: the slot then publishes nothing.
BridgeConnectionId bridgeConnectionIdOf(const std::string& id) {
    if (id.empty()) return nullptr;
    return std::make_shared<const std::string>(id);
}

void bindPhysicalSlotBridge(JNIEnv* const env, const jint deviceId, const jstring connectionId,
                            const SlotKind kind, const jint controllerIndex) {
    const ScopedThreadRole role(ThreadRole::Binding);
    const std::string utf = dish_jni::textOf(env, connectionId);
    BridgeConnectionId id = bridgeConnectionIdOf(utf);
    dish_jni::slotTable().bindBridge(deviceId, std::move(id), kind, controllerIndex);
}

// The claim is a Kotlin UsbInterfaceClaim; its fields are read by name (proguard-rules.pro keeps
// them). A missing field means the two sides disagree, which is a build defect, not a device
// condition: the attach is refused rather than guessed at.
struct ClaimFields {
    jint interfaceNumber = -1;
    jint epIn = 0;
    jint epInMaxPacket = 0;
    jint epOut = 0;
    jint ifClass = 0;
    jint ifSubclass = 0;
    jint ifProtocol = 0;
    jboolean receiverSlot = JNI_FALSE;
};

bool readClaimField(JNIEnv* env, jclass cls, jobject claim, const char* name, jint* out) {
    jfieldID const id = env->GetFieldID(cls, name, "I");
    if (id == nullptr) {
        env->ExceptionClear();
        dish_log::error("attachUsbDevice: UsbInterfaceClaim.%s missing", name);
        return false;
    }
    *out = env->GetIntField(claim, id);
    return true;
}

bool readClaimFlag(JNIEnv* env, jclass cls, jobject claim, const char* name, jboolean* out) {
    jfieldID const id = env->GetFieldID(cls, name, "Z");
    if (id == nullptr) {
        env->ExceptionClear();
        dish_log::error("attachUsbDevice: UsbInterfaceClaim.%s missing", name);
        return false;
    }
    *out = env->GetBooleanField(claim, id);
    return true;
}

bool readClaim(JNIEnv* env, jobject claim, ClaimFields* out) {
    jclass const cls = env->GetObjectClass(claim);
    const bool ok = readClaimField(env, cls, claim, "interfaceNumber", &out->interfaceNumber) &&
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

} // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_bindPhysicalSlotSatellite(
    JNIEnv*, jobject, jint deviceId, jint sessionHandle, jint controllerIndex) {
    const ScopedThreadRole role(ThreadRole::Binding);
    dish_jni::slotTable().bindSatellite(deviceId, sessionHandle, controllerIndex);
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
    dish_jni::slotTable().unbind(deviceId);
}

JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_clearAllPhysicalSlots(JNIEnv*, jobject) {
    const ScopedThreadRole role(ThreadRole::Binding);
    dish_jni::slotTable().clearAll();
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_forgetPhysicalDevice(
    JNIEnv*, jobject, jint deviceId) {
    dispatch::forgetDevice(static_cast<int32_t>(deviceId));
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_setDeviceDeadzones(
    JNIEnv*, jobject, jint deviceId, jfloat flatX, jfloat flatY, jfloat flatZ, jfloat flatRZ) {
    dish_jni::slotTable().setDeadzones(deviceId, flatX, flatY, flatZ, flatRZ);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_setDeviceQuirk(
    JNIEnv*, jobject, jint deviceId, jint quirk) {
    dish_jni::slotTable().setQuirk(deviceId, dish_bits::lowByte(quirk));
}

// Activity-level dispatch is needed because GameActivity's SurfaceView sits below the input layer
// that synthesizes DPAD keys from stick motion on some controllers.
JNIEXPORT jboolean JNICALL
Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_processGamepadKeyEvent(
    JNIEnv*, jobject, jint deviceId, jint /*source*/, jint action, jint keyCode) {
    // Source bits are unreliable; gate on the mapped-keycode check instead.
    const ScopedThreadRole role(ThreadRole::UiInput);
    const bool consumed = dish_jni::slotTable().applyFrameworkKey(deviceId, keyCode, action);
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
    dish_jni::slotTable().applyFrameworkMotion(deviceId, maskedAction, sample);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_releasePhysicalReport(
    JNIEnv*, jobject, jint deviceId) {
    // Cold focus-loss / teardown reset; tagged Other so it never pollutes UiInput hot-path stats.
    const ScopedThreadRole role(ThreadRole::Other);
    dish_jni::slotTable().resetAndPublish(static_cast<int32_t>(deviceId));
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_setPlayInterceptFlags(
    JNIEnv*, jobject, jboolean active, jboolean desktopMode, jboolean overlayOpen) {
    const ScopedThreadRole role(ThreadRole::Other);
    dish_jni::slotTable().setPlayInterceptFlags(active != JNI_FALSE, desktopMode != JNI_FALSE,
                                                overlayOpen != JNI_FALSE);
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_pollPlayChordAndTimers(
    JNIEnv*, jobject, jlong nowNs) {
    const ScopedThreadRole role(ThreadRole::UiInput);
    return static_cast<jint>(
        dish_jni::slotTable().pollPlayChordAndTimers(static_cast<uint64_t>(nowNs)));
}

JNIEXPORT jboolean JNICALL
Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_readDesktopPadSnapshot(JNIEnv* env, jobject,
                                                                             jintArray out7) {
    if (out7 == nullptr || env->GetArrayLength(out7) < 7) return JNI_FALSE;
    dish_slots::DesktopPadSnapshot snap{};
    if (!dish_jni::slotTable().readDesktopPadSnapshot(snap)) return JNI_FALSE;
    const jint values[7] = {
        static_cast<jint>(snap.wButtons), static_cast<jint>(snap.bLT), static_cast<jint>(snap.bRT),
        static_cast<jint>(snap.sLX),      static_cast<jint>(snap.sLY), static_cast<jint>(snap.sRX),
        static_cast<jint>(snap.sRY),
    };
    env->SetIntArrayRegion(out7, 0, 7, values);
    if (env->ExceptionCheck() != JNI_FALSE) {
        env->ExceptionClear();
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_readDeviceState(
    JNIEnv* env, jobject, jint deviceId, jintArray out27) {
    constexpr auto kFields = static_cast<jsize>(gamepad::kDeviceStateFields);
    if (out27 == nullptr || env->GetArrayLength(out27) < kFields) return JNI_FALSE;
    int32_t fields[gamepad::kDeviceStateFields];
    if (!dish_jni::slotTable().readDeviceState(static_cast<int32_t>(deviceId), fields)) {
        return JNI_FALSE;
    }
    env->SetIntArrayRegion(out27, 0, kFields, fields);
    if (env->ExceptionCheck() != JNI_FALSE) {
        env->ExceptionClear();
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT jlong JNICALL
Java_com_tinkernorth_dish_core_jni_PhysicalSlotNative_getDeviceInputEventCount(JNIEnv*, jobject,
                                                                               jint deviceId) {
    return static_cast<jlong>(
        dish_jni::slotTable().frameworkEventCount(static_cast<int32_t>(deviceId)));
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_attachUsbDevice(
    JNIEnv* env, jobject, jint fd, jint vid, jint pid, jobject claim) {
    ClaimFields c{};
    if (claim == nullptr || !readClaim(env, claim, &c)) return 0;
    const int dupFd = dup(fd);
    if (dupFd < 0) {
        dish_log::error("attachUsbDevice: dup(%d) failed: %s", fd, std::strerror(errno));
        return 0;
    }
    const usbhost::AttachResult r = usbhost::attachDevice(
        dupFd, dish_bits::low16(vid), dish_bits::low16(pid), c.interfaceNumber,
        dish_bits::lowByte(c.epIn), dish_bits::low16(c.epInMaxPacket), dish_bits::lowByte(c.epOut),
        dish_bits::lowByte(c.ifClass), dish_bits::lowByte(c.ifSubclass),
        dish_bits::lowByte(c.ifProtocol), c.receiverSlot == JNI_TRUE);
    return r.ok ? static_cast<jint>(r.syntheticDeviceId) : 0;
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_detachUsbDevice(
    JNIEnv*, jobject, jint syntheticDeviceId) {
    usbhost::detachDevice(static_cast<int32_t>(syntheticDeviceId));
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_SteamBleNative_attachBlePad(
    JNIEnv*, jobject, jint vid, jint pid, jint inputReportId) {
    const usbhost::AttachResult r = usbhost::attachBlePad(
        dish_bits::low16(vid), dish_bits::low16(pid), dish_bits::lowByte(inputReportId));
    return r.ok ? static_cast<jint>(r.syntheticDeviceId) : 0;
}

JNIEXPORT jboolean JNICALL
Java_com_tinkernorth_dish_core_jni_SteamBleNative_startBlePad(JNIEnv*, jobject, jint padId) {
    return usbhost::startBlePad(static_cast<int32_t>(padId)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SteamBleNative_detachBlePad(
    JNIEnv*, jobject, jint padId, jboolean restore) {
    usbhost::detachBlePad(static_cast<int32_t>(padId), restore == JNI_TRUE);
}

// The Bluetooth LE input path's one JNI call: the notification copied onto the stack, then decoded
// and sent on the calling binder thread, as a USB poller sends its URB, under the poller's role.
JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_SteamBleNative_processBleReport(
    JNIEnv* env, jobject, jint padId, jbyteArray value) {
    const ScopedThreadRole role(ThreadRole::UsbPoller);
    if (value == nullptr) return;
    uint8_t bytes[usbparsers::BLE_REPORT_MAX_BYTES - 1];
    const jsize given = env->GetArrayLength(value);
    if (given <= 0) return;
    const auto cap = static_cast<jsize>(sizeof(bytes));
    const jsize kept = given < cap ? given : cap;
    env->GetByteArrayRegion(value, 0, kept, reinterpret_cast<jbyte*>(bytes));
    if (env->ExceptionCheck() != JNI_FALSE) {
        env->ExceptionClear();
        return;
    }
    usbhost::deliverBleReport(static_cast<int32_t>(padId), bytes, static_cast<size_t>(kept));
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_sendUsbRumble(
    JNIEnv*, jobject, jint syntheticDeviceId, jint strong, jint weak, jint durationMs) {
    usbhost::sendRumble(static_cast<int32_t>(syntheticDeviceId), dish_bits::low16(strong),
                        dish_bits::low16(weak), dish_bits::low16(durationMs));
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_sendUsbTriggerRumble(
    JNIEnv*, jobject, jint syntheticDeviceId, jint leftMag, jint rightMag, jint durationMs) {
    usbhost::sendTriggerRumble(static_cast<int32_t>(syntheticDeviceId), dish_bits::low16(leftMag),
                               dish_bits::low16(rightMag), dish_bits::low16(durationMs));
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_sendUsbLightbar(
    JNIEnv*, jobject, jint syntheticDeviceId, jint r, jint g, jint b) {
    usbhost::sendLightbar(static_cast<int32_t>(syntheticDeviceId), dish_bits::lowByte(r),
                          dish_bits::lowByte(g), dish_bits::lowByte(b));
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_sendUsbPlayerLeds(
    JNIEnv*, jobject, jint syntheticDeviceId, jint ledMask) {
    usbhost::sendPlayerLeds(static_cast<int32_t>(syntheticDeviceId), dish_bits::lowByte(ledMask));
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_sendUsbTriggerEffects(
    JNIEnv* env, jobject, jint syntheticDeviceId, jbyteArray blocks) {
    if (blocks == nullptr) return;
    constexpr jsize kRequired = 2 * usbparsers::TRIGGER_EFFECT_BLOCK_LEN;
    if (env->GetArrayLength(blocks) < kRequired) return;
    uint8_t buf[2 * usbparsers::TRIGGER_EFFECT_BLOCK_LEN];
    env->GetByteArrayRegion(blocks, 0, kRequired, reinterpret_cast<jbyte*>(buf));
    if (env->ExceptionCheck() != JNI_FALSE) {
        env->ExceptionClear();
        return;
    }
    // Wire order left then right (contract 0x0010).
    usbhost::sendTriggerEffects(static_cast<int32_t>(syntheticDeviceId), buf,
                                buf + usbparsers::TRIGGER_EFFECT_BLOCK_LEN);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_sendUsbMicMuteLed(
    JNIEnv*, jobject, jint syntheticDeviceId, jint state) {
    usbhost::sendMicMuteLed(static_cast<int32_t>(syntheticDeviceId), dish_bits::lowByte(state));
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_setTrackpadPick(
    JNIEnv*, jobject, jint syntheticDeviceId, jint pick) {
    const bool known = pick >= static_cast<jint>(gamepad::TrackpadPick::STICK) &&
                       pick <= static_cast<jint>(gamepad::TrackpadPick::OFF);
    if (!known) return;
    usbhost::setTrackpadPick(static_cast<int32_t>(syntheticDeviceId),
                             static_cast<gamepad::TrackpadPick>(pick));
}

JNIEXPORT jlong JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_getDeviceUrbCount(
    JNIEnv*, jobject, jint deviceId) {
    return static_cast<jlong>(usbhost::getUrbCount(static_cast<int32_t>(deviceId)));
}

JNIEXPORT jlong JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_getDeviceMotionCount(
    JNIEnv*, jobject, jint deviceId) {
    return static_cast<jlong>(usbhost::getMotionCount(static_cast<int32_t>(deviceId)));
}

JNIEXPORT jlong JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_getDeviceUrbErrorCount(
    JNIEnv*, jobject, jint deviceId) {
    return static_cast<jlong>(usbhost::getUrbErrorCount(static_cast<int32_t>(deviceId)));
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_getDirectPadBattery(
    JNIEnv*, jobject, jint deviceId) {
    return static_cast<jint>(usbhost::getPadBattery(static_cast<int32_t>(deviceId)));
}

JNIEXPORT jboolean JNICALL
Java_com_tinkernorth_dish_core_jni_UsbDirectNative_isUsbPadLinked(JNIEnv*, jobject, jint deviceId) {
    return usbhost::isPadLinked(static_cast<int32_t>(deviceId)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_readDeviceInfo(
    JNIEnv* env, jobject, jint deviceId, jintArray intsOut4, jobjectArray stringsOut3) {
    if (intsOut4 == nullptr || stringsOut3 == nullptr || env->GetArrayLength(intsOut4) < 4 ||
        env->GetArrayLength(stringsOut3) < 3) {
        return JNI_FALSE;
    }
    dish_usb::DeviceInfoSummary info;
    if (!usbhost::readDeviceInfo(static_cast<int32_t>(deviceId), info)) return JNI_FALSE;
    const jint ints[4] = {
        static_cast<jint>(info.epInMaxPacket),
        info.epOut != 0 ? 1 : 0,
        static_cast<jint>(info.lastUrbStatus),
        info.firmware.valid ? static_cast<jint>(info.firmware.featureVersion) : -1,
    };
    env->SetIntArrayRegion(intsOut4, 0, 4, ints);
    const char* const texts[3] = {
        info.modelName.c_str(),
        info.parserName.c_str(),
        dish_usb::initKindName(info.init),
    };
    for (jsize i = 0; i < 3; ++i) {
        jstring s = env->NewStringUTF(texts[i]);
        if (s == nullptr) {
            if (env->ExceptionCheck() != JNI_FALSE) env->ExceptionClear();
            return JNI_FALSE;
        }
        env->SetObjectArrayElement(stringsOut3, i, s);
        env->DeleteLocalRef(s);
    }
    if (env->ExceptionCheck() != JNI_FALSE) {
        env->ExceptionClear();
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

// {recorded, route, endpoint, reportId, ok, err, ageMs} of the pad's last output write.
JNIEXPORT jlongArray JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_lastWriteVerdict(
    JNIEnv* env, jobject, jint deviceId) {
    const usbhost::LastWrite last = usbhost::lastWrite(static_cast<int32_t>(deviceId));
    const usbparsers::WriteVerdict& v = last.verdict;
    const jlong fields[] = {v.recorded ? 1 : 0,
                            static_cast<jlong>(v.route),
                            static_cast<jlong>(v.endpoint),
                            static_cast<jlong>(v.reportId),
                            v.ok ? 1 : 0,
                            static_cast<jlong>(v.err),
                            static_cast<jlong>(last.ageMs)};
    const auto n = static_cast<jsize>(sizeof(fields) / sizeof(fields[0]));
    jlongArray const out = env->NewLongArray(n);
    if (out != nullptr) env->SetLongArrayRegion(out, 0, n, fields);
    return out;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_armReportCapture(
    JNIEnv*, jobject, jint deviceId) {
    return usbhost::armReportCapture(static_cast<int32_t>(deviceId)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_readCapturedReports(
    JNIEnv* env, jobject, jint deviceId, jobjectArray reportsOut, jlongArray agesOut) {
    if (reportsOut == nullptr || agesOut == nullptr) return 0;
    const jsize cap = std::min(env->GetArrayLength(reportsOut), env->GetArrayLength(agesOut));
    if (cap <= 0) return 0;
    dish_usb::CapturedReport reports[dish_usb::CAPTURE_REPORTS];
    const size_t limit = std::min(static_cast<size_t>(cap), dish_usb::CAPTURE_REPORTS);
    int64_t nowMs = 0;
    const size_t n =
        usbhost::readCapturedReports(static_cast<int32_t>(deviceId), reports, limit, nowMs);
    if (n == 0) return 0;
    jlong ages[dish_usb::CAPTURE_REPORTS];
    for (size_t i = 0; i < n; ++i) {
        ages[i] = static_cast<jlong>(nowMs - reports[i].atMs);
        const auto len = static_cast<jsize>(reports[i].len);
        jbyteArray arr = env->NewByteArray(len);
        if (arr == nullptr) {
            if (env->ExceptionCheck() != JNI_FALSE) env->ExceptionClear();
            return static_cast<jint>(i);
        }
        if (len > 0) {
            env->SetByteArrayRegion(arr, 0, len, reinterpret_cast<const jbyte*>(reports[i].bytes));
        }
        env->SetObjectArrayElement(reportsOut, static_cast<jsize>(i), arr);
        env->DeleteLocalRef(arr);
        if (env->ExceptionCheck() != JNI_FALSE) {
            env->ExceptionClear();
            return static_cast<jint>(i);
        }
    }
    env->SetLongArrayRegion(agesOut, 0, static_cast<jsize>(n), ages);
    if (env->ExceptionCheck() != JNI_FALSE) {
        env->ExceptionClear();
        return 0;
    }
    return static_cast<jint>(n);
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_UsbDirectNative_readDeviceLatency(
    JNIEnv* env, jobject, jint deviceId, jdoubleArray out14) {
    if (out14 == nullptr || env->GetArrayLength(out14) < 14) return JNI_FALSE;
    const hotpath::DeviceLatencySnapshot snap =
        hotpath::readDeviceLatency(static_cast<int32_t>(deviceId));
    jdouble values[14];
    hotpath::packPercentile(snap.stage1, values);
    hotpath::packPercentile(snap.urbGap, values + hotpath::kPercentileFields);
    env->SetDoubleArrayRegion(out14, 0, 14, values);
    if (env->ExceptionCheck() != JNI_FALSE) {
        env->ExceptionClear();
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

} // extern "C"
