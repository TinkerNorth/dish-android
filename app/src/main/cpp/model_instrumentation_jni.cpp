// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// ModelTableNative and InstrumentationNative JNI exports: controller model capability queries,
// served controller database updates, latency benchmark toggles, and input inspector controls.

#include <jni.h>

#include <algorithm>
#include <atomic>
#include <cstddef>
#include <vector>

#include "bits.h"
#include "hotpath_latency.h"
#include "jni_helpers.h"
#include "send_path.h"
#include "usb_parsers.h"

extern "C" {

JNIEXPORT jstring JNICALL Java_com_tinkernorth_dish_core_jni_ModelTableNative_lookupKnownModelName(
    JNIEnv* env, jobject, jint vid, jint pid) {
    const usbparsers::KnownDevice* const k =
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
    if (vids == nullptr || pids == nullptr || parsers == nullptr || inits == nullptr ||
        orders == nullptr || verified == nullptr) {
        return;
    }
    const jsize n = env->GetArrayLength(vids);
    const bool sameLength = n >= 0 && env->GetArrayLength(pids) == n &&
                            env->GetArrayLength(parsers) == n && env->GetArrayLength(inits) == n &&
                            env->GetArrayLength(orders) == n && env->GetArrayLength(verified) == n;
    if (!sameLength) return;
    const auto count = static_cast<size_t>(n);
    std::vector<jint> v(count);
    std::vector<jint> p(count);
    std::vector<jint> parser(count);
    std::vector<jint> init(count);
    std::vector<jint> order(count);
    std::vector<jboolean> isVerified(count);
    if (n > 0) {
        env->GetIntArrayRegion(vids, 0, n, v.data());
        env->GetIntArrayRegion(pids, 0, n, p.data());
        env->GetIntArrayRegion(parsers, 0, n, parser.data());
        env->GetIntArrayRegion(inits, 0, n, init.data());
        env->GetIntArrayRegion(orders, 0, n, order.data());
        env->GetBooleanArrayRegion(verified, 0, n, isVerified.data());
        if (env->ExceptionCheck() != JNI_FALSE) {
            env->ExceptionClear();
            return;
        }
    }
    std::vector<usbparsers::ServedDevice> rows;
    rows.reserve(count);
    for (size_t i = 0; i < count; i++) {
        usbparsers::ServedDevice row;
        const bool applicable = usbparsers::servedDeviceOf(v[i], p[i], parser[i], init[i], order[i],
                                                           isVerified[i] == JNI_TRUE, row);
        if (applicable) rows.push_back(row);
    }
    usbparsers::setServedDevices(rows.data(), rows.size());
}

JNIEXPORT jint JNICALL
Java_com_tinkernorth_dish_core_jni_ModelTableNative_lookupModelCapabilities(JNIEnv*, jobject,
                                                                            jint vid, jint pid) {
    return static_cast<jint>(
        usbparsers::modelCapabilities(dish_bits::low16(vid), dish_bits::low16(pid)));
}

// Opt-in hot-path latency benchmark (stage 1 USB-direct + stage 2 heartbeat RTT).
// Off by default; see hotpath_latency.h and satellite tools/bench/README.md.
JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_InstrumentationNative_setHotPathBench(
    JNIEnv*, jobject, jboolean on) {
    hotpath::setEnabled(on == JNI_TRUE);
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_InstrumentationNative_readHotPathBench(
    JNIEnv* env, jobject, jboolean reset, jdoubleArray summaryOut22, jdoubleArray recentOut32) {
    if (summaryOut22 == nullptr || env->GetArrayLength(summaryOut22) < 22) return -1;
    const hotpath::BenchStatsSnapshot snap = hotpath::readBenchStats(reset == JNI_TRUE);
    jdouble summary[22];
    summary[0] = snap.enabled ? 1.0 : 0.0;
    hotpath::packPercentile(snap.stage1, summary + 1);
    hotpath::packPercentile(snap.urbGap, summary + 1 + hotpath::kPercentileFields);
    hotpath::packPercentile(snap.rtt, summary + 1 + 2 * hotpath::kPercentileFields);
    env->SetDoubleArrayRegion(summaryOut22, 0, 22, summary);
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

// Densify heartbeat pings for RTT measurement while the diagnostics latency panel is open. The RTT
// window is dropped on enable so the readout reflects probe-era samples, not the idle-radio tail
// accumulated before the panel opened.
JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_InstrumentationNative_setLatencyProbe(
    JNIEnv*, jobject, jboolean on) {
    dish_jni::heartbeatIntervalMs().store(on == JNI_TRUE ? dish_send::HEARTBEAT_INTERVAL_PROBE_MS
                                                         : dish_send::HEARTBEAT_INTERVAL_DEFAULT_MS,
                                          std::memory_order_relaxed);
    if (on != JNI_TRUE) return;
    hotpath::resetRttWindow();
    dish_jni::sessionTable().clearRtt();
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_InstrumentationNative_setInputInspection(
    JNIEnv*, jobject, jboolean on) {
    dish_jni::slotTable().setInspecting(on == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_core_jni_InstrumentationNative_refreshDeviceStates(JNIEnv*, jobject) {
    dish_jni::slotTable().refreshMirrors();
}

} // extern "C"
