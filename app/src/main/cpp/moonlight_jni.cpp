// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

// MoonlightNative's JNI exports: lock-free native AES-128-GCM control sealing/opening and native
// clean-room Moonlight RTP video/audio media viewer feeding MediaCodec + AAudio directly. Shares
// lock-free ViewerTable and media_jni_common with screen_jni.cpp.

#include <android/api-level.h>
#include <android/native_window_jni.h>
#include <jni.h>

#include <algorithm>
#include <array>
#include <cstdint>
#include <memory>
#include <string>
#include <utility>

#include "media_jni_common.h"
#include "media_path.h"
#include "moonlight_cipher_table.h"
#include "moonlight_control_socket.h"
#include "moonlight_crypto.h"
#include "moonlight_viewer.h"
#include "udp_socket.h"
#include "viewer_table.h"

namespace {

using namespace dish_media_jni;
using namespace dish_moonlight;
using namespace dish_screen;

MoonlightCipherTable& ciphers() {
    static MoonlightCipherTable t;
    return t;
}

MoonlightControlSocketTable& controlSockets() {
    static MoonlightControlSocketTable t;
    return t;
}

ViewerTable<MoonlightMediaViewer>& viewers() {
    static ViewerTable<MoonlightMediaViewer> t("moonlight.viewers");
    return t;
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
    ML_MAX_DECODER_WIDTH,
    ML_MAX_DECODER_HEIGHT,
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
    ML_OUTPUT_WIDTH,
    ML_OUTPUT_HEIGHT,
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
    return guarded(jint{0}, [&]() -> jint {
        std::array<uint8_t, AES128_KEY_BYTES> key{};
        if (!bytesOf(env, aesKey, key)) return 0;
        return static_cast<jint>(ciphers().create(key.data()));
    });
}

JNIEXPORT void JNICALL
Java_com_tinkernorth_dish_core_jni_MoonlightNative_destroyCipher(JNIEnv*, jobject, jint handle) {
    guardedVoid([handle] { ciphers().destroy(handle); });
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_openControlSocket(
    JNIEnv* env, jobject, jbyteArray addrBytes, jint scopeId, jint port) {
    return guarded(jint{0}, [&]() -> jint {
        if (addrBytes == nullptr || port < 1 || port > 65535) return 0;
        const jsize addrLen = env->GetArrayLength(addrBytes);
        if (addrLen != 4 && addrLen != 16) return 0;
        std::array<uint8_t, 16> raw{};
        env->GetByteArrayRegion(addrBytes, 0, addrLen, reinterpret_cast<jbyte*>(raw.data()));
        if (env->ExceptionCheck() != JNI_FALSE) {
            env->ExceptionClear();
            return 0;
        }
        return static_cast<jint>(controlSockets().open(raw.data(), static_cast<size_t>(addrLen),
                                                       static_cast<uint32_t>(scopeId),
                                                       static_cast<uint16_t>(port)));
    });
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_sendControlSocket(
    JNIEnv* env, jobject, jint handle, jbyteArray datagram, jint length) {
    return guarded(jint{0}, [&]() -> jint {
        if (handle <= 0 || datagram == nullptr || length <= 0 ||
            length > static_cast<jint>(MoonlightControlSocketTable::kMaxDatagramBytes)) {
            return 0;
        }
        if (env->GetArrayLength(datagram) < length) return 0;
        std::array<uint8_t, MoonlightControlSocketTable::kMaxDatagramBytes> stackBuf{};
        env->GetByteArrayRegion(datagram, 0, length, reinterpret_cast<jbyte*>(stackBuf.data()));
        if (env->ExceptionCheck() != JNI_FALSE) {
            env->ExceptionClear();
            return 0;
        }
        return static_cast<jint>(
            controlSockets().send(handle, stackBuf.data(), static_cast<size_t>(length)));
    });
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_receiveControlSocket(
    JNIEnv* env, jobject, jint handle, jbyteArray dst, jint maxLen, jint timeoutMs) {
    return guarded(jint{0}, [&]() -> jint {
        if (handle <= 0 || dst == nullptr || maxLen <= 0) return 0;
        const jsize dstLen = env->GetArrayLength(dst);
        const jsize cap =
            std::min<jsize>(std::min<jsize>(dstLen, maxLen),
                            static_cast<jsize>(MoonlightControlSocketTable::kMaxDatagramBytes));
        if (cap <= 0) return 0;
        std::array<uint8_t, MoonlightControlSocketTable::kMaxDatagramBytes> stackBuf{};
        const int n =
            controlSockets().receive(handle, stackBuf.data(), static_cast<size_t>(cap), timeoutMs);
        if (n <= 0) return 0;
        env->SetByteArrayRegion(dst, 0, static_cast<jsize>(n),
                                reinterpret_cast<const jbyte*>(stackBuf.data()));
        if (env->ExceptionCheck() != JNI_FALSE) {
            env->ExceptionClear();
            return 0;
        }
        return static_cast<jint>(n);
    });
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_wakeControlSocket(
    JNIEnv*, jobject, jint handle) {
    guardedVoid([handle] { controlSockets().wake(handle); });
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_closeControlSocket(
    JNIEnv*, jobject, jint handle) {
    guardedVoid([handle] { controlSockets().close(handle); });
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_sealControlGcm(
    JNIEnv* env, jobject, jint handle, jlong seq, jboolean v2Iv, jbyteArray plain, jint plainLen,
    jbyteArray outBuf, jint outOffset) {
    return guarded(jint{-1}, [&]() -> jint {
        if (handle <= 0 || plain == nullptr || outBuf == nullptr || plainLen < 0 || outOffset < 0) {
            return -1;
        }
        if (plainLen > 2048) return -1;
        const jsize inArrLen = env->GetArrayLength(plain);
        const jsize outArrLen = env->GetArrayLength(outBuf);
        const auto tagBytes = static_cast<jint>(GCM_TAG_BYTES);
        if (inArrLen < plainLen || outOffset > outArrLen || outArrLen - outOffset < plainLen ||
            (outArrLen - outOffset) - plainLen < tagBytes) {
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
            if (env->ExceptionCheck() != JNI_FALSE) {
                env->ExceptionClear();
                return -1;
            }
        }
        const bool ok = ciphers().use<bool>(handle, false, [&](const Aes128Context& ctx) noexcept {
            return ctx.sealGcm(iv, ivLen, nullptr, 0, inBuf, static_cast<size_t>(plainLen),
                               cipherBuf, cipherBuf + plainLen);
        });
        if (!ok) return -1;
        const jsize total = plainLen + static_cast<jsize>(GCM_TAG_BYTES);
        env->SetByteArrayRegion(outBuf, outOffset, total,
                                reinterpret_cast<const jbyte*>(cipherBuf));
        if (env->ExceptionCheck() != JNI_FALSE) {
            env->ExceptionClear();
            return -1;
        }
        return total;
    });
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_openControlGcm(
    JNIEnv* env, jobject, jint handle, jlong seq, jboolean v2Iv, jbyteArray cipherAndTag,
    jint offset, jint totalLen, jbyteArray plainOut) {
    return guarded(jint{-1}, [&]() -> jint {
        if (handle <= 0 || cipherAndTag == nullptr || plainOut == nullptr || offset < 0 ||
            totalLen < static_cast<jint>(GCM_TAG_BYTES)) {
            return -1;
        }
        const jint plainLen = totalLen - static_cast<jint>(GCM_TAG_BYTES);
        const jsize cipherArrLen = env->GetArrayLength(cipherAndTag);
        const jsize plainArrLen = env->GetArrayLength(plainOut);
        if (plainLen > 2048 || offset > cipherArrLen || cipherArrLen - offset < totalLen ||
            plainArrLen < plainLen) {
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
        if (env->ExceptionCheck() != JNI_FALSE) {
            env->ExceptionClear();
            return -1;
        }
        const bool ok = ciphers().use<bool>(handle, false, [&](const Aes128Context& ctx) noexcept {
            return ctx.openGcm(iv, ivLen, nullptr, 0, inBuf, static_cast<size_t>(plainLen),
                               inBuf + plainLen, outBuf);
        });
        if (!ok) return -1;
        if (plainLen > 0) {
            env->SetByteArrayRegion(plainOut, 0, plainLen, reinterpret_cast<const jbyte*>(outBuf));
            if (env->ExceptionCheck() != JNI_FALSE) {
                env->ExceptionClear();
                return -1;
            }
        }
        return plainLen;
    });
}

JNIEXPORT jint JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_openViewer(
    JNIEnv* env, jobject, jstring hostIp, jstring decoderName, jbyteArray aesKey,
    jbyteArray videoPing, jbyteArray audioPing, jintArray numbers) {
    return guarded(jint{0}, [&]() -> jint {
        if (hostIp == nullptr || numbers == nullptr) return 0;
        const jsize numLen = env->GetArrayLength(numbers);
        if (numLen < static_cast<jsize>(ML_RI_KEY_ID + 1) ||
            numLen > static_cast<jsize>(ML_OPEN_COUNT)) {
            return 0;
        }
        std::array<jint, ML_OPEN_COUNT> in{};
        env->GetIntArrayRegion(numbers, 0, numLen, in.data());
        if (env->ExceptionCheck() != JNI_FALSE) {
            env->ExceptionClear();
            return 0;
        }

        const std::string ip = textOf(env, hostIp);
        if (ip.empty()) return 0;
        if (in[ML_VIDEO_PORT] < 1 || in[ML_VIDEO_PORT] > 65535 || in[ML_AUDIO_PORT] < 0 ||
            in[ML_AUDIO_PORT] > 65535) {
            return 0;
        }
        MoonlightViewerConfig cfg{};
        if (!dish_net::ipv4Destination(ip.c_str(), in[ML_VIDEO_PORT], cfg.videoHost)) return 0;
        if (in[ML_AUDIO_PORT] > 0 &&
            !dish_net::ipv4Destination(ip.c_str(), in[ML_AUDIO_PORT], cfg.audioHost)) {
            return 0;
        }
        const MediaPath path = mediaPathOf(android_get_device_api_level());
        cfg.codecCode = static_cast<uint8_t>(std::max<jint>(0, std::min<jint>(2, in[ML_CODEC])));
        cfg.width = static_cast<uint32_t>(std::max<jint>(16, in[ML_WIDTH]));
        cfg.height = static_cast<uint32_t>(std::max<jint>(16, in[ML_HEIGHT]));
        cfg.fps = static_cast<uint32_t>(std::max<jint>(1, in[ML_FPS]));
        cfg.maxFrameBytes = static_cast<uint32_t>(
            std::max<jint>(65536, std::min<jint>(4 * 1024 * 1024, in[ML_MAX_FRAME_BYTES])));
        cfg.audioChannels = clampAudioChannelsForPath(path, in[ML_AUDIO_CHANNELS]);
        cfg.hdr10 = in[ML_IS_HDR10] != 0;
        cfg.allowHdr10 = in[ML_ALLOW_HDR10] != 0;
        cfg.encryptAudio = in[ML_ENCRYPT_AUDIO] != 0;
        cfg.riKeyId = static_cast<uint32_t>(in[ML_RI_KEY_ID]);

        if (cfg.encryptAudio) {
            if (!bytesOf(env, aesKey, cfg.aesKey)) return 0;
        } else if (aesKey != nullptr) {
            static_cast<void>(bytesOf(env, aesKey, cfg.aesKey));
        }
        if (videoPing != nullptr) cfg.hasVideoPing = bytesOf(env, videoPing, cfg.videoPing);
        if (audioPing != nullptr) cfg.hasAudioPing = bytesOf(env, audioPing, cfg.audioPing);

        const auto burst = static_cast<uint32_t>(std::max<jint>(0, in[ML_SOUND_BURST_FRAMES]));
        PictureFormat fmt{textOf(env, decoderName),
                          mimeForCodecCode(cfg.codecCode),
                          static_cast<int>(cfg.width),
                          static_cast<int>(cfg.height),
                          static_cast<int>(cfg.fps),
                          cfg.maxFrameBytes,
                          cfg.hdr10,
                          cfg.allowHdr10};
        fmt.maxWidth = in[ML_MAX_DECODER_WIDTH];
        fmt.maxHeight = in[ML_MAX_DECODER_HEIGHT];
        auto decoder = makePlatformDecoder(path, std::move(fmt));
        auto output = makePlatformAudioOutput(path, cfg.audioChannels, burst);
        auto viewer = std::make_shared<MoonlightMediaViewer>(&ANativeWindow_release);
        if (!viewer->start(cfg, std::move(decoder), std::move(output))) return 0;
        return static_cast<jint>(viewers().add(std::move(viewer)));
    });
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_setSurface(
    JNIEnv* env, jobject, jint handle, jobject surface) {
    guardedVoid([env, handle, surface] {
        if (const auto v = viewers().find(handle)) {
            v->setWindow(surface == nullptr ? nullptr : ANativeWindow_fromSurface(env, surface));
        }
    });
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_setSound(JNIEnv*, jobject,
                                                                                   jint handle,
                                                                                   jboolean on) {
    guardedVoid([handle, on] {
        if (const auto v = viewers().find(handle)) v->setSound(on != JNI_FALSE);
    });
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_setPicturePacing(
    JNIEnv*, jobject, jint handle, jint pacingCode) {
    guardedVoid([handle, pacingCode] {
        const auto v = viewers().find(handle);
        if (!v) return;
        const auto clamped = static_cast<uint8_t>(std::max<jint>(0, std::min<jint>(2, pacingCode)));
        v->setPicturePacing(static_cast<PacingMode>(clamped));
    });
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_setHdrMode(
    JNIEnv* env, jobject, jint handle, jboolean enabled, jbyteArray hdrStaticInfo25) {
    guardedVoid([env, handle, enabled, hdrStaticInfo25] {
        const auto v = viewers().find(handle);
        if (!v) return;
        std::array<uint8_t, HDR_STATIC_INFO_BYTES> info{};
        bool hasInfo = false;
        if (hdrStaticInfo25 != nullptr &&
            env->GetArrayLength(hdrStaticInfo25) >= static_cast<jsize>(HDR_STATIC_INFO_BYTES)) {
            env->GetByteArrayRegion(hdrStaticInfo25, 0, static_cast<jsize>(HDR_STATIC_INFO_BYTES),
                                    reinterpret_cast<jbyte*>(info.data()));
            if (env->ExceptionCheck() != JNI_FALSE) {
                env->ExceptionClear();
            } else {
                hasInfo = true;
            }
        }
        v->setHdrMode(enabled != JNI_FALSE, hasInfo ? info.data() : nullptr,
                      hasInfo ? HDR_STATIC_INFO_BYTES : 0U);
    });
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_readViewer(
    JNIEnv* env, jobject, jint handle, jlongArray into) {
    guardedVoid([env, handle, into] {
        if (into == nullptr || env->GetArrayLength(into) < static_cast<jsize>(ML_READING_COUNT)) {
            return;
        }
        MoonlightReading r{};
        const bool ok = viewers().readWith<bool>(handle, false, [&](MoonlightMediaViewer& v) {
            r = v.read();
            return true;
        });
        if (!ok) return;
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
        out[ML_OUTPUT_WIDTH] = static_cast<jlong>(r.outputWidth);
        out[ML_OUTPUT_HEIGHT] = static_cast<jlong>(r.outputHeight);
        env->SetLongArrayRegion(into, 0, static_cast<jsize>(ML_READING_COUNT), out.data());
        if (env->ExceptionCheck() != JNI_FALSE) env->ExceptionClear();
    });
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_pollLossFeedback(
    JNIEnv* env, jobject, jint handle, jlongArray into) {
    guardedVoid([env, handle, into] {
        if (into == nullptr || env->GetArrayLength(into) < static_cast<jsize>(ML_LOSS_COUNT)) {
            return;
        }
        LossFeedback fb{};
        const bool ok = viewers().readWith<bool>(handle, false, [&](MoonlightMediaViewer& v) {
            fb = v.pollLossFeedback();
            return true;
        });
        if (!ok) return;
        std::array<jlong, ML_LOSS_COUNT> out{};
        out[ML_LOSS_HAS] = fb.hasLoss ? 1 : 0;
        out[ML_LOSS_NEEDS_IDR] = fb.needsIdr ? 1 : 0;
        out[ML_LOSS_START_FRAME] = static_cast<jlong>(fb.startFrame);
        out[ML_LOSS_END_FRAME] = static_cast<jlong>(fb.endFrame);
        out[ML_LOSS_LAST_COMPLETE] = static_cast<jlong>(fb.lastCompleteFrame);
        env->SetLongArrayRegion(into, 0, static_cast<jsize>(ML_LOSS_COUNT), out.data());
        if (env->ExceptionCheck() != JNI_FALSE) env->ExceptionClear();
    });
}

JNIEXPORT void JNICALL Java_com_tinkernorth_dish_core_jni_MoonlightNative_closeViewer(JNIEnv*,
                                                                                      jobject,
                                                                                      jint handle) {
    guardedVoid([handle] {
        const auto v = viewers().find(handle);
        if (!v) return;
        v->close();
        viewers().remove(handle);
    });
}

} // extern "C"
