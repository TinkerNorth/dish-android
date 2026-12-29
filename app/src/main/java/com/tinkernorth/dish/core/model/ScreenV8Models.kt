// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** Canonical Protocol v8 input control policy (Errata §1.5.B). */
enum class InputControlMode(
    val wire: String,
) {
    INTERACTIVE("interactive"),
    GAMEPAD_ONLY("gamepad_only"),
    VIEW_ONLY("view_only"),
}

fun inputControlModeOf(wire: String?): InputControlMode =
    InputControlMode.entries.firstOrNull { it.wire.equals(wire, ignoreCase = true) } ?: InputControlMode.VIEW_ONLY

fun InputControlMode.nextCycle(): InputControlMode =
    when (this) {
        InputControlMode.INTERACTIVE -> InputControlMode.GAMEPAD_ONLY
        InputControlMode.GAMEPAD_ONLY -> InputControlMode.VIEW_ONLY
        InputControlMode.VIEW_ONLY -> InputControlMode.INTERACTIVE
    }

/** Canonical Protocol v8 per-stream audio route (100-reconciled §1.1). */
enum class StreamAudioRouteV8(
    val wire: String,
) {
    WITH_STREAM("with_stream"),
    DEVICE_ONLY("device_only"),
    PC_ONLY("pc_only"),
    BOTH("both"),
    OFF("off"),
}

fun streamAudioRouteV8Of(wire: String?): StreamAudioRouteV8 =
    StreamAudioRouteV8.entries.firstOrNull { it.wire.equals(wire, ignoreCase = true) } ?: StreamAudioRouteV8.WITH_STREAM

fun soundRouteToV8AudioRoute(route: SoundRoute): StreamAudioRouteV8 =
    when (route) {
        SoundRoute.WITH_THE_PICTURE -> StreamAudioRouteV8.WITH_STREAM
        SoundRoute.ONE_DEVICE -> StreamAudioRouteV8.DEVICE_ONLY
        SoundRoute.OFF -> StreamAudioRouteV8.OFF
    }

/** Canonical snake_case reasons why a separate screen cannot be opened (100-reconciled §1.1). */
enum class SeparateScreenReason(
    val wire: String,
) {
    DRIVER_NOT_INSTALLED("driver_not_installed"),
    DRIVER_OUTDATED("driver_outdated"),
    DRIVER_UNHEALTHY("driver_unhealthy"),
    LIMIT_REACHED("limit_reached"),
    OS_UNSUPPORTED("os_unsupported"),
    SINGLE_DISPLAY_ONLY("single_display_only"),
}

fun separateScreenReasonOf(wire: String?): SeparateScreenReason? {
    val clean = wire?.trim()?.takeIf(String::isNotEmpty) ?: return null
    return SeparateScreenReason.entries.firstOrNull { it.wire.equals(clean, ignoreCase = true) }
}

/** 6-state virtual display driver version state (100-reconciled §1.1: both CURRENT & NEWER are ready). */
enum class DriverVersionState(
    val wire: String,
) {
    CURRENT("current"),
    OUTDATED("outdated"),
    NEWER("newer"),
    NOT_INSTALLED("notInstalled"),
    UNHEALTHY("unhealthy"),
    UNKNOWN("unknown"),
    ;

    val isReady: Boolean get() = this == CURRENT || this == NEWER
}

fun driverVersionStateOf(wire: String?): DriverVersionState {
    val clean = wire?.trim()?.takeIf(String::isNotEmpty) ?: return DriverVersionState.UNKNOWN
    return DriverVersionState.entries.firstOrNull { it.wire.equals(clean, ignoreCase = true) } ?: DriverVersionState.UNKNOWN
}

/** Canonical Protocol v8 Cast receiver telemetry overlay mode (`POST /api/screen/overlay`). */
enum class CastOverlayMode(
    val wire: String,
) {
    OFF("off"),
    INTRO("intro"),
    PINNED("pinned"),
}

fun castOverlayModeOf(wire: String?): CastOverlayMode =
    CastOverlayMode.entries.firstOrNull { it.wire.equals(wire, ignoreCase = true) } ?: CastOverlayMode.INTRO

/** Cast device capability classification from `GET /api/screen/targets` (Errata §1.5.B). */
enum class CastCapabilityTier(
    val wire: String,
) {
    ANDROID_TV("android-tv"),
    CAST_OS("cast-os"),
    AUDIO_ONLY("audio-only"),
    UNKNOWN("unknown"),
}

fun castCapabilityTierOf(wire: String?): CastCapabilityTier {
    val normalized = wire?.trim()?.lowercase()?.replace('_', '-') ?: return CastCapabilityTier.UNKNOWN
    return CastCapabilityTier.entries.firstOrNull { it.wire == normalized } ?: CastCapabilityTier.UNKNOWN
}

data class NativeDishTvMatch(
    val deviceId: String,
    val name: String,
    val online: Boolean,
    val platform: String = "androidtv",
)

data class DisplaySourceInfo(
    val id: String,
    val name: String,
    val virtual: Boolean = false,
    val width: Int = 0,
    val height: Int = 0,
    val refreshHz: Int = 0,
    val hdr10: Boolean = false,
    val active: Boolean = false,
    val attachCount: Int = 0,
)

data class VirtualDisplayDriverInfo(
    val available: Boolean = false,
    val driverName: String? = null,
    val version: String? = null,
    val bundledVersion: String? = null,
    val versionState: DriverVersionState = DriverVersionState.UNKNOWN,
    val maxVirtualDisplays: Int = 0,
    val activeVirtualDisplays: Int = 0,
    val maxDisplays: Int = 0,
) {
    val effectiveMaxDisplays: Int get() = maxOf(maxVirtualDisplays, maxDisplays)
    val isVersionReady: Boolean
        get() = versionState.isReady || (versionState == DriverVersionState.UNKNOWN && available)
    val canCreateVirtual: Boolean
        get() = available && isVersionReady && activeVirtualDisplays < effectiveMaxDisplays
}

data class DisplaysCatalog(
    val displays: List<DisplaySourceInfo> = emptyList(),
    val virtualDisplayDriver: VirtualDisplayDriverInfo = VirtualDisplayDriverInfo(),
    val canStartSeparateScreen: Boolean = virtualDisplayDriver.canCreateVirtual,
    val unavailableReason: SeparateScreenReason? = null,
)

data class SessionSummaryInfo(
    val displayId: String,
    val displayLabel: String,
    val displayKind: String = "physical",
    val activeAppId: String? = null,
    val activeAppName: String? = null,
    val viewerCount: Int = 0,
    val joinable: Boolean = true,
    val isOwn: Boolean = false,
    val hasAudio: Boolean = false,
    val includesCast: Boolean = false,
    val castTargetName: String? = null,
)

data class MultiStreamMeta(
    val supported: Boolean = false,
    val callerRole: String = "guest",
    val panicMuted: Boolean = false,
    val virtualDisplayDriver: VirtualDisplayDriverInfo = VirtualDisplayDriverInfo(),
    val canStartSeparateScreen: Boolean = false,
    val separateScreenReason: SeparateScreenReason? = null,
    val capturedAudioChannels: Int? = null,
    val activeStreamCount: Int = 0,
    val otherActiveVideoStreams: Int = 0,
) {
    val isAdmin: Boolean get() = callerRole.equals("admin", ignoreCase = true)
}

data class StreamCapacity(
    val activeStreams: Int = 0,
    val maxStreams: Int = 1,
    val encoderSessionsUsed: Int = 0,
    val encoderSessionsMax: Int = 1,
    val activeVirtualDisplays: Int = 0,
    val maxVirtualDisplays: Int = 0,
)

data class ActiveStreamInfo(
    val id: Long,
    val deviceId: String,
    val deviceName: String,
    val displayId: String,
    val displayName: String,
    val inputMode: InputControlMode = InputControlMode.VIEW_ONLY,
    val isSelf: Boolean = false,
    val videoSummary: String = "",
    val hasVideo: Boolean = true,
    val hasAudio: Boolean = false,
    val audioChannels: Int = SOUND_CHANNELS,
)

data class RosterMemberInfo(
    val streamId: Long,
    val deviceId: String,
    val deviceName: String,
    val role: String = "guest",
    val displayId: String = "",
    val displayName: String = "",
    val inputMode: InputControlMode = InputControlMode.VIEW_ONLY,
    val isSelf: Boolean = false,
    val videoSummary: String = "",
)

data class StreamsRoster(
    val epoch: Long = 0,
    val meta: MultiStreamMeta = MultiStreamMeta(),
    val capacity: StreamCapacity = StreamCapacity(),
    val displays: List<DisplaySourceInfo> = emptyList(),
    val streams: List<ActiveStreamInfo> = emptyList(),
    val roster: List<RosterMemberInfo> = emptyList(),
    val sessions: List<SessionSummaryInfo> = emptyList(),
)

internal data class MultiStreamParsed(
    val meta: MultiStreamMeta,
    val capacity: StreamCapacity,
    val displays: List<DisplaySourceInfo>,
    val streams: List<ActiveStreamInfo>,
    val roster: List<RosterMemberInfo>,
    val sessions: List<SessionSummaryInfo>,
)

data class StreamCreateOffer(
    val streamId: Long,
    val port: Int,
    val saltHex: String,
    val viewerTag: String,
    val aead: String? = null,
    val video: StreamVideo? = null,
    val hasSound: Boolean = false,
    val audioChannels: Int = SOUND_CHANNELS,
    val capturedChannels: Int? = null,
    val soundStrategy: HostSoundStrategy? = null,
    val reportEveryFrames: Int? = null,
    val maxFrameBytes: Int? = null,
    val fastPath: Int = 2,
    val displayId: String? = null,
    val inputPolicy: InputControlMode? = null,
) {
    fun toScreenStream(viewer: ViewerDto): ScreenStream? {
        val cipher =
            aead?.let(::mediaCipherOf)
                ?: if (MediaCipher.AES_256_GCM.wire in viewer.aead) MediaCipher.AES_256_GCM else MediaCipher.CHACHA20_POLY1305
        val wired = viewer.link == "ethernet" || viewer.link == "usb"
        val reportEvery = (reportEveryFrames ?: if (wired) 1 else DEFAULT_WIFI_REPORT_EVERY).coerceAtLeast(1)
        val maxBytes = maxFrameBytes?.takeIf { it in 1..MAX_FRAME_BYTES } ?: MAX_FRAME_BYTES
        if (streamId !in 1..U32_MAX || port !in 1..HIGHEST_PORT) return null
        if (!isValidStreamHex(STREAM_SALT_HEX_LEN, saltHex) || !isValidStreamHex(VIEWER_TAG_HEX_LEN, viewerTag)) return null
        return ScreenStream(
            id = streamId,
            port = port,
            saltHex = saltHex,
            viewerTag = viewerTag.lowercase(),
            cipher = cipher,
            video = video,
            hasSound = hasSound,
            audioChannels = audioChannels.takeIf { it == SOUND_CHANNELS_51 || it == SOUND_CHANNELS_71 } ?: SOUND_CHANNELS,
            capturedChannels = capturedChannels?.takeIf { it > 0 },
            reportEveryFrames = reportEvery,
            maxFrameBytes = maxBytes,
            soundStrategy = soundStrategy,
        )
    }

    private companion object {
        const val DEFAULT_WIFI_REPORT_EVERY = 4
        const val STREAM_SALT_HEX_LEN = 32
        const val VIEWER_TAG_HEX_LEN = 16
        const val HIGHEST_PORT = 65_535
        const val U32_MAX = 0xFFFF_FFFFL
    }
}

/** Parsed response of `PATCH /api/screen/streams/:id` (100-reconciled §1.1: `fastPath` 1|2|3 + optional rotated stream). */
data class StreamPatchResult(
    val fastPath: Int = 1,
    val streamId: Long = 0,
    val video: StreamVideo? = null,
    val hasSound: Boolean = false,
    val audioChannels: Int = SOUND_CHANNELS,
    val capturedChannels: Int? = null,
    val soundStrategy: HostSoundStrategy? = null,
    val displayId: String? = null,
    val inputPolicy: InputControlMode? = null,
    val rotatedOffer: StreamCreateOffer? = null,
)

private fun isValidStreamHex(
    length: Int,
    text: String,
): Boolean = text.length == length && text.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

@Serializable
data class NativeDishTvMatchDto(
    val deviceId: String = "",
    val name: String = "",
    val online: Boolean = false,
    val platform: String = "androidtv",
)

@Serializable
data class DisplaySourceDto(
    val id: String = "",
    val kind: String = "",
    val label: String = "",
    val friendlyName: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val refreshHz: Int = 0,
    val hdr10: Boolean = false,
    val primary: Boolean = false,
    val attachCount: Int = 0,
)

@Serializable
data class VirtualDisplayDriverDto(
    val id: String? = null,
    val installed: Boolean = false,
    val version: String? = null,
    val bundledVersion: String? = null,
    val versionState: String? = null,
    val inDriverEncode: Boolean = false,
    val maxRefreshHz: Int = 0,
    val maxDisplays: Int = 0,
)

@Serializable
data class DisplaysCatalogDto(
    val epoch: Long = 0,
    val maxVirtualDisplays: Int = 0,
    val activeVirtualDisplays: Int = 0,
    val canCreateSeparateScreen: Boolean? = null,
    val canStartSeparateScreen: Boolean? = null,
    val virtualDisplayUnavailableReason: String? = null,
    val separateScreenReason: String? = null,
    val displays: List<DisplaySourceDto> = emptyList(),
    val virtualDisplayDriver: VirtualDisplayDriverDto = VirtualDisplayDriverDto(),
)

@Serializable
data class SessionActiveAppDto(
    val id: String = "",
    val name: String = "",
    val state: String = "",
)

@Serializable
data class SessionSummaryDto(
    val displayId: String = "",
    val displayLabel: String = "",
    val displayKind: String = "physical",
    val activeApp: SessionActiveAppDto? = null,
    val viewerCount: Int = 0,
    val joinable: Boolean = true,
    val isOwn: Boolean = false,
    val hasAudio: Boolean = false,
    val includesCast: Boolean = false,
    val castTargetName: String? = null,
)

@Serializable
data class ActiveStreamInfoDto(
    val streamId: Long = 0,
    val transport: String = "native",
    val state: String = "",
    val ownerRole: String = "guest",
    val deviceId: String = "",
    val deviceName: String = "",
    val displaySourceId: String = "",
    val displayKind: String = "physical",
    val hasVideo: Boolean = false,
    val hasAudio: Boolean = false,
    val inputPolicy: String = "view_only",
    val audioRoute: String = "off",
    val audioSource: String = "",
    val soundStrategy: String? = null,
    val audioChannels: Int = 0,
    val video: StreamVideoDto? = null,
    val degradationReason: String? = null,
    val softwareEncoder: Boolean = false,
)

@Serializable
data class MultiStreamMetaDto(
    val epoch: Long = 0,
    val supported: Boolean = true,
    val callerRole: String? = null,
    val maxStreams: Int = 1,
    val maxCastLanes: Int = 0,
    val maxVirtualDisplays: Int = 0,
    val activeVirtualDisplays: Int = 0,
    val activeStreamCount: Int? = null,
    val activeViewerCount: Int? = null,
    val activeVideoStreams: Int? = null,
    val otherActiveVideoStreams: Int? = null,
    val canJoinActiveStream: Boolean? = null,
    val canCreateSeparateScreen: Boolean? = null,
    val canStartSeparateScreen: Boolean? = null,
    val canCreateVirtualDisplay: Boolean? = null,
    val hasUnusedPhysicalDisplay: Boolean? = null,
    val separateScreenReason: String? = null,
    val virtualDisplayUnavailableReason: String? = null,
    val capturedAudioChannels: Int? = null,
    val panicMutedGuests: Boolean = false,
    val streams: List<ActiveStreamInfoDto> = emptyList(),
    val displays: List<DisplaySourceDto> = emptyList(),
    val sessions: List<SessionSummaryDto> = emptyList(),
)

@Serializable
data class StreamCreateReplyDto(
    val ok: Boolean = false,
    val stream: ActiveStreamInfoDto? = null,
    val port: Int = 0,
    val salt: String = "",
    val viewerTag: String = "",
    val aead: String? = null,
    val reportEveryFrames: Int? = null,
    val maxFrameBytes: Int? = null,
    val audioChannels: Int? = null,
    val capturedChannels: Int? = null,
    val fastPath: JsonElement? = null,
    val displayId: String? = null,
    val inputPolicy: String? = null,
)

@Serializable
data class StreamPatchReplyDto(
    val ok: Boolean = false,
    val fastPath: JsonElement? = null,
    val stream: ActiveStreamInfoDto? = null,
    val audioChannels: Int? = null,
    val capturedChannels: Int? = null,
    val displayId: String? = null,
    val inputPolicy: String? = null,
    val port: Int? = null,
    val salt: String? = null,
    val viewerTag: String? = null,
    val aead: String? = null,
    val reportEveryFrames: Int? = null,
    val maxFrameBytes: Int? = null,
)

@Serializable
data class StreamMutationOkDto(
    val ok: Boolean = false,
)

@Serializable
data class DisplayTargetRequestDto(
    val mode: String,
    val displayId: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val refreshHz: Int? = null,
    val hdr10: Boolean? = null,
)

@Serializable
data class StreamAudioRequestDto(
    val route: String,
    val source: String? = null,
)

@Serializable
data class StreamCreateRequestDto(
    val app: String? = null,
    val displaySource: DisplayTargetRequestDto? = null,
    val inputPolicy: String? = null,
    val takeOver: Boolean? = null,
    val audio: StreamAudioRequestDto? = null,
    val viewer: ViewerDto? = null,
    val sessionMode: String? = null,
    val quickSettings: ScreenQuickSettingsDto? = null,
)

@Serializable
data class StreamPatchRequestDto(
    val displaySource: DisplayTargetRequestDto? = null,
    val audio: StreamAudioRequestDto? = null,
    val sessionMode: String? = null,
    val quickSettings: ScreenQuickSettingsDto? = null,
)

@Serializable
data class StreamInputPolicyRequestDto(
    val inputPolicy: String,
)

@Serializable
data class RosterPanicMuteRequestDto(
    val muted: Boolean,
)

@Serializable
data class CastOverlayRequestDto(
    val overlay: String,
)
