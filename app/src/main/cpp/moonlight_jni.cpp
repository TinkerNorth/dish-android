// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// MoonlightNative's JNI exports: lock-free native AES-128-GCM control sealing/opening and native
// clean-room Moonlight RTP video/audio media viewer feeding MediaCodec + AAudio directly.

#include <jni.h>

#include <algorithm>
#include <array>
#include <cstdint>
#include <cstring>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <utility>

#include <android/api-level.h>
#include <android/native_window_jni.h>

#include "aaudio_output.h"
#include "codec_decoder.h"
#include "log_port.h"
#include "media_path.h"
#include "moonlight_crypto.h"
#include "moonlight_media.h"
#include "opensl_output.h"
#include "tracked_mutex.h"
#include "udp_socket.h"

namespace {

using namespace dish_moonlight;
using namespace dish_screen;

class CipherTable {
  public:
    jint add(std::shared_ptr<Aes128Context> ctx) {
        const std::lock_guard<TrackedMutex> lock(mtx_);
        const jint h = ++last_;
        items_[h] = std::move(ctx);
        return h;
    }
    std::shared_ptr<Aes128Context> find(const jint h) {
        const std::lock_guard<TrackedMutex> lock(mtx_);
        const auto it = items_.find(h);
        return it == items_.end() ? nullptr : it->second;
    }
    void remove(const jint h) {
        const std::lock_guard<TrackedMutex> lock(mtx_);
        items_.erase(h);
    }

  private:
    TrackedMutex mtx_{"moonlight.ciphers"};
    std::map<jint, std::shared_ptr<Aes128Context>> items_;
    jint last_ = 0;
};

class MoonlightViewerTable {
  public:
    jint add(std::shared_ptr<MoonlightMediaViewer> v) {
        const std::lock_guard<TrackedMutex> lock(mtx_);
        const jint h = ++last_;
        items_[h] = std::move(v);
        return h;
    }
    std::shared_ptr<MoonlightMediaViewer> find(const jint h) {
        const std::lock_guard<TrackedMutex> lock(mtx_);
        const auto it = items_.find(h);
        return it == items_.end() ? nullptr : it->second;
    }
    void remove(const jint h) {
        const std::lock_guard<TrackedMutex> lock(mtx_);
        items_.erase(h);
    }

  private:
    TrackedMutex mtx_{"moonlight.viewers"};
    std::map<jint, std::shared_ptr<MoonlightMediaViewer>> items_;
    jint last_ = 0;
};

CipherTable& ciphers() {
    static CipherTable t;
    return t;
}

MoonlightViewerTable& viewers() {
    static MoonlightViewerTable t;
    return t;
}

std::string textOf(JNIEnv* env, jstring value) {
    if (value == nullptr) return {};
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(value, chars);
    return out;
}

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

enum MlOpenSlot : uint8_t {
    ML_VIDEO_PORT,
    ML_AUDIO_PORT,
    ML_CODEC,
    ML_WIDTH,
    ML_HEIGHT,
    ML_FPS,
    ML_MAX_FRAME_BYTES,
    ML_AUDIO_CHANNELS,
    ML_SOUND_BURST_FRAMES,
    ML_IS_HDR10,
    ML_ALLOW_HDR10,
    ML_ENCRYPT_AUDIO,
    ML_RI_KEY_ID,
    ML_OPEN_COUNT,
};

enum MlReadingSlot : uint8_t {
    ML_PHASE,
    ML_DECODER_RUNNING,
    ML_DECODER_SPENT,
    ML_BEHIND,
    ML_FRAMES_SHOWN,
    ML_FRAMES_LOST,
    ML_FRAMES_REPAIRED,
    ML_BITS_PER_SECOND,
    ML_SHOWN_PER_SECOND,
    ML_DECODE_US,
    ML_RENDER_US,
    ML_HDR10_ACTIVE,
    ML_READING_COUNT,
};

enum MlLossSlot : uint8_t {
    ML_LOSS_HAS,
    ML_LOSS_NEEDS_IDR,
    ML_LOSS_START_FRAME,
    ML_LOSS_END_FRAME,
    ML_LOSS_LAST_COMPLETE,
    ML_LOSS_COUNT,
};

} // namespace

extern "C" {

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_createCipher(
    JNIEnv* env, jobject, jbyteArray aesKey) {
    if (aesKey == nullptr || env->GetArrayLength(aesKey) != static_cast<jsize>(AES128_KEY_BYTES)) {
        return 0;
    }
    uint8_t key[AES128_KEY_BYTES];
    env->GetByteArrayRegion(aesKey, 0, static_cast<jsize>(AES128_KEY_BYTES),
                            reinterpret_cast<jbyte*>(key));
    auto ctx = std::make_shared<Aes128Context>(key);
    return ciphers().add(std::move(ctx));
}

JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_core_jni_MoonlightNative_destroyCipher(JNIEnv*, jobject, jint handle) {
    ciphers().remove(handle);
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_sealControlGcm(
    JNIEnv* env, jobject, jint handle, jlong seq, jboolean v2Iv, jbyteArray plain, jint plainLen,
    jbyteArray outBuf, jint outOffset) {
    const auto ctx = ciphers().find(handle);
    if (!ctx || plain == nullptr || outBuf == nullptr || plainLen < 0 || outOffset < 0) return -1;
    if (plainLen > 2048) return -1;
    if (env->GetArrayLength(plain) < plainLen ||
        env->GetArrayLength(outBuf) < outOffset + plainLen + static_cast<jint>(GCM_TAG_BYTES)) {
        return -1;
    }
    uint8_t iv[AES128_BLOCK_BYTES];
    size_t ivLen = GCM_IV_BYTES;
    if (v2Iv == JNI_TRUE) {
        buildControlIvV2(static_cast<uint32_t>(seq), true, iv);
    } else {
        buildControlIvLegacy(static_cast<uint32_t>(seq), iv);
        ivLen = AES128_BLOCK_BYTES;
    }
    uint8_t inBuf[2048];
    uint8_t cipherBuf[2048 + GCM_TAG_BYTES];
    if (plainLen > 0) {
        env->GetByteArrayRegion(plain, 0, plainLen, reinterpret_cast<jbyte*>(inBuf));
    }
    if (!ctx->sealGcm(iv, ivLen, nullptr, 0, inBuf, static_cast<size_t>(plainLen), cipherBuf,
                      cipherBuf + plainLen)) {
        return -1;
    }
    const jsize total = plainLen + static_cast<jsize>(GCM_TAG_BYTES);
    env->SetByteArrayRegion(outBuf, outOffset, total, reinterpret_cast<const jbyte*>(cipherBuf));
    return total;
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_openControlGcm(
    JNIEnv* env, jobject, jint handle, jlong seq, jboolean v2Iv, jbyteArray cipherAndTag,
    jint offset, jint totalLen, jbyteArray plainOut) {
    const auto ctx = ciphers().find(handle);
    if (!ctx || cipherAndTag == nullptr || plainOut == nullptr || offset < 0 ||
        totalLen < static_cast<jint>(GCM_TAG_BYTES)) {
        return -1;
    }
    const jint plainLen = totalLen - static_cast<jint>(GCM_TAG_BYTES);
    if (plainLen > 2048 || env->GetArrayLength(cipherAndTag) < offset + totalLen ||
        env->GetArrayLength(plainOut) < plainLen) {
        return -1;
    }
    uint8_t iv[AES128_BLOCK_BYTES];
    size_t ivLen = GCM_IV_BYTES;
    if (v2Iv == JNI_TRUE) {
        buildControlIvV2(static_cast<uint32_t>(seq), false, iv);
    } else {
        buildControlIvLegacy(static_cast<uint32_t>(seq), iv);
        ivLen = AES128_BLOCK_BYTES;
    }
    uint8_t inBuf[2048 + GCM_TAG_BYTES];
    uint8_t outBuf[2048];
    env->GetByteArrayRegion(cipherAndTag, offset, totalLen, reinterpret_cast<jbyte*>(inBuf));
    if (!ctx->openGcm(iv, ivLen, nullptr, 0, inBuf, static_cast<size_t>(plainLen), inBuf + plainLen,
                      outBuf)) {
        return -1;
    }
    if (plainLen > 0) {
        env->SetByteArrayRegion(plainOut, 0, plainLen, reinterpret_cast<const jbyte*>(outBuf));
    }
    return plainLen;
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_openViewer(
    JNIEnv* env, jobject, jstring hostIp, jstring decoderName, jbyteArray aesKey,
    jbyteArray videoPing, jbyteArray audioPing, jintArray numbers) {
    if (hostIp == nullptr || numbers == nullptr ||
        env->GetArrayLength(numbers) < static_cast<jsize>(ML_OPEN_COUNT)) {
        return 0;
    }
    std::array<jint, ML_OPEN_COUNT> in{};
    env->GetIntArrayRegion(numbers, 0, static_cast<jsize>(ML_OPEN_COUNT), in.data());

    const std::string ip = textOf(env, hostIp);
    MoonlightViewerConfig cfg{};
    if (!dish_net::ipv4Destination(ip.c_str(), in[ML_VIDEO_PORT], cfg.videoHost)) return 0;
    if (in[ML_AUDIO_PORT] > 0 &&
        !dish_net::ipv4Destination(ip.c_str(), in[ML_AUDIO_PORT], cfg.audioHost)) {
        return 0;
    }
    cfg.codecCode = static_cast<uint8_t>(std::max<jint>(0, std::min<jint>(2, in[ML_CODEC])));
    cfg.width = static_cast<uint32_t>(std::max<jint>(16, in[ML_WIDTH]));
    cfg.height = static_cast<uint32_t>(std::max<jint>(16, in[ML_HEIGHT]));
    cfg.fps = static_cast<uint32_t>(std::max<jint>(1, in[ML_FPS]));
    cfg.maxFrameBytes = static_cast<uint32_t>(
        std::max<jint>(65536, std::min<jint>(4 * 1024 * 1024, in[ML_MAX_FRAME_BYTES])));
    cfg.audioChannels = in[ML_AUDIO_CHANNELS] == 6 || in[ML_AUDIO_CHANNELS] == 8
                            ? static_cast<uint32_t>(in[ML_AUDIO_CHANNELS])
                            : 2U;
    cfg.hdr10 = in[ML_IS_HDR10] != 0;
    cfg.allowHdr10 = in[ML_ALLOW_HDR10] != 0;
    cfg.encryptAudio = in[ML_ENCRYPT_AUDIO] != 0;
    cfg.riKeyId = static_cast<uint32_t>(in[ML_RI_KEY_ID]);

    if (aesKey != nullptr && env->GetArrayLength(aesKey) == static_cast<jsize>(AES128_KEY_BYTES)) {
        env->GetByteArrayRegion(aesKey, 0, static_cast<jsize>(AES128_KEY_BYTES),
                                reinterpret_cast<jbyte*>(cfg.aesKey.data()));
    }
    if (videoPing != nullptr &&
        env->GetArrayLength(videoPing) == static_cast<jsize>(PING_PAYLOAD_BYTES)) {
        cfg.hasVideoPing = true;
        env->GetByteArrayRegion(videoPing, 0, static_cast<jsize>(PING_PAYLOAD_BYTES),
                                reinterpret_cast<jbyte*>(cfg.videoPing.data()));
    }
    if (audioPing != nullptr &&
        env->GetArrayLength(audioPing) == static_cast<jsize>(PING_PAYLOAD_BYTES)) {
        cfg.hasAudioPing = true;
        env->GetByteArrayRegion(audioPing, 0, static_cast<jsize>(PING_PAYLOAD_BYTES),
                                reinterpret_cast<jbyte*>(cfg.audioPing.data()));
    }

    const MediaPath path = mediaPathOf(android_get_device_api_level());
    const uint32_t burst = static_cast<uint32_t>(std::max<jint>(0, in[ML_SOUND_BURST_FRAMES]));
    PictureFormat fmt{textOf(env, decoderName),
                      mimeForCodecCode(cfg.codecCode),
                      static_cast<int>(cfg.width),
                      static_cast<int>(cfg.height),
                      static_cast<int>(cfg.fps),
                      cfg.maxFrameBytes,
                      cfg.hdr10,
                      cfg.allowHdr10};
    auto decoder = path == MediaPath::Callbacks ? makeCodecDecoder(std::move(fmt))
                                                : makeWaitingCodecDecoder(std::move(fmt));
    auto output = path == MediaPath::Callbacks ? makeAAudioOutput(cfg.audioChannels)
                                               : makeOpenSlOutput(burst);
    auto viewer = std::make_shared<MoonlightMediaViewer>(&ANativeWindow_release);
    if (!viewer->start(cfg, std::move(decoder), std::move(output))) return 0;
    return viewers().add(std::move(viewer));
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_setSurface(
    JNIEnv* env, jobject, jint handle, jobject surface) {
    if (const auto v = viewers().find(handle)) {
        v->setWindow(surface == nullptr ? nullptr : ANativeWindow_fromSurface(env, surface));
    }
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_setSound(JNIEnv*, jobject,
                                                                                   jint handle,
                                                                                   jboolean on) {
    if (const auto v = viewers().find(handle)) v->setSound(on != JNI_FALSE);
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_readViewer(
    JNIEnv* env, jobject, jint handle, jlongArray into) {
    const auto v = viewers().find(handle);
    if (!v || into == nullptr || env->GetArrayLength(into) < static_cast<jsize>(ML_READING_COUNT)) {
        return;
    }
    const MoonlightReading r = v->read();
    std::array<jlong, ML_READING_COUNT> out{};
    out[ML_PHASE] = static_cast<jlong>(r.phase);
    out[ML_DECODER_RUNNING] = r.decoderRunning ? 1 : 0;
    out[ML_DECODER_SPENT] = r.decoderSpent ? 1 : 0;
    out[ML_BEHIND] = r.behind ? 1 : 0;
    out[ML_FRAMES_SHOWN] = static_cast<jlong>(r.framesShown);
    out[ML_FRAMES_LOST] = static_cast<jlong>(r.framesLost);
    out[ML_FRAMES_REPAIRED] = static_cast<jlong>(r.framesRepaired);
    out[ML_BITS_PER_SECOND] = static_cast<jlong>(r.bitsPerSecond);
    out[ML_SHOWN_PER_SECOND] = static_cast<jlong>(r.shownPerSecond);
    out[ML_DECODE_US] = static_cast<jlong>(r.decodeUs);
    out[ML_RENDER_US] = static_cast<jlong>(r.renderUs);
    out[ML_HDR10_ACTIVE] = r.hdr10Active ? 1 : 0;
    env->SetLongArrayRegion(into, 0, static_cast<jsize>(ML_READING_COUNT), out.data());
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_pollLossFeedback(
    JNIEnv* env, jobject, jint handle, jlongArray into) {
    const auto v = viewers().find(handle);
    if (!v || into == nullptr || env->GetArrayLength(into) < static_cast<jsize>(ML_LOSS_COUNT)) {
        return;
    }
    const LossFeedback fb = v->pollLossFeedback();
    std::array<jlong, ML_LOSS_COUNT> out{};
    out[ML_LOSS_HAS] = fb.hasLoss ? 1 : 0;
    out[ML_LOSS_NEEDS_IDR] = fb.needsIdr ? 1 : 0;
    out[ML_LOSS_START_FRAME] = static_cast<jlong>(fb.startFrame);
    out[ML_LOSS_END_FRAME] = static_cast<jlong>(fb.endFrame);
    out[ML_LOSS_LAST_COMPLETE] = static_cast<jlong>(fb.lastCompleteFrame);
    env->SetLongArrayRegion(into, 0, static_cast<jsize>(ML_LOSS_COUNT), out.data());
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_closeViewer(JNIEnv*,
                                                                                      jobject,
                                                                                      jint handle) {
    const auto v = viewers().find(handle);
    if (!v) return;
    v->close();
    viewers().remove(handle);
}

} // extern "C"
