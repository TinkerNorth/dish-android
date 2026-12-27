// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// ScreenNative's exports: the viewers of PCs' screens, each behind a number that is safe to use
// after it is closed.

#include <jni.h>

#include <algorithm>
#include <array>
#include <cstddef>
#include <cstdint>
#include <exception>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <utility>

#include <android/api-level.h>
#include <android/native_window_jni.h>
#include <sodium.h>

#include "aaudio_output.h"
#include "codec_decoder.h"
#include "log_port.h"
#include "media_crypto.h"
#include "media_path.h"
#include "opensl_output.h"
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
    void remove(const jint handle) {
        const std::lock_guard<TrackedMutex> lock(mutex_);
        viewers_.erase(handle);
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
    if (value == nullptr) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) return {};
    if (env->ExceptionCheck() != JNI_FALSE) {
        env->ReleaseStringUTFChars(value, chars);
        return {};
    }
    std::string text(chars);
    env->ReleaseStringUTFChars(value, chars);
    return text;
}

// For the arrays and the secrets that hold bytes. False when the length is another.
template <typename Bytes> bool bytesOf(JNIEnv* env, jbyteArray value, Bytes& out) {
    if (value == nullptr) return false;
    const auto len = static_cast<jsize>(out.size());
    if (env->GetArrayLength(value) != len) return false;
    env->GetByteArrayRegion(value, 0, len, reinterpret_cast<jbyte*>(out.data()));
    return env->ExceptionCheck() == JNI_FALSE;
}

// The text lives in a buffer that wipes itself, since one of these is a secret.
template <typename Bytes> jstring hexOf(JNIEnv* env, const Bytes& bytes) {
    constexpr size_t LEN = sizeof(Bytes) * 2 + 1;
    Secret<LEN> text;
    auto* const chars = reinterpret_cast<char*>(text.data());
    sodium_bin2hex(chars, LEN, bytes.data(), bytes.size());
    return env->NewStringUTF(chars);
}

// Nothing the PC offers and no shortage of memory or threads may end the app: a call that cannot
// be done answers `otherwise`.
template <typename Call, typename Answer> Answer guarded(const Answer otherwise, Call&& call) {
    try {
        return call();
    } catch (const std::exception& e) {
        dish_log::error("viewer: %s", e.what());
        return otherwise;
    }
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
    SLOT_DECODER_SPENT,
    SLOT_BEHIND,
    SLOT_SHOWN_PER_SECOND,
    SLOT_CAPTURE_US,
    SLOT_ENCODE_US,
    SLOT_HOST_QUEUE_US,
    SLOT_DECODE_US,
    SLOT_RENDER_US,
    SLOT_CLIENT_PIPELINE_US,
    SLOT_JITTER_US,
    SLOT_LOSS_PER_MILLION,
    SLOT_HDR10_ACTIVE,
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
    OPEN_IS_AES,
    OPEN_SOUND_BURST_FRAMES,
    OPEN_IS_HDR10,
    OPEN_ALLOW_HDR10,
    OPEN_COUNT,
};

std::unique_ptr<PictureDecoder> decoderOn(const MediaPath path, PictureFormat format) {
    return path == MediaPath::Callbacks ? makeCodecDecoder(std::move(format))
                                        : makeWaitingCodecDecoder(std::move(format));
}

std::unique_ptr<SoundOutput> outputOn(const MediaPath path, const uint32_t deviceBurst) {
    return path == MediaPath::Callbacks ? makeAAudioOutput() : makeOpenSlOutput(deviceBurst);
}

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
    return guarded(jint{0}, [] {
        auto viewer = ScreenViewer::bind(&ANativeWindow_release);
        return viewer ? viewers().add(std::move(viewer)) : jint{0};
    });
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_ScreenNative_viewerPort(JNIEnv*, jobject,
                                                                                  jint handle) {
    const auto viewer = viewers().find(handle);
    return viewer ? viewer->port() : 0;
}

// The one way the salt leaves native memory: for the request that names this viewer to the PC.
JNIEXPORT jstring JNICALL Java_com_tinkernorth_dish_core_jni_ScreenNative_viewerSalt(JNIEnv* env,
                                                                                     jobject,
                                                                                     jint handle) {
    const auto viewer = viewers().find(handle);
    return viewer ? hexOf(env, viewer->salt()) : nullptr;
}

JNIEXPORT jstring JNICALL Java_com_tinkernorth_dish_core_jni_ScreenNative_viewerTag(JNIEnv* env,
                                                                                    jobject,
                                                                                    jint handle) {
    const auto viewer = viewers().find(handle);
    return viewer ? hexOf(env, viewer->tag()) : nullptr;
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_ScreenNative_openStream(
    JNIEnv* env, jobject, jint handle, jstring hostIp, jint hostPort, jlong streamId,
    jbyteArray pairingKey, jbyteArray streamSalt, jbyteArray viewerTag, jstring decoderName,
    jintArray numbers) {
    return guarded(jboolean{JNI_FALSE}, [&]() -> jboolean {
        const auto viewer = viewers().find(handle);
        sockaddr_in host{};
        StreamOffer offer;
        if (!viewer || numbers == nullptr ||
            !dish_net::ipv4Destination(textOf(env, hostIp).c_str(), hostPort, host) ||
            !bytesOf(env, pairingKey, offer.pairingKey) || !bytesOf(env, streamSalt, offer.salt) ||
            !bytesOf(env, viewerTag, offer.viewerTag) ||
            env->GetArrayLength(numbers) != static_cast<jsize>(OPEN_COUNT)) {
            return JNI_FALSE;
        }
        std::array<jint, OPEN_COUNT> in{};
        env->GetIntArrayRegion(numbers, 0, static_cast<jsize>(OPEN_COUNT), in.data());
        if (env->ExceptionCheck() != JNI_FALSE) return JNI_FALSE;
        if (in[OPEN_MAX_FRAME_BYTES] < 0 ||
            static_cast<uint32_t>(in[OPEN_MAX_FRAME_BYTES]) > MAX_FRAME_BYTES) {
            return JNI_FALSE;
        }
        offer.streamId = static_cast<uint32_t>(streamId);
        offer.cipher =
            in[OPEN_IS_AES] != 0 ? MediaCipher::Aes256Gcm : MediaCipher::ChaCha20Poly1305;
        offer.maxFrameBytes = static_cast<uint32_t>(in[OPEN_MAX_FRAME_BYTES]);
        offer.reportEveryFrames = static_cast<uint32_t>(in[OPEN_REPORT_EVERY_FRAMES]);
        offer.fps = in[OPEN_FPS] > 0 ? static_cast<uint32_t>(in[OPEN_FPS]) : 0U;

        const MediaPath path = mediaPathOf(android_get_device_api_level());
        const int32_t burst = std::max(in[OPEN_SOUND_BURST_FRAMES], jint{0});
        ViewerParts parts;
        parts.output = outputOn(path, static_cast<uint32_t>(burst));
        if (offer.maxFrameBytes > 0) {
            parts.decoder =
                decoderOn(path, PictureFormat{textOf(env, decoderName),
                                              in[OPEN_IS_HEVC] != 0 ? "video/hevc" : "video/avc",
                                              in[OPEN_WIDTH], in[OPEN_HEIGHT], in[OPEN_FPS],
                                              offer.maxFrameBytes, in[OPEN_IS_HDR10] != 0,
                                              in[OPEN_ALLOW_HDR10] != 0});
            if (!parts.decoder) return JNI_FALSE;
        }
        return viewer->open(offer, host, std::move(parts)) ? JNI_TRUE : JNI_FALSE;
    });
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_ScreenNative_setSound(JNIEnv*, jobject,
                                                                                jint handle,
                                                                                jboolean on) {
    if (const auto viewer = viewers().find(handle)) viewer->setSound(on != JNI_FALSE);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_ScreenNative_dropPicture(JNIEnv*, jobject,
                                                                                   jint handle) {
    if (const auto viewer = viewers().find(handle)) viewer->dropPicture();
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
    if (!viewer || into == nullptr || env->GetArrayLength(into) < static_cast<jsize>(SLOT_COUNT)) {
        return;
    }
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
    out[SLOT_DECODER_SPENT] = r.decoderSpent ? 1 : 0;
    out[SLOT_BEHIND] = r.behind ? 1 : 0;
    out[SLOT_SHOWN_PER_SECOND] = asLong(r.shownPerSecond);
    out[SLOT_CAPTURE_US] = asLong(r.captureUs);
    out[SLOT_ENCODE_US] = asLong(r.encodeUs);
    out[SLOT_HOST_QUEUE_US] = asLong(r.hostQueueUs);
    out[SLOT_DECODE_US] = asLong(r.decodeUs);
    out[SLOT_RENDER_US] = asLong(r.renderUs);
    out[SLOT_CLIENT_PIPELINE_US] = asLong(r.clientPipelineUs);
    out[SLOT_JITTER_US] = asLong(r.jitterUs);
    out[SLOT_LOSS_PER_MILLION] = asLong(r.lossPerMillion);
    out[SLOT_HDR10_ACTIVE] = r.hdr10Active ? 1 : 0;
    env->SetLongArrayRegion(into, 0, static_cast<jsize>(SLOT_COUNT), out.data());
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_ScreenNative_closeViewer(JNIEnv*, jobject,
                                                                                   jint handle) {
    // Found until it has let go of its window, so whoever takes the window away meanwhile waits.
    const auto viewer = viewers().find(handle);
    if (!viewer) return;
    viewer->close();
    viewers().remove(handle);
}

} // extern "C"
