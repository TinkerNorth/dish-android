// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <jni.h>

#include <cstddef>
#include <cstdint>
#include <string>

// Thin JNI marshalling primitives shared between dish_jni and dish_media_jni.
namespace dish_jni_marshal {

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

} // namespace dish_jni_marshal
