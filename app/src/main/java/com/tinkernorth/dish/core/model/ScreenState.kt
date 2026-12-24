// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

// What `GET /api/screen` says, as the app uses it: the apps a PC can start, where its picture and its
// sound are, and the stream this device was offered. Another paired device is never named.

enum class ScreenAppKind(
    val wire: String,
) {
    DESKTOP("desktop"),
    STEAM_BIG_PICTURE("steamBigPicture"),
    PLAYNITE("playnite"),

    // A kind this version has not heard of: still offered, under the PC's own name.
    OTHER(""),
}

internal fun screenAppKindOf(wire: String): ScreenAppKind = ScreenAppKind.entries.firstOrNull { it.wire == wire } ?: ScreenAppKind.OTHER

data class ScreenApp(
    // Opaque: the only thing sent back.
    val id: String,
    val kind: ScreenAppKind,
    val name: String,
    val running: Boolean,
    // The PC has asked it to close and waits for it to exit.
    val closing: Boolean = false,
)

data class CurrentApp(
    val id: String,
    val starting: Boolean,
)

// Where the picture or the sound is.
sealed interface ScreenPlace {
    data object Nowhere : ScreenPlace

    data object Here : ScreenPlace

    data object AnotherDevice : ScreenPlace

    data class Cast(
        val target: String,
        val name: String,
    ) : ScreenPlace
}

enum class VideoCodec(
    val wire: String,
    val mime: String,
) {
    HEVC("hevc", "video/hevc"),
    H264("h264", "video/avc"),
}

internal fun videoCodecOf(wire: String): VideoCodec? = VideoCodec.entries.firstOrNull { it.wire == wire }

enum class MediaCipher(
    val wire: String,
) {
    AES_256_GCM("aes256gcm"),
    CHACHA20_POLY1305("chacha20poly1305"),
}

internal fun mediaCipherOf(wire: String): MediaCipher? = MediaCipher.entries.firstOrNull { it.wire == wire }

data class StreamVideo(
    val codec: VideoCodec,
    val width: Int,
    val height: Int,
    val fps: Int,
)

// The stream this device was offered. A stream's id, keys and picture never change; it may gain or
// lose its sound while it lives.
data class ScreenStream(
    val id: Long,
    val port: Int,
    val saltHex: String,
    val cipher: MediaCipher,
    val video: StreamVideo?,
    val hasSound: Boolean,
    val reportEveryFrames: Int,
    val maxFrameBytes: Int,
)

// Why a viewing ended. The number is the lane's END reason, the word the state's.
enum class EndReason(
    val wire: Int,
    val word: String,
) {
    APP_EXITED(1, "appExited"),
    LAUNCH_FAILED(2, "launchFailed"),
    CLOSED(3, "closed"),
    STOPPED(4, "stopped"),
    TAKEN_OVER(5, "takenOver"),
    DISABLED_BY_HOST(6, "disabledByHost"),
    CAPTURE_FAILED(7, "captureFailed"),
    ENCODER_FAILED(8, "encoderFailed"),
    VIEWER_LOST(9, "viewerLost"),
    SESSION_CLOSED(10, "sessionClosed"),
    SHUTDOWN(11, "shutdown"),
    RESTARTED(12, "restarted"),
    VIEWER_FAILED(13, "viewerFailed"),
}

// A reason this version has not heard of reads as a plain stop, in either form.
internal fun endReasonOf(word: String): EndReason = EndReason.entries.firstOrNull { it.word == word } ?: EndReason.STOPPED

internal fun endReasonOf(wire: Int): EndReason = EndReason.entries.firstOrNull { it.wire == wire } ?: EndReason.STOPPED

data class EndedViewing(
    val reason: EndReason,
    val app: String?,
    val epoch: Long,
)

data class ScreenState(
    val epoch: Long,
    val apps: List<ScreenApp> = emptyList(),
    val app: CurrentApp? = null,
    val video: ScreenPlace = ScreenPlace.Nowhere,
    val audio: ScreenPlace = ScreenPlace.Nowhere,
    val stream: ScreenStream? = null,
    val ended: EndedViewing? = null,
)

data class CastTarget(
    val id: String,
    val name: String,
    val model: String,
)

data class CastTargets(
    val searching: Boolean = false,
    val targets: List<CastTarget> = emptyList(),
)
