// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import kotlinx.serialization.Serializable

// The bodies of the /api/screen routes. Every field has a default, so a PC that leaves one out or
// adds one of its own still reads; screenStateOf decides what the app may trust.

@Serializable
data class ScreenAppDto(
    val id: String = "",
    val kind: String = "",
    val name: String = "",
    val running: Boolean = false,
    val closing: Boolean = false,
    val closeState: String? = null,
    val hasArt: Boolean = false,
    val artEtag: String? = null,
    val source: String? = null,
    val category: String? = null,
    val closable: Boolean = true,
)

@Serializable
data class CurrentAppDto(
    val id: String = "",
    val state: String = "",
)

@Serializable
data class ScreenPlaceDto(
    val on: String = "none",
    val target: String = "",
    val name: String = "",
    val sentBy: String = "",
)

@Serializable
data class ScreenSoundDto(
    val on: String = "none",
    val route: String = "",
    val target: String = "",
    val name: String = "",
)

@Serializable
data class StreamVideoDto(
    val codec: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
    val hdr: String? = null,
    val bitDepth: Int? = null,
    val colorSpace: String? = null,
    val displayMode: String? = null,
    val virtualRefreshHz: Int? = null,
    val cursorChannel: Boolean? = null,
    val chroma: String? = null,
)

@Serializable
data class StreamAudioDto(
    val codec: String = "",
    val channels: Int = 0,
    val sampleRate: Int = 0,
    val frameUs: Int = 0,
    val soundStrategy: String? = null,
)

@Serializable
data class StreamTelemetryDto(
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
    val codec: String = "",
    val hdr: String = "",
    val displayMode: String = "",
    val strategyActive: String = "",
    val soundStrategyActive: String = "",
    val encoderName: String? = null,
    val softwareEncoder: Boolean? = null,
)

@Serializable
data class ScreenStreamDto(
    val id: Long = 0,
    val port: Int = 0,
    val salt: String = "",
    val viewerTag: String = "",
    val aead: String = "",
    val video: StreamVideoDto? = null,
    val audio: StreamAudioDto? = null,
    val reportEveryFrames: Int = 1,
    val maxFrameBytes: Int = 0,
    val captureStrategy: String? = null,
    val telemetry: StreamTelemetryDto? = null,
)

@Serializable
data class EndedViewingDto(
    val reason: String = "",
    val what: String = "",
    val app: String? = null,
    val epoch: Long = 0,
)

@Serializable
data class ScreenStateDto(
    val epoch: Long = 0,
    val apps: List<ScreenAppDto> = emptyList(),
    val app: CurrentAppDto? = null,
    val video: ScreenPlaceDto = ScreenPlaceDto(),
    val audio: ScreenSoundDto = ScreenSoundDto(),
    val stream: ScreenStreamDto? = null,
    val ended: EndedViewingDto? = null,
    val sessionMode: String? = null,
)

@Serializable
data class ScreenLibraryDto(
    val apps: List<ScreenAppDto> = emptyList(),
)

@Serializable
data class HostInfoDto(
    val name: String = "",
    val machineId: String = "",
    val protocolVersion: Int = 0,
    val udpPort: Int = 9876,
    val httpPort: Int = 9443,
    val macAddress: String? = null,
    val macAddresses: List<String> = emptyList(),
)

@Serializable
data class CastTargetDto(
    val id: String = "",
    val kind: String = "",
    val name: String = "",
    val model: String = "",
)

@Serializable
data class CastTargetsDto(
    val searching: Boolean = false,
    val targets: List<CastTargetDto> = emptyList(),
)

@Serializable
data class ScreenErrorDto(
    val error: String = "",
    val code: String = "",
)

@Serializable
data class ViewerVideoDto(
    val codec: String,
    val maxWidth: Int,
    val maxHeight: Int,
    val maxFps: Int,
    val hdr10: Boolean = false,
    val chroma444: Boolean? = null,
)

@Serializable
data class ViewerDisplayDto(
    val width: Int,
    val height: Int,
    val refreshHz: Int,
    val hdr10: Boolean = false,
    val maxLuminanceNits: Int? = null,
)

@Serializable
data class ViewerAudioDto(
    val codecs: List<String>,
    val maxChannels: Int,
)

// The viewer's own secret on its way into the request that names it. Nothing prints it.
@Serializable
@JvmInline
value class ViewerSalt(
    val hex: String,
) {
    override fun toString(): String = "(viewer salt)"
}

@Serializable
data class ViewerDto(
    val port: Int,
    val salt: ViewerSalt,
    val video: List<ViewerVideoDto>,
    val display: ViewerDisplayDto,
    val audio: ViewerAudioDto,
    val aead: List<String>,
    val link: String,
    val cursor: Boolean? = null,
)

@Serializable
data class ScreenWriteDto(
    val app: String? = null,
    val video: String? = null,
    val audio: String? = null,
    val keep: Long? = null,
    val viewer: ViewerDto? = null,
    val sessionMode: String? = null,
    val onGameExit: String? = null,
    val maxBitrateMbps: Int? = null,
    val pacing: String? = null,
    val preferredCodec: String? = null,
    val preferredHdr: String? = null,
    val preferredAudioChannels: Int? = null,
    val targetResolution: String? = null,
)

const val PLACE_NONE = "none"
const val PLACE_SELF = "self"
const val PLACE_OTHER = "other"
const val PLACE_CAST = "cast"

private const val STARTING = "starting"

private fun placeOf(
    on: String,
    target: String,
    name: String,
    sentBy: String = "",
): ScreenPlace =
    when (on) {
        PLACE_SELF -> ScreenPlace.Here
        PLACE_OTHER -> ScreenPlace.AnotherDevice
        PLACE_CAST -> ScreenPlace.Cast(target, name, sentBySelf = sentBy == PLACE_SELF)
        else -> ScreenPlace.Nowhere
    }

private fun soundOf(dto: ScreenSoundDto) =
    ScreenSound(placeOf(dto.on, dto.target, dto.name), SoundRoute.entries.firstOrNull { it.wire == dto.route })

private fun endedViewingOf(dto: EndedViewingDto) =
    EndedViewing(endReasonOf(dto.reason), EndedPart.entries.firstOrNull { it.wire == dto.what }, dto.app, dto.epoch)

private fun screenAppOf(dto: ScreenAppDto) =
    ScreenApp(
        id = dto.id,
        kind = screenAppKindOf(dto.kind),
        name = dto.name,
        running = dto.running,
        closing = dto.closing,
        closeState = dto.closeState,
        hasArt = dto.hasArt,
        artEtag = dto.artEtag?.takeIf { it.isNotBlank() },
        source = dto.source?.takeIf { it.isNotBlank() },
        category = dto.category?.takeIf { it.isNotBlank() },
        closable = dto.closable,
    )

internal fun screenStateOf(dto: ScreenStateDto): ScreenState =
    ScreenState(
        epoch = dto.epoch,
        apps = dto.apps.filter { it.id.isNotEmpty() }.map(::screenAppOf),
        app = dto.app?.takeIf { it.id.isNotEmpty() }?.let { CurrentApp(it.id, starting = it.state == STARTING) },
        video = placeOf(dto.video.on, dto.video.target, dto.video.name, dto.video.sentBy),
        audio = soundOf(dto.audio),
        stream = dto.stream?.let(::screenStreamOf),
        ended = dto.ended?.let(::endedViewingOf),
        sessionMode = sessionModeOf(dto.sessionMode),
    )

internal fun screenLibraryOf(dto: ScreenLibraryDto): ScreenLibrary =
    ScreenLibrary(apps = dto.apps.filter { it.id.isNotEmpty() }.map(::screenAppOf))

internal fun castTargetsOf(dto: CastTargetsDto): CastTargets =
    CastTargets(dto.searching, dto.targets.filter { it.id.isNotEmpty() }.map { CastTarget(it.id, it.name, it.model) })
