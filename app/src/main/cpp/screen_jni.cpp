// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// ScreenNative's exports: the viewers of PCs' screens, each behind a number that is safe to use
// after it is closed.

#include <jni.h>

#include <array>
#include <cstddef>
#include <cstdint>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <utility>

#include <android/native_window_jni.h>
#include <sodium.h>

#include "aaudio_output.h"
#include "codec_decoder.h"
#include "media_crypto.h"
#include "screen_viewer.h"
#include "tracked_mutex.h"
#include "udp_socket.h"

namespace {

using namespace dish_screen;

// The viewers that are open. A call that found its viewer keeps it alive until the call is over,
// whoever closes it meanwhile.
class ViewerTable {
  public:
    jint add(std::unique_ptr<ScreenViewer> viewer) {
        const std::lock_guard<TrackedMutex> lock(mutex_);
        const jint handle = ++last_;
        viewers_[handle] = std::move(viewer);
        return handle;
    }
    std::shared_ptr<ScreenViewer> find(const jint handle) {
        const std::lock_guard<TrackedMutex> lock(mutex_);
        const auto it = viewers_.find(handle);
        return it == viewers_.end() ? nullptr : it->second;
    }
    std::shared_ptr<ScreenViewer> remove(const jint handle) {
        const std::lock_guard<TrackedMutex> lock(mutex_);
        const auto it = viewers_.find(handle);
        if (it == viewers_.end()) return nullptr;
        std::shared_ptr<ScreenViewer> found = std::move(it->second);
        viewers_.erase(it);
        return found;
    }

  private:
    TrackedMutex mutex_{"viewer.table"};
    std::map<jint, std::shared_ptr<ScreenViewer>> viewers_;
    jint last_ = 0;
};

ViewerTable& viewers() {
    static ViewerTable table;
    return table;
}

std::string textOf(JNIEnv* env, jstring value) {
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) return {};
    std::string text(chars);
    env->ReleaseStringUTFChars(value, chars);
    return text;
}

template <size_t N> bool bytesOf(JNIEnv* env, jbyteArray value, std::array<uint8_t, N>& out) {
    if (env->GetArrayLength(value) != static_cast<jsize>(N)) return false;
    env->GetByteArrayRegion(value, 0, static_cast<jsize>(N), reinterpret_cast<jbyte*>(out.data()));
    return true;
}

// The slots of the array `read` fills. ScreenNative.kt names them the same.
enum ReadingSlot : uint8_t {
    SLOT_PHASE,
    SLOT_END_REASON,
    SLOT_CANNOT_CAPTURE,
    SLOT_DECODER_RUNNING,
    SLOT_FRAMES_SHOWN,
    SLOT_FRAMES_LOST,
    SLOT_FRAMES_REPAIRED,
    SLOT_ROUND_TRIP_US,
    SLOT_LATENCY_US,
    SLOT_BITS_PER_SECOND,
    SLOT_COUNT,
};

// The numbers `openStream` is given. ScreenNative.kt names them the same.
enum OpenSlot : uint8_t {
    OPEN_REPORT_EVERY_FRAMES,
    OPEN_MAX_FRAME_BYTES,
    OPEN_IS_HEVC,
    OPEN_WIDTH,
    OPEN_HEIGHT,
    OPEN_FPS,
    OPEN_COUNT,
};

// UNKNOWN_US reads as -1.
constexpr jlong asLong(const uint64_t v) { return static_cast<jlong>(v); }

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_ScreenNative_hasHardwareAes(JNIEnv*,
                                                                                          jobject) {
    return sodium_init() >= 0 && hasHardwareAes() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_ScreenNative_bindViewer(JNIEnv*,
                                                                                  jobject) {
    if (sodium_init() < 0) return 0;
    auto viewer = ScreenViewer::bind(&ANativeWindow_release);
    return viewer ? viewers().add(std::move(viewer)) : 0;
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_ScreenNative_viewerPort(JNIEnv*, jobject,
                                                                                  jint handle) {
    const auto viewer = viewers().find(handle);
    return viewer ? viewer->port() : 0;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_ScreenNative_openStream(
    JNIEnv* env, jobject, jint handle, jstring hostIp, jint hostPort, jlong streamId,
    jbyteArray pairingKey, jbyteArray streamSalt, jboolean aes, jstring decoderName,
    jintArray numbers) {
    const auto viewer = viewers().find(handle);
    sockaddr_in host{};
    MediaKey pairing{};
    std::array<uint8_t, STREAM_SALT_BYTES> salt{};
    if (!viewer || !dish_net::ipv4Destination(textOf(env, hostIp).c_str(), hostPort, host) ||
        !bytesOf(env, pairingKey, pairing) || !bytesOf(env, streamSalt, salt) ||
        env->GetArrayLength(numbers) != static_cast<jsize>(OPEN_COUNT)) {
        return JNI_FALSE;
    }
    std::array<jint, OPEN_COUNT> in{};
    env->GetIntArrayRegion(numbers, 0, static_cast<jsize>(OPEN_COUNT), in.data());
    LaneOffer offer;
    offer.streamId = static_cast<uint32_t>(streamId);
    offer.cipher = aes != JNI_FALSE ? MediaCipher::Aes256Gcm : MediaCipher::ChaCha20Poly1305;
    offer.upKey =
        deriveMediaKey(pairing.data(), pairing.size(), salt.data(), Direction::Up, offer.streamId);
    offer.downKey = deriveMediaKey(pairing.data(), pairing.size(), salt.data(), Direction::Down,
                                   offer.streamId);
    sodium_memzero(pairing.data(), pairing.size());
    offer.maxFrameBytes = static_cast<uint32_t>(in[OPEN_MAX_FRAME_BYTES]);
    offer.reportEveryFrames = static_cast<uint32_t>(in[OPEN_REPORT_EVERY_FRAMES]);

    ViewerParts parts;
    parts.output = makeAAudioOutput();
    if (offer.maxFrameBytes > 0) {
        parts.decoder = makeCodecDecoder(PictureFormat{
            textOf(env, decoderName), in[OPEN_IS_HEVC] != 0 ? "video/hevc" : "video/avc",
            in[OPEN_WIDTH], in[OPEN_HEIGHT], in[OPEN_FPS], offer.maxFrameBytes});
        if (!parts.decoder) return JNI_FALSE;
    }
    return viewer->open(offer, host, std::move(parts)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_ScreenNative_setSound(JNIEnv*, jobject,
                                                                                jint handle,
                                                                                jboolean on) {
    if (const auto viewer = viewers().find(handle)) viewer->setSound(on != JNI_FALSE);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_ScreenNative_setSurface(JNIEnv* env,
                                                                                  jobject,
                                                                                  jint handle,
                                                                                  jobject surface) {
    const auto viewer = viewers().find(handle);
    if (!viewer) return;
    viewer->setWindow(surface == nullptr ? nullptr : ANativeWindow_fromSurface(env, surface));
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_ScreenNative_readViewer(JNIEnv* env,
                                                                                  jobject,
                                                                                  jint handle,
                                                                                  jlongArray into) {
    const auto viewer = viewers().find(handle);
    if (!viewer || env->GetArrayLength(into) < static_cast<jsize>(SLOT_COUNT)) return;
    const ViewerReading r = viewer->read();
    std::array<jlong, SLOT_COUNT> out{};
    out[SLOT_PHASE] = static_cast<jlong>(r.phase);
    out[SLOT_END_REASON] = static_cast<jlong>(r.endReason);
    out[SLOT_CANNOT_CAPTURE] = r.cannotCapture ? 1 : 0;
    out[SLOT_DECODER_RUNNING] = r.decoderRunning ? 1 : 0;
    out[SLOT_FRAMES_SHOWN] = asLong(r.framesShown);
    out[SLOT_FRAMES_LOST] = asLong(r.framesLost);
    out[SLOT_FRAMES_REPAIRED] = asLong(r.framesRepaired);
    out[SLOT_ROUND_TRIP_US] = asLong(r.roundTripUs);
    out[SLOT_LATENCY_US] = asLong(r.latencyUs);
    out[SLOT_BITS_PER_SECOND] = asLong(r.bitsPerSecond);
    env->SetLongArrayRegion(into, 0, static_cast<jsize>(SLOT_COUNT), out.data());
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_ScreenNative_closeViewer(JNIEnv*, jobject,
                                                                                   jint handle) {
    if (const auto viewer = viewers().remove(handle)) viewer->close();
}

} // extern "C"
