// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive

// The bodies of the /api/screen routes. Every field has a default, so a PC that leaves one out or
// adds one of its own still reads; screenStateOf decides what the app may trust.

@Serializable
data class ScreenAppArtSlotDto(
    val available: Boolean = false,
    val etag: String? = null,
    val aspect: String? = null,
)

@Serializable
data class ScreenAppArtDto(
    val cover: ScreenAppArtSlotDto? = null,
    val hero: ScreenAppArtSlotDto? = null,
    val logo: ScreenAppArtSlotDto? = null,
    val icon: ScreenAppArtSlotDto? = null,
)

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
    // Additive D-104 offline library metadata fields.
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
    val art: JsonElement? = null,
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
    val bitrateKbps: Int = 0,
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
    val multiStream: MultiStreamMetaDto? = null,
    val capacity: StreamCapacityDto? = null,
    val displays: List<DisplaySourceDto> = emptyList(),
    val streams: List<ActiveStreamInfoDto> = emptyList(),
    val roster: List<RosterMemberDto> = emptyList(),
)

@Serializable
data class ScreenLibraryDto(
    val epoch: Long = 0,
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
    val capabilityTier: String? = null,
    val nativeDish: NativeDishTvMatchDto? = null,
)

@Serializable
data class CastTargetsDto(
    val searching: Boolean = false,
    val targets: List<CastTargetDto> = emptyList(),
    val castBlocked: Boolean = false,
)

@Serializable
data class ScreenErrorDto(
    val error: String = "",
    val code: String = "",
    val maxVirtualDisplays: Int? = null,
    val fallbackDisplayId: String? = null,
)

@Serializable
data class ViewerVideoDto(
    val codec: String,
    val maxWidth: Int,
    val maxHeight: Int,
    val maxFps: Int,
    val hdr10: Boolean = false,
    val chroma: List<String> = listOf(StreamChromaPreference.YUV_420.wire),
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
    val liveCodecSwitch: Boolean = false,
)

/**
 * Satellite Protocol 7 nested `quickSettings` payload for `POST /api/screen` (D-103).
 * Setting `maxBitrateKbps = 0` resets any active manual bitrate cap back to adaptive Auto.
 */
@Serializable
data class ScreenQuickSettingsDto(
    val maxWidth: Int? = null,
    val maxHeight: Int? = null,
    val maxFps: Int? = null,
    val maxBitrateKbps: Int? = null,
    val hdr: String? = null,
    val codec: String? = null,
    val chroma: String? = null,
    val audioChannels: Int? = null,
    val pacingMode: String? = null,
    val displayStrategy: String? = null,
    val soundStrategy: String? = null,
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
    val quickSettings: ScreenQuickSettingsDto? = null,
)

/**
 * Converts resolved client stream settings into Satellite Protocol 7's `quickSettings` object.
 * When [includeAutoResets] is true (live updates via `keep`), emits explicit Satellite reset
 * sentinels (`0` / `"auto"`) for every resettable knob so clearing an earlier override takes effect.
 */
fun ResolvedStreamSettings.toWireQuickSettings(includeAutoResets: Boolean = false): ScreenQuickSettingsDto {
    val s = effective
    val explicitWidth =
        when (s.resolution) {
            StreamResolutionPreset.AUTO -> if (includeAutoResets) 0 else null
            StreamResolutionPreset.NATIVE -> targetWidth
            else -> s.resolution.width
        }
    val explicitHeight =
        when (s.resolution) {
            StreamResolutionPreset.AUTO -> if (includeAutoResets) 0 else null
            StreamResolutionPreset.NATIVE -> targetHeight
            else -> s.resolution.height
        }
    val maxFps = s.refreshRateHz.takeIf { it > 0 } ?: 0.takeIf { includeAutoResets }
    val maxBitrateKbps = (s.bitrateMbps * 1000).takeIf { s.bitrateMbps > 0 } ?: 0.takeIf { includeAutoResets }
    val hdrWire =
        when (s.hdr) {
            StreamHdrPreference.AUTO -> "auto"
            StreamHdrPreference.ON -> "hdr10"
            StreamHdrPreference.OFF -> "sdr"
        }
    return ScreenQuickSettingsDto(
        maxWidth = explicitWidth,
        maxHeight = explicitHeight,
        maxFps = maxFps,
        maxBitrateKbps = maxBitrateKbps,
        hdr = hdrWire,
        codec = s.codec.wire.takeIf { s.codec != StreamCodecPreference.AUTO || includeAutoResets },
        chroma = s.chroma.wire,
        audioChannels = s.audioChannels.channels ?: 0.takeIf { includeAutoResets },
        pacingMode = s.pacing.wire,
        displayStrategy = s.displayStrategy.wire.takeIf { s.displayStrategy != StreamDisplayStrategyPreference.AUTO || includeAutoResets },
        soundStrategy = s.soundStrategy.wire.takeIf { s.soundStrategy != StreamSoundStrategyPreference.AUTO || includeAutoResets },
    )
}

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

private fun artSlotFromJson(element: JsonElement?): ScreenAppArtSlot? {
    val obj = element as? JsonObject ?: return null
    val available = obj["available"]?.jsonPrimitive?.booleanOrNull == true
    val etag =
        obj["etag"]
            ?.jsonPrimitive
            ?.takeIf { it.isString }
            ?.content
            ?.takeIf(String::isNotBlank)
    val aspect =
        obj["aspect"]
            ?.jsonPrimitive
            ?.takeIf { it.isString }
            ?.content
            ?.takeIf(String::isNotBlank)
    return if (available) ScreenAppArtSlot(available = true, etag = etag, aspect = aspect) else null
}

private fun screenAppArtOf(
    element: JsonElement?,
    legacyHasArt: Boolean,
    legacyEtag: String?,
): ScreenAppArt? {
    val cleanEtag = legacyEtag?.takeIf(String::isNotBlank)
    val obj = element as? JsonObject
    if (obj == null) {
        return if (legacyHasArt) {
            ScreenAppArt(cover = ScreenAppArtSlot(available = true, etag = cleanEtag, aspect = "2:3"))
        } else {
            null
        }
    }
    val cover = artSlotFromJson(obj["cover"])
    val hero = artSlotFromJson(obj["hero"])
    val logo = artSlotFromJson(obj["logo"])
    val icon = artSlotFromJson(obj["icon"])
    val hasPrimary = cover != null || hero != null
    val hasSecondary = logo != null || icon != null
    if (!hasPrimary && !hasSecondary) return null
    return ScreenAppArt(cover = cover, hero = hero, logo = logo, icon = icon)
}

private fun screenAppOf(dto: ScreenAppDto): ScreenApp {
    val art = screenAppArtOf(dto.art, dto.hasArt, dto.artEtag)
    val hasCoverOrHero = dto.hasArt || art?.cover?.available == true || art?.hero?.available == true
    val coverAvailable = hasCoverOrHero || art?.icon?.available == true
    val coverEtag = dto.artEtag?.takeIf(String::isNotBlank) ?: art?.cover?.etag ?: art?.hero?.etag
    return ScreenApp(
        id = dto.id,
        kind = screenAppKindOf(dto.kind),
        name = dto.name,
        running = dto.running,
        closing = dto.closing,
        closeState = dto.closeState,
        hasArt = coverAvailable,
        artEtag = coverEtag,
        source = dto.source?.takeIf { it.isNotBlank() },
        category = dto.category?.takeIf { it.isNotBlank() },
        closable = dto.closable,
        sortTitle = dto.sortTitle?.takeIf(String::isNotBlank),
        installed = dto.installed,
        lastPlayed = dto.lastPlayed?.takeIf { it > 0L },
        playtimeMinutes = dto.playtimeMinutes?.takeIf { it >= 0 },
        sizeOnDiskBytes = dto.sizeOnDiskBytes?.takeIf { it > 0L },
        releaseYear = dto.releaseYear?.takeIf { it > 0 },
        genres = dto.genres.filter(String::isNotBlank),
        favorite = dto.favorite,
        hidden = dto.hidden,
        hdrSupported = dto.hdrSupported,
        art = art,
    )
}

internal fun screenStateOf(dto: ScreenStateDto): ScreenState =
    ScreenState(
        epoch = dto.epoch,
        apps = dto.apps.filter { it.id.isNotEmpty() && !it.hidden }.map(::screenAppOf),
        app = dto.app?.takeIf { it.id.isNotEmpty() }?.let { CurrentApp(it.id, starting = it.state == STARTING) },
        video = placeOf(dto.video.on, dto.video.target, dto.video.name, dto.video.sentBy),
        audio = soundOf(dto.audio),
        stream = dto.stream?.let(::screenStreamOf),
        ended = dto.ended?.let(::endedViewingOf),
        sessionMode = sessionModeOf(dto.sessionMode),
        multiStream = dto.multiStream?.let(::multiStreamMetaOf),
        capacity = dto.capacity?.let(::streamCapacityOf),
        displays = dto.displays.filter { it.id.isNotEmpty() }.map(::displaySourceOf),
        streams = dto.streams.filter { it.id > 0L }.map(::activeStreamInfoOf),
        roster = dto.roster.filter { it.streamId > 0L }.map(::rosterMemberInfoOf),
    )

internal fun screenLibraryOf(dto: ScreenLibraryDto): ScreenLibrary =
    ScreenLibrary(apps = dto.apps.filter { it.id.isNotEmpty() && !it.hidden }.map(::screenAppOf))

internal fun castTargetsOf(dto: CastTargetsDto): CastTargets =
    CastTargets(
        searching = dto.searching,
        targets =
            dto.targets.filter { it.id.isNotEmpty() }.map {
                CastTarget(
                    id = it.id,
                    name = it.name,
                    model = it.model,
                    capabilityTier = castCapabilityTierOf(it.capabilityTier),
                    nativeDish = nativeDishTvMatchOf(it.nativeDish),
                )
            },
        castBlocked = dto.castBlocked,
    )
