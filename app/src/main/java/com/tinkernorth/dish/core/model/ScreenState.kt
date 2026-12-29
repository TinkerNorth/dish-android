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

const val CLOSE_STATE_STILL_RUNNING = "stillRunning"

data class ScreenAppArtSlot(
    val available: Boolean = false,
    val etag: String? = null,
    val aspect: String? = null,
)

data class ScreenAppArt(
    val cover: ScreenAppArtSlot? = null,
    val hero: ScreenAppArtSlot? = null,
    val logo: ScreenAppArtSlot? = null,
    val icon: ScreenAppArtSlot? = null,
) {
    fun etagFor(variant: String): String? =
        when (variant) {
            "hero" -> hero?.etag
            "logo" -> logo?.etag
            "icon" -> icon?.etag
            else -> cover?.etag
        }

    fun isAvailable(variant: String): Boolean =
        when (variant) {
            "hero" -> hero?.available == true
            "logo" -> logo?.available == true
            "icon" -> icon?.available == true
            else -> cover?.available == true
        }
}

data class ScreenApp(
    // Opaque: the only thing sent back.
    val id: String,
    val kind: ScreenAppKind,
    val name: String,
    val running: Boolean,
    // The PC has asked it to close and waits for it to exit.
    val closing: Boolean = false,
    // Optional D-96 close lifecycle state ("none", "closing", "stillRunning").
    val closeState: String? = null,
    // Protocol 7 library & box-art metadata (D-99, D-104).
    val hasArt: Boolean = false,
    val artEtag: String? = null,
    val source: String? = null,
    val category: String? = null,
    val closable: Boolean = true,
    val sortTitle: String? = null,
    val installed: Boolean = true,
    val lastPlayed: Long? = null,
    val playtimeMinutes: Int? = null,
    val sizeOnDiskBytes: Long? = null,
    val releaseYear: Int? = null,
    val genres: List<String> = emptyList(),
    val favorite: Boolean = false,
    val hidden: Boolean = false,
    val hdrSupported: Boolean = false,
    val art: ScreenAppArt? = null,
) {
    val isStillRunning: Boolean get() = closeState == CLOSE_STATE_STILL_RUNNING
    val effectiveSortTitle: String get() = sortTitle?.takeIf(String::isNotBlank) ?: name
    val hasCoverArt: Boolean get() = art?.cover?.available == true || hasArt
    val hasHeroArt: Boolean get() = art?.hero?.available == true
    val hasLogoArt: Boolean get() = art?.logo?.available == true
}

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
        // True only when the PC says this device sent the picture to that Cast device.
        val sentBySelf: Boolean = false,
    ) : ScreenPlace
}

// What a person last chose for the sound.
enum class SoundRoute(
    val wire: String,
) {
    WITH_THE_PICTURE("picture"),

    // A device took it for itself, and the picture is not on that device.
    ONE_DEVICE("device"),
    OFF("none"),
}

data class ScreenSound(
    val on: ScreenPlace = ScreenPlace.Nowhere,
    // Null for a route this version has not heard of.
    val route: SoundRoute? = SoundRoute.WITH_THE_PICTURE,
)

enum class VideoCodec(
    val wire: String,
    val mime: String,
) {
    AV1("av1", "video/av01"),
    HEVC("hevc", "video/hevc"),
    H264("h264", "video/avc"),
}

internal fun videoCodecOf(wire: String): VideoCodec? = VideoCodec.entries.firstOrNull { it.wire == wire }

enum class ChromaSubsampling(
    val wire: String,
) {
    YUV_420("420"),
    YUV_444("444"),
}

internal fun chromaSubsamplingOf(wire: String?): ChromaSubsampling =
    if (wire == ChromaSubsampling.YUV_444.wire) ChromaSubsampling.YUV_444 else ChromaSubsampling.YUV_420

enum class SessionMode(
    val wire: String,
    val wireCode: Int,
) {
    DESKTOP("desktop", 0),
    GAME("game", 1),
}

fun sessionModeOf(wire: String?): SessionMode? = SessionMode.entries.firstOrNull { it.wire.equals(wire, ignoreCase = true) }

fun sessionModeOfCode(code: Int): SessionMode = if (code == SessionMode.GAME.wireCode) SessionMode.GAME else SessionMode.DESKTOP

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
    val hdr: StreamHdrProfile? = null,
    val bitDepth: Int? = null,
    val colorSpace: String? = null,
    val displayMode: HostDisplayStrategy? = null,
    val virtualRefreshHz: Int? = null,
    val cursorChannel: Boolean = false,
    val chroma: ChromaSubsampling = ChromaSubsampling.YUV_420,
) {
    val isHdr10: Boolean get() = hdr == StreamHdrProfile.HDR10
    val isChroma444: Boolean get() = chroma == ChromaSubsampling.YUV_444
}

// Live host-reported per-stage telemetry snapshot from GET /api/screen stream.telemetry.
data class StreamTelemetry(
    val captureUs: Long = 0,
    val encodeUs: Long = 0,
    val hostQueueUs: Long = 0,
    val networkRttUs: Long = 0,
    val clientDecodeUs: Long = 0,
    val clientPipelineUs: Long = 0,
    val fps: Int = 0,
    val bitrateBps: Long = 0,
    val targetBitrateBps: Long = 0,
    val lossPerMillion: Long? = null,
    val codec: VideoCodec? = null,
    val hdr: StreamHdrProfile? = null,
    val displayMode: HostDisplayStrategy? = null,
    val strategyActive: HostDisplayStrategy? = null,
    val soundStrategyActive: HostSoundStrategy? = null,
    val encoderName: String? = null,
    val softwareEncoder: Boolean = false,
)

// Canonical 14-field per-stage telemetry contract (D-95, contracts/screen-telemetry.json) plus
// lock-free local client presentation & jitter counters. Unmeasured timing values are 0 and
// unmeasured lossPerMillion is null.
data class ScreenTelemetrySnapshot(
    val captureUs: Long = 0,
    val encodeUs: Long = 0,
    val hostQueueUs: Long = 0,
    val networkRttUs: Long = 0,
    val clientDecodeUs: Long = 0,
    val clientPipelineUs: Long = 0,
    val fps: Int = 0,
    val bitrateBps: Long = 0,
    val lossPerMillion: Long? = null,
    val codec: String = "",
    val hdr: String = "",
    val displayMode: String = "",
    val strategyActive: String = "",
    val soundStrategyActive: String = "",
    val clientPresentUs: Long = 0,
    val jitterUs: Long = 0,
    val framesLost: Long = 0,
    val framesRepaired: Long = 0,
    val virtualRefreshHz: Int = 0,
    val encoderName: String? = null,
    val softwareEncoder: Boolean = false,
)

// The stream this device was offered. A stream's id, keys and picture never change; it may gain or
// lose its sound while it lives.
data class ScreenStream(
    val id: Long,
    val port: Int,
    val saltHex: String,
    // Which viewer it was made for.
    val viewerTag: String,
    val cipher: MediaCipher,
    val video: StreamVideo?,
    val hasSound: Boolean,
    val reportEveryFrames: Int,
    val maxFrameBytes: Int,
    // Optional D-96 capture strategy reported by Satellite ("virtual" or "mirror").
    val captureStrategy: String? = null,
    val soundStrategy: HostSoundStrategy? = null,
    val telemetry: StreamTelemetry? = null,
    val audioChannels: Int = SOUND_CHANNELS,
    val audioBitrateKbps: Int = 0,
    val capturedChannels: Int? = null,
    val soundRecovering: Boolean = false,
    val soundStrategyLocked: Boolean = false,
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
    ADMIN_STOPPED(14, "adminStopped"),
}

// A reason this version has not heard of reads as a plain stop, in either form.
internal fun endReasonOf(word: String): EndReason = EndReason.entries.firstOrNull { it.word == word } ?: EndReason.STOPPED

internal fun endReasonOf(wire: Int): EndReason = EndReason.entries.firstOrNull { it.wire == wire } ?: EndReason.STOPPED

// What a viewing that ended was: the picture, with or without its sound, or a sound taken by itself.
enum class EndedPart(
    val wire: String,
) {
    PICTURE("picture"),
    SOUND("sound"),
}

data class EndedViewing(
    val reason: EndReason,
    // Null when the PC names a part this version has not heard of.
    val what: EndedPart?,
    val app: String?,
    val epoch: Long,
)

data class ScreenState(
    val epoch: Long,
    val apps: List<ScreenApp> = emptyList(),
    val app: CurrentApp? = null,
    val video: ScreenPlace = ScreenPlace.Nowhere,
    val audio: ScreenSound = ScreenSound(),
    val stream: ScreenStream? = null,
    val ended: EndedViewing? = null,
    val sessionMode: SessionMode? = null,
    val multiStream: MultiStreamMeta? = null,
    val capacity: StreamCapacity? = null,
    val displays: List<DisplaySourceInfo> = emptyList(),
    val streams: List<ActiveStreamInfo> = emptyList(),
    val roster: List<RosterMemberInfo> = emptyList(),
    val sessions: List<SessionSummaryInfo> = emptyList(),
)

data class ScreenLibrary(
    val apps: List<ScreenApp> = emptyList(),
)

data class HostProbeIdentity(
    val name: String,
    val machineId: String,
    val protocolVersion: Int,
    val udpPort: Int,
    val httpPort: Int,
    val macAddress: String? = null,
    val macAddresses: List<String> = emptyList(),
)

data class CastTarget(
    val id: String,
    val name: String,
    val model: String,
    val capabilityTier: CastCapabilityTier = CastCapabilityTier.UNKNOWN,
    val nativeDish: NativeDishTvMatch? = null,
)

data class CastTargets(
    val searching: Boolean = false,
    val targets: List<CastTarget> = emptyList(),
    val castBlocked: Boolean = false,
)
