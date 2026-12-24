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
)

@Serializable
data class StreamVideoDto(
    val codec: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
)

@Serializable
data class StreamAudioDto(
    val codec: String = "",
    val channels: Int = 0,
    val sampleRate: Int = 0,
    val frameUs: Int = 0,
)

@Serializable
data class ScreenStreamDto(
    val id: Long = 0,
    val port: Int = 0,
    val salt: String = "",
    val aead: String = "",
    val video: StreamVideoDto? = null,
    val audio: StreamAudioDto? = null,
    val reportEveryFrames: Int = 1,
    val maxFrameBytes: Int = 0,
)

@Serializable
data class EndedViewingDto(
    val reason: String = "",
    val app: String? = null,
    val epoch: Long = 0,
)

@Serializable
data class ScreenStateDto(
    val epoch: Long = 0,
    val apps: List<ScreenAppDto> = emptyList(),
    val app: CurrentAppDto? = null,
    val video: ScreenPlaceDto = ScreenPlaceDto(),
    val audio: ScreenPlaceDto = ScreenPlaceDto(),
    val stream: ScreenStreamDto? = null,
    val ended: EndedViewingDto? = null,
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
)

@Serializable
data class ViewerDisplayDto(
    val width: Int,
    val height: Int,
    val refreshHz: Int,
)

@Serializable
data class ViewerAudioDto(
    val codecs: List<String>,
    val maxChannels: Int,
)

@Serializable
data class ViewerDto(
    val port: Int,
    val video: List<ViewerVideoDto>,
    val display: ViewerDisplayDto,
    val audio: ViewerAudioDto,
    val aead: List<String>,
    val link: String,
)

@Serializable
data class ScreenPutDto(
    val app: String,
    val video: String,
    val audio: String,
    val keep: Long? = null,
    val viewer: ViewerDto? = null,
)

const val PLACE_NONE = "none"
const val PLACE_SELF = "self"
const val PLACE_OTHER = "other"
const val PLACE_CAST = "cast"

// 4096 shards of 1,140 bytes: the largest frame the lane can carry.
const val MAX_FRAME_BYTES = 4_669_440

private const val STARTING = "starting"
private const val STREAM_SALT_HEX_LEN = 32
private const val HIGHEST_PORT = 65_535
private const val U32_MAX = 0xFFFF_FFFFL

private fun placeOf(dto: ScreenPlaceDto): ScreenPlace =
    when (dto.on) {
        PLACE_SELF -> ScreenPlace.Here
        PLACE_OTHER -> ScreenPlace.AnotherDevice
        PLACE_CAST -> ScreenPlace.Cast(dto.target, dto.name)
        else -> ScreenPlace.Nowhere
    }

private fun streamVideoOf(dto: StreamVideoDto): StreamVideo? {
    val codec = videoCodecOf(dto.codec) ?: return null
    val hasAShape = dto.width > 0 && dto.height > 0 && dto.fps > 0
    return if (hasAShape) StreamVideo(codec, dto.width, dto.height, dto.fps) else null
}

// The one sound the viewer plays: anything else is a stream without sound.
private fun playsHere(dto: StreamAudioDto): Boolean {
    val hasOurShape = dto.channels == SOUND_CHANNELS && dto.sampleRate == SOUND_SAMPLE_RATE && dto.frameUs == SOUND_FRAME_US
    return dto.codec == SOUND_CODEC && hasOurShape
}

const val SOUND_CODEC = "opus"
const val SOUND_CHANNELS = 2
const val SOUND_SAMPLE_RATE = 48_000
const val SOUND_FRAME_US = 5_000

private fun isAnAddress(dto: ScreenStreamDto): Boolean = dto.id in 1..U32_MAX && dto.port in 1..HIGHEST_PORT

private fun isASalt(hex: String): Boolean =
    hex.length == STREAM_SALT_HEX_LEN && hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

// Null for an offer the native viewer could not open as it stands: it is never opened by halves.
internal fun screenStreamOf(dto: ScreenStreamDto): ScreenStream? {
    val cipher = mediaCipherOf(dto.aead) ?: return null
    val video = dto.video?.let(::streamVideoOf)
    val showsWhatItNames = dto.video == null || video != null
    val isWhole = isAnAddress(dto) && isASalt(dto.salt) && dto.maxFrameBytes in 1..MAX_FRAME_BYTES
    if (!isWhole || !showsWhatItNames) return null
    return ScreenStream(
        id = dto.id,
        port = dto.port,
        saltHex = dto.salt,
        cipher = cipher,
        video = video,
        hasSound = dto.audio?.let(::playsHere) == true,
        reportEveryFrames = dto.reportEveryFrames.coerceAtLeast(1),
        maxFrameBytes = dto.maxFrameBytes,
    )
}

private fun screenAppOf(dto: ScreenAppDto) = ScreenApp(dto.id, screenAppKindOf(dto.kind), dto.name, dto.running, dto.closing)

internal fun screenStateOf(dto: ScreenStateDto): ScreenState =
    ScreenState(
        epoch = dto.epoch,
        apps = dto.apps.filter { it.id.isNotEmpty() }.map(::screenAppOf),
        app = dto.app?.takeIf { it.id.isNotEmpty() }?.let { CurrentApp(it.id, starting = it.state == STARTING) },
        video = placeOf(dto.video),
        audio = placeOf(dto.audio),
        stream = dto.stream?.let(::screenStreamOf),
        ended = dto.ended?.let { EndedViewing(endReasonOf(it.reason), it.app, it.epoch) },
    )

internal fun castTargetsOf(dto: CastTargetsDto): CastTargets =
    CastTargets(dto.searching, dto.targets.filter { it.id.isNotEmpty() }.map { CastTarget(it.id, it.name, it.model) })
