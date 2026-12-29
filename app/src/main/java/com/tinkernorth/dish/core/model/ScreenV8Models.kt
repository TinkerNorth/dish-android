// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import kotlinx.serialization.Serializable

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

/** Canonical Protocol v8 per-stream audio route (Errata §1.5.B). */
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

/** Cast device capability classification from `GET /api/screen/targets`. */
enum class CastCapabilityTier(
    val wire: String,
) {
    ANDROID_TV("android_tv"),
    CAST_OS("cast_os"),
    AUDIO_ONLY("audio_only"),
    UNKNOWN("unknown"),
}

fun castCapabilityTierOf(wire: String?): CastCapabilityTier =
    CastCapabilityTier.entries.firstOrNull { it.wire.equals(wire, ignoreCase = true) } ?: CastCapabilityTier.UNKNOWN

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
)

data class VirtualDisplayDriverInfo(
    val available: Boolean = false,
    val driverName: String? = null,
    val maxVirtualDisplays: Int = 0,
    val activeVirtualDisplays: Int = 0,
) {
    val canCreateVirtual: Boolean get() = available && activeVirtualDisplays < maxVirtualDisplays
}

data class DisplaysCatalog(
    val displays: List<DisplaySourceInfo> = emptyList(),
    val virtualDisplayDriver: VirtualDisplayDriverInfo = VirtualDisplayDriverInfo(),
)

data class MultiStreamMeta(
    val supported: Boolean = false,
    val callerRole: String = "guest",
    val panicMuted: Boolean = false,
    val virtualDisplayDriver: VirtualDisplayDriverInfo = VirtualDisplayDriverInfo(),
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
    val name: String = "",
    val virtual: Boolean = false,
    val width: Int = 0,
    val height: Int = 0,
    val refreshHz: Int = 0,
    val hdr10: Boolean = false,
    val active: Boolean = false,
)

@Serializable
data class VirtualDisplayDriverDto(
    val available: Boolean = false,
    val driverName: String? = null,
    val maxVirtualDisplays: Int = 0,
    val activeVirtualDisplays: Int = 0,
)

@Serializable
data class DisplaysCatalogDto(
    val displays: List<DisplaySourceDto> = emptyList(),
    val virtualDisplayDriver: VirtualDisplayDriverDto = VirtualDisplayDriverDto(),
)

@Serializable
data class MultiStreamMetaDto(
    val supported: Boolean = false,
    val callerRole: String = "guest",
    val panicMuted: Boolean = false,
    val virtualDisplayDriver: VirtualDisplayDriverDto = VirtualDisplayDriverDto(),
)

@Serializable
data class StreamCapacityDto(
    val activeStreams: Int = 0,
    val maxStreams: Int = 1,
    val encoderSessionsUsed: Int = 0,
    val encoderSessionsMax: Int = 1,
    val activeVirtualDisplays: Int = 0,
    val maxVirtualDisplays: Int = 0,
)

@Serializable
data class ActiveStreamInfoDto(
    val id: Long = 0,
    val deviceId: String = "",
    val deviceName: String = "",
    val displayId: String = "",
    val displayName: String = "",
    val inputMode: String = "view_only",
    val isSelf: Boolean = false,
    val videoSummary: String = "",
)

@Serializable
data class RosterMemberDto(
    val streamId: Long = 0,
    val deviceId: String = "",
    val deviceName: String = "",
    val role: String = "guest",
    val displayId: String = "",
    val displayName: String = "",
    val inputMode: String = "view_only",
    val isSelf: Boolean = false,
    val videoSummary: String = "",
)

@Serializable
data class DisplayTargetRequestDto(
    val mode: String,
    val displayId: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val refreshHz: Int? = null,
    val hdr10: Boolean? = null,
    val persistentIdentity: Boolean? = null,
)

@Serializable
data class StreamAudioRequestDto(
    val route: String,
)

@Serializable
data class StreamCreateRequestDto(
    val app: String? = null,
    val displayTarget: DisplayTargetRequestDto? = null,
    val requestedInputMode: String? = null,
    val takeOver: Boolean? = null,
    val audio: StreamAudioRequestDto? = null,
    val viewer: ViewerDto? = null,
    val sessionMode: String? = null,
    val quickSettings: ScreenQuickSettingsDto? = null,
)

@Serializable
data class StreamPatchRequestDto(
    val displayId: String? = null,
    val audio: StreamAudioRequestDto? = null,
    val viewer: ViewerDto? = null,
    val sessionMode: String? = null,
    val quickSettings: ScreenQuickSettingsDto? = null,
)

@Serializable
data class StreamInputPolicyRequestDto(
    val inputMode: String,
)

@Serializable
data class RosterPanicMuteRequestDto(
    val muted: Boolean,
)

@Serializable
data class CastOverlayRequestDto(
    val overlay: String,
)
