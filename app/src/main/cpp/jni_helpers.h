// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <jni.h>
#include <unistd.h>

#include <atomic>
#include <cstddef>
#include <cstdint>
#include <string>

#include "bridge_queue.h"
#include "direct_feedback_router.h"
#include "feedback_queue.h"
#include "receive_path.h"
#include "session_table.h"
#include "slot_table.h"
#include "speaker_queue.h"
#include "tracked_mutex.h"

// Shared JNI conversion/safety helpers and process-wide native state accessors used across the
// split JNI translation units (jni_bridges.cpp, game_activity_glue.cpp, session_jni.cpp,
// physical_usb_jni.cpp, model_instrumentation_jni.cpp).
namespace dish_jni {

inline std::string textOf(JNIEnv* const env, const jstring value) {
    if (value == nullptr) return {};
    const char* const chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) {
        if (env->ExceptionCheck() != JNI_FALSE) env->ExceptionClear();
        return {};
    }
    if (env->ExceptionCheck() != JNI_FALSE) {
        env->ReleaseStringUTFChars(value, chars);
        env->ExceptionClear();
        return {};
    }
    std::string text(chars);
    env->ReleaseStringUTFChars(value, chars);
    return text;
}

inline bool copyExactBytes(JNIEnv* const env, const jbyteArray array, uint8_t* const dst,
                           const size_t expectedLen) {
    if (array == nullptr || dst == nullptr) return false;
    const auto want = static_cast<jsize>(expectedLen);
    if (env->GetArrayLength(array) != want) return false;
    env->GetByteArrayRegion(array, 0, want, reinterpret_cast<jbyte*>(dst));
    if (env->ExceptionCheck() != JNI_FALSE) {
        env->ExceptionClear();
        return false;
    }
    return true;
}

// The on-screen pad and the captured touchpad send from the UI thread and heal from their own
// resend threads through the same entry points; the UI thread is the process's first, tid == pid.
inline ThreadRole uiOrResend() {
    return gettid() == getpid() ? ThreadRole::UiInput : ThreadRole::Resend;
}

void ensureSodiumInit();

dish_bridge::BridgeQueue& bridgeQueue();
dish_session::SessionTable& sessionTable();
dish_slots::SlotTable& slotTable();
dish_receive::SpeakerQueue& speakerQueue();
dish_receive::FeedbackQueue& feedbackQueue();
std::atomic<int>& heartbeatIntervalMs();
dish_direct::DirectFeedbackRouter& directFeedbackRouter();
dish_receive::FeedbackSink& jniFeedbackSink();

} // namespace dish_jni
