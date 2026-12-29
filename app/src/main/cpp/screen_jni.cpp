// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// ScreenNative's exports: the viewers of PCs' screens, each behind a number that is safe to use
// after it is closed.

#include <jni.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cstddef>
#include <cstdint>
#include <exception>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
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

// Fixed-capacity lock-free reader table for open ScreenViewers. Cold lifecycle mutations
// (add/remove) serialize under mutex_, while 60 Hz readCursor() reads directly through atomic
// slot tags and an active-user count with ZERO locks and ZERO shared_ptr refcount writes.
class ViewerTable {
  public:
    static constexpr size_t MAX_VIEWERS = 16;

    jint add(std::unique_ptr<ScreenViewer> viewer) {
        const std::lock_guard<TrackedMutex> lock(mutex_);
        for (size_t i = 0; i < MAX_VIEWERS; ++i) {
            if (tags_[i].load(std::memory_order_relaxed) != 0U) continue;
            while (users_[i].load(std::memory_order_seq_cst) != 0U) { std::this_thread::yield(); }
            const jint handle = ++last_;
            slots_[i] = std::move(viewer);
            retired_[i].store(false, std::memory_order_relaxed);
            tags_[i].store(tagOf(handle), std::memory_order_release);
            return handle;
        }
        return 0;
    }

    std::shared_ptr<ScreenViewer> find(const jint handle) {
        const std::lock_guard<TrackedMutex> lock(mutex_);
        const int idx = indexOf(handle);
        if (idx < 0 || retired_[static_cast<size_t>(idx)].load(std::memory_order_relaxed)) {
            return nullptr;
        }
        return slots_[static_cast<size_t>(idx)];
    }

    // Lock-free 60 Hz hardware cursor snapshot read. Returns false when handle is invalid/closed.
    bool readCursorLockFree(const jint handle, uint8_t* rgbaOut, const size_t rgbaCap,
                            const uint64_t skipIfSeq, const int32_t skipRgbaIfShapeGen,
                            CursorSnapshot& out) const noexcept {
        if (handle <= 0) return false;
        const int idx = indexOf(handle);
        if (idx < 0) return false;
        const auto i = static_cast<size_t>(idx);
        users_[i].fetch_add(1U, std::memory_order_seq_cst);
        const bool ok = !retired_[i].load(std::memory_order_seq_cst) &&
                        tags_[i].load(std::memory_order_seq_cst) == tagOf(handle);
        if (ok) { out = slots_[i]->readCursor(rgbaOut, rgbaCap, skipIfSeq, skipRgbaIfShapeGen); }
        users_[i].fetch_sub(1U, std::memory_order_seq_cst);
        return ok;
    }

    void remove(const jint handle) {
        std::shared_ptr<ScreenViewer> dropped;
        {
            const std::lock_guard<TrackedMutex> lock(mutex_);
            const int idx = indexOf(handle);
            if (idx < 0) return;
            const auto i = static_cast<size_t>(idx);
            retired_[i].store(true, std::memory_order_seq_cst);
            while (users_[i].load(std::memory_order_seq_cst) != 0U) { std::this_thread::yield(); }
            dropped = std::move(slots_[i]);
            tags_[i].store(0U, std::memory_order_release);
        }
        dropped.reset();
    }

  private:
    static constexpr uint64_t tagOf(const jint handle) noexcept {
        return (uint64_t{1} << 32U) | static_cast<uint32_t>(handle);
    }

    int indexOf(const jint handle) const noexcept {
        const uint64_t tag = tagOf(handle);
        for (size_t i = 0; i < MAX_VIEWERS; ++i) {
            if (tags_[i].load(std::memory_order_acquire) == tag) return static_cast<int>(i);
        }
        return -1;
    }

    TrackedMutex mutex_{"viewer.table"};
    std::array<std::atomic<uint64_t>, MAX_VIEWERS> tags_{};
    mutable std::array<std::atomic<uint32_t>, MAX_VIEWERS> users_{};
    std::array<std::atomic<bool>, MAX_VIEWERS> retired_{};
    std::array<std::shared_ptr<ScreenViewer>, MAX_VIEWERS> slots_{};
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
    SLOT_OUTPUT_WIDTH,
    SLOT_OUTPUT_HEIGHT,
    SLOT_SOUND_PLAYING,
    SLOT_SOUND_CHANNELS,
    SLOT_SOUND_WAITING_FRAMES,
    SLOT_SOUND_WANTED_FRAMES,
    SLOT_SOUND_BURST_FRAMES,
    SLOT_SOUND_TIMES_DRY,
    SLOT_COUNT,
};

// The numbers `openStream` is given. ScreenNative.kt names them the same.
// OPEN_IS_HEVC carries codec selector: 0 = H.264, 1 = HEVC, 2 = AV1.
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
    OPEN_AUDIO_CHANNELS,
    OPEN_MAX_WIDTH,
    OPEN_MAX_HEIGHT,
    OPEN_COUNT,
};

enum CursorSlot : uint8_t {
    CURSOR_VISIBLE_SLOT,
    CURSOR_STANDARD_SHAPE_SLOT,
    CURSOR_STANDARD_SHAPE_ID_SLOT,
    CURSOR_SHAPE_GEN_SLOT,
    CURSOR_X_SLOT,
    CURSOR_Y_SLOT,
    CURSOR_HOTSPOT_X_SLOT,
    CURSOR_HOTSPOT_Y_SLOT,
    CURSOR_WIDTH_SLOT,
    CURSOR_HEIGHT_SLOT,
    CURSOR_RGBA_BYTES_SLOT,
    CURSOR_UPDATE_SEQ_SLOT,
    CURSOR_SLOT_COUNT,
};

const char* mimeForCodecCode(const jint codecCode) noexcept {
    switch (codecCode) {
    case 2:
        return "video/av01";
    case 1:
        return "video/hevc";
    default:
        return "video/avc";
    }
}

std::unique_ptr<PictureDecoder> decoderOn(const MediaPath path, PictureFormat format) {
    return path == MediaPath::Callbacks ? makeCodecDecoder(std::move(format))
                                        : makeWaitingCodecDecoder(std::move(format));
}

std::unique_ptr<SoundOutput> outputOn(const MediaPath path, const uint32_t deviceBurst,
                                      const uint32_t audioChannels) {
    return path == MediaPath::Callbacks ? makeAAudioOutput(audioChannels)
                                        : makeOpenSlOutput(deviceBurst);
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
        if (!viewer || numbers == nullptr) return JNI_FALSE;
        sockaddr_in host{};
        StreamOffer offer;
        const jsize numLen = env->GetArrayLength(numbers);
        if (!dish_net::ipv4Destination(textOf(env, hostIp).c_str(), hostPort, host) ||
            !bytesOf(env, pairingKey, offer.pairingKey) || !bytesOf(env, streamSalt, offer.salt) ||
            !bytesOf(env, viewerTag, offer.viewerTag) ||
            numLen < static_cast<jsize>(OPEN_ALLOW_HDR10 + 1) ||
            numLen > static_cast<jsize>(OPEN_COUNT)) {
            return JNI_FALSE;
        }
        std::array<jint, OPEN_COUNT> in{};
        in[OPEN_AUDIO_CHANNELS] = static_cast<jint>(SOUND_CHANNELS);
        env->GetIntArrayRegion(numbers, 0, numLen, in.data());
        if (env->ExceptionCheck() != JNI_FALSE) return JNI_FALSE;
        if (in[OPEN_MAX_FRAME_BYTES] < 0 ||
            static_cast<uint32_t>(in[OPEN_MAX_FRAME_BYTES]) > MAX_FRAME_BYTES) {
            return JNI_FALSE;
        }
        const MediaPath path = mediaPathOf(android_get_device_api_level());
        // OpenSL ES (API 24-27) outputs stereo only; clamp surround to 2 ch off the AAudio path so
        // PlaybackBuffer and QueueOutput never overflow stereo buffers.
        const uint32_t audioChannels =
            path == MediaPath::Callbacks &&
                    (in[OPEN_AUDIO_CHANNELS] == 6 || in[OPEN_AUDIO_CHANNELS] == 8)
                ? static_cast<uint32_t>(in[OPEN_AUDIO_CHANNELS])
                : static_cast<uint32_t>(SOUND_CHANNELS);
        offer.streamId = static_cast<uint32_t>(streamId);
        offer.cipher =
            in[OPEN_IS_AES] != 0 ? MediaCipher::Aes256Gcm : MediaCipher::ChaCha20Poly1305;
        offer.maxFrameBytes = static_cast<uint32_t>(in[OPEN_MAX_FRAME_BYTES]);
        offer.reportEveryFrames = static_cast<uint32_t>(in[OPEN_REPORT_EVERY_FRAMES]);
        offer.fps = in[OPEN_FPS] > 0 ? static_cast<uint32_t>(in[OPEN_FPS]) : 0U;
        offer.audioChannels = audioChannels;

        const int32_t burst = std::max(in[OPEN_SOUND_BURST_FRAMES], jint{0});
        ViewerParts parts;
        parts.output = outputOn(path, static_cast<uint32_t>(burst), audioChannels);
        if (offer.maxFrameBytes > 0) {
            PictureFormat fmt{textOf(env, decoderName),
                              mimeForCodecCode(in[OPEN_IS_HEVC]),
                              in[OPEN_WIDTH],
                              in[OPEN_HEIGHT],
                              in[OPEN_FPS],
                              offer.maxFrameBytes,
                              in[OPEN_IS_HDR10] != 0,
                              in[OPEN_ALLOW_HDR10] != 0};
            fmt.maxWidth = in[OPEN_MAX_WIDTH];
            fmt.maxHeight = in[OPEN_MAX_HEIGHT];
            parts.decoder = decoderOn(path, std::move(fmt));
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

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_ScreenNative_setAudioChannels(
    JNIEnv*, jobject, jint handle, jint channels) {
    const auto viewer = viewers().find(handle);
    if (!viewer) return;
    const MediaPath path = mediaPathOf(android_get_device_api_level());
    const uint32_t clamped = path == MediaPath::Callbacks && (channels == 6 || channels == 8)
                                 ? static_cast<uint32_t>(channels)
                                 : static_cast<uint32_t>(SOUND_CHANNELS);
    viewer->setAudioChannels(clamped);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_ScreenNative_setPicturePacing(
    JNIEnv*, jobject, jint handle, jint pacingCode) {
    const auto viewer = viewers().find(handle);
    if (!viewer) return;
    const auto clamped = static_cast<uint8_t>(std::max<jint>(0, std::min<jint>(2, pacingCode)));
    viewer->setPicturePacing(static_cast<PacingMode>(clamped));
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_ScreenNative_setPictureFrameRate(
    JNIEnv*, jobject, jint handle, jint fps) {
    const auto viewer = viewers().find(handle);
    if (!viewer || fps <= 0) return;
    viewer->setPictureFrameRate(static_cast<uint32_t>(fps));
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
    out[SLOT_OUTPUT_WIDTH] = asLong(r.outputWidth);
    out[SLOT_OUTPUT_HEIGHT] = asLong(r.outputHeight);
    out[SLOT_SOUND_PLAYING] = r.soundPlaying ? 1 : 0;
    out[SLOT_SOUND_CHANNELS] = asLong(r.soundChannels);
    out[SLOT_SOUND_WAITING_FRAMES] = asLong(r.soundWaitingFrames);
    out[SLOT_SOUND_WANTED_FRAMES] = asLong(r.soundWantedFrames);
    out[SLOT_SOUND_BURST_FRAMES] = asLong(r.soundBurstFrames);
    out[SLOT_SOUND_TIMES_DRY] = asLong(r.soundTimesDry);
    env->SetLongArrayRegion(into, 0, static_cast<jsize>(SLOT_COUNT), out.data());
}

JNIEXPORT jboolean JNICALL Java_com_tinkernorth_dish_core_jni_ScreenNative_readCursor(
    JNIEnv* env, jobject, jint handle, jlong lastUpdateSeq, jint lastShapeGen, jlongArray metaInto,
    jbyteArray rgbaInto) {
    if (metaInto == nullptr ||
        env->GetArrayLength(metaInto) < static_cast<jsize>(CURSOR_SLOT_COUNT)) {
        return JNI_FALSE;
    }
    const auto skipSeq = lastUpdateSeq > 0 ? static_cast<uint64_t>(lastUpdateSeq) : 0ULL;
    // Uninitialized stack scratch: only populated when a custom shapeGen actually changed.
    uint8_t rgbaScratch[CursorMailbox::MAX_CURSOR_RGBA_BYTES];
    const bool hasRgbaOut = rgbaInto != nullptr && env->GetArrayLength(rgbaInto) > 0;
    const size_t cap = hasRgbaOut
                           ? std::min<size_t>(static_cast<size_t>(env->GetArrayLength(rgbaInto)),
                                              CursorMailbox::MAX_CURSOR_RGBA_BYTES)
                           : 0U;
    CursorSnapshot c{};
    if (!viewers().readCursorLockFree(handle, hasRgbaOut ? rgbaScratch : nullptr, cap, skipSeq,
                                      static_cast<int32_t>(lastShapeGen), c)) {
        return JNI_FALSE;
    }
    if (c.updateSeq == 0U || (skipSeq != 0U && c.updateSeq == skipSeq)) return JNI_FALSE;

    std::array<jlong, CURSOR_SLOT_COUNT> out{};
    out[CURSOR_VISIBLE_SLOT] = c.visible ? 1 : 0;
    out[CURSOR_STANDARD_SHAPE_SLOT] = c.standardShape ? 1 : 0;
    out[CURSOR_STANDARD_SHAPE_ID_SLOT] = static_cast<jlong>(c.standardShapeId);
    out[CURSOR_SHAPE_GEN_SLOT] = static_cast<jlong>(c.shapeGen);
    out[CURSOR_X_SLOT] = static_cast<jlong>(c.x);
    out[CURSOR_Y_SLOT] = static_cast<jlong>(c.y);
    out[CURSOR_HOTSPOT_X_SLOT] = static_cast<jlong>(c.hotspotX);
    out[CURSOR_HOTSPOT_Y_SLOT] = static_cast<jlong>(c.hotspotY);
    out[CURSOR_WIDTH_SLOT] = static_cast<jlong>(c.width);
    out[CURSOR_HEIGHT_SLOT] = static_cast<jlong>(c.height);
    out[CURSOR_RGBA_BYTES_SLOT] = static_cast<jlong>(c.rgbaBytes);
    out[CURSOR_UPDATE_SEQ_SLOT] = static_cast<jlong>(c.updateSeq);
    env->SetLongArrayRegion(metaInto, 0, static_cast<jsize>(CURSOR_SLOT_COUNT), out.data());

    const bool shapeChanged =
        lastShapeGen < 0 || static_cast<int32_t>(c.shapeGen) != static_cast<int32_t>(lastShapeGen);
    if (hasRgbaOut && !c.standardShape && c.rgbaBytes > 0U && shapeChanged) {
        const size_t copyLen =
            std::min({static_cast<size_t>(c.rgbaBytes), cap, CursorMailbox::MAX_CURSOR_RGBA_BYTES});
        env->SetByteArrayRegion(rgbaInto, 0, static_cast<jsize>(copyLen),
                                reinterpret_cast<const jbyte*>(rgbaScratch));
    }
    return JNI_TRUE;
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
