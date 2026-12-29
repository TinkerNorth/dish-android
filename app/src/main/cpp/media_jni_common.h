// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

#pragma once

#include <jni.h>
#include <sodium.h>

#include <cstdint>
#include <exception>
#include <memory>
#include <string>
#include <utility>

#include "aaudio_output.h"
#include "codec_decoder.h"
#include "log_port.h"
#include "media_crypto.h"
#include "media_path.h"
#include "opensl_output.h"
#include "platform_codec.h"
#include "sound_thread.h"

// Shared NDK/JNI marshalling, exception firewall, and platform decoder/audio factory helpers used
// by both screen_jni.cpp (Satellite native media lane) and moonlight_jni.cpp (Moonlight RTP lane).
namespace dish_media_jni {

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

// Copies exact-size byte buffers from Java into native storage; false on null, wrong length, or
// pending JNI exception.
template <typename Bytes> bool bytesOf(JNIEnv* const env, const jbyteArray value, Bytes& out) {
    if (value == nullptr) return false;
    const auto len = static_cast<jsize>(out.size());
    if (env->GetArrayLength(value) != len) return false;
    env->GetByteArrayRegion(value, 0, len, reinterpret_cast<jbyte*>(out.data()));
    if (env->ExceptionCheck() != JNI_FALSE) {
        env->ExceptionClear();
        return false;
    }
    return true;
}

// Encodes sensitive bytes into hex inside a self-wiping buffer before allocating a Java string.
template <typename Bytes> jstring hexOf(JNIEnv* const env, const Bytes& bytes) {
    constexpr size_t LEN = sizeof(Bytes) * 2U + 1U;
    dish_screen::Secret<LEN> text;
    auto* const chars = reinterpret_cast<char*>(text.data());
    sodium_bin2hex(chars, LEN, bytes.data(), bytes.size());
    return env->NewStringUTF(chars);
}

// No remote offer, bad argument, or memory/thread shortage may unwind C++ exceptions across JNI.
template <typename Answer, typename Call>
Answer guarded(const Answer otherwise, Call&& call) noexcept {
    try {
        return call();
    } catch (const std::exception& e) {
        dish_log::error("viewer: %s", e.what());
        return otherwise;
    } catch (...) {
        dish_log::error("viewer: unknown native exception");
        return otherwise;
    }
}

template <typename Call> void guardedVoid(Call&& call) noexcept {
    try {
        call();
    } catch (const std::exception& e) { dish_log::error("viewer: %s", e.what()); } catch (...) {
        dish_log::error("viewer: unknown native exception");
    }
}

constexpr const char* mimeForCodecCode(const jint codecCode) noexcept {
    switch (codecCode) {
    case 2:
        return "video/av01";
    case 1:
        return "video/hevc";
    default:
        return "video/avc";
    }
}

// OpenSL ES (API 24-27) outputs stereo only; clamp surround to 2 ch off the AAudio path so
// PlaybackBuffer and QueueOutput never overflow stereo buffers.
constexpr uint32_t clampAudioChannelsForPath(const dish_screen::MediaPath path,
                                             const jint channels) noexcept {
    return path == dish_screen::MediaPath::Callbacks && (channels == 6 || channels == 8)
               ? static_cast<uint32_t>(channels)
               : static_cast<uint32_t>(dish_screen::SOUND_CHANNELS);
}

inline std::unique_ptr<dish_screen::PictureDecoder>
makePlatformDecoder(const dish_screen::MediaPath path, dish_screen::PictureFormat format) {
    return path == dish_screen::MediaPath::Callbacks
               ? dish_screen::makeCodecDecoder(std::move(format))
               : dish_screen::makeWaitingCodecDecoder(std::move(format));
}

inline std::unique_ptr<dish_screen::SoundOutput>
makePlatformAudioOutput(const dish_screen::MediaPath path, const uint32_t audioChannels,
                        const uint32_t deviceBurst) {
    return path == dish_screen::MediaPath::Callbacks ? dish_screen::makeAAudioOutput(audioChannels)
                                                     : dish_screen::makeOpenSlOutput(deviceBurst);
}

} // namespace dish_media_jni
