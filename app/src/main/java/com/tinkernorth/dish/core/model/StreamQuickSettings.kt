// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

/**
 * Full 10-knob Stream Settings matrix (D-103, amending D-101) with sparse 3-tier inheritance
 * (`Global -> Per-PC -> Per-Game -> Live Session`). Every knob defaults to `Auto` (or `Balanced`
 * pacing / `4:2:0` color) so streaming matches the active display up to 240 Hz+ and HDR10
 * automatically while allowing per-PC, per-game, and live mid-stream overrides.
 */
enum class StreamResolutionPreset(
    val wire: String,
    val width: Int?,
    val height: Int?,
) {
    AUTO("auto", null, null),
    HD_720("720p", 1280, 720),
    FHD_1080("1080p", 1920, 1080),
    QHD_1440("1440p", 2560, 1440),
    UHD_4K("4k", 3840, 2160),
    NATIVE("native", null, null),
}

enum class StreamFramePacing(
    val wire: String,
    val nativeCode: Int,
) {
    LOWEST_LATENCY("lowest_latency", 0),
    BALANCED("balanced", 1),
    SMOOTH("smooth", 2),
}

enum class StreamHdrPreference(
    val wire: String,
) {
    AUTO("auto"),
    ON("on"),
    OFF("off"),
}

enum class StreamCodecPreference(
    val wire: String,
) {
    AUTO("auto"),
    AV1("av1"),
    HEVC("hevc"),
    H264("h264"),
    PYROWAVE("pyrowave"),
}

enum class StreamChromaPreference(
    val wire: String,
) {
    YUV_420("420"),
    YUV_444("444"),
}

enum class StreamAudioChannelsPreference(
    val wire: String,
    val channels: Int?,
) {
    AUTO("auto", null),
    STEREO("stereo", SOUND_CHANNELS),
    SURROUND_51("5.1", SOUND_CHANNELS_51),
    SURROUND_71("7.1", SOUND_CHANNELS_71),
}

enum class StreamDisplayStrategyPreference(
    val wire: String,
) {
    AUTO("auto"),
    VIRTUAL("virtual"),
    PHYSICAL("physical"),
}

enum class StreamSoundStrategyPreference(
    val wire: String,
) {
    AUTO("auto"),
    VIRTUAL("virtual_sink"),
    SHARED("loopback_shared"),
}

enum class StreamSessionModePreference(
    val wire: String,
) {
    AUTO("auto"),
    GAME("game"),
    DESKTOP("desktop"),
}

enum class StreamSettingKnob {
    RESOLUTION,
    REFRESH_RATE,
    HDR,
    BITRATE,
    PACING,
    CODEC,
    CHROMA,
    AUDIO_CHANNELS,
    DISPLAY_STRATEGY,
    SESSION_MODE,
    SOUND_STRATEGY,
}

enum class StreamSettingTier {
    AUTO_DISPLAY,
    GLOBAL,
    PER_PC,
    PER_GAME,
    LIVE_SESSION,
}

enum class LiveReconfigurePath {
    NONE,
    FAST_PATH_1_ATOMIC,
    FAST_PATH_2_IN_PLACE,
    FAST_PATH_3_RECONNECT,
}

const val STREAM_BITRATE_AUTO_MBPS = 0
const val STREAM_BITRATE_MIN_MBPS = 5
const val STREAM_BITRATE_MAX_MBPS = 250
const val STREAM_REFRESH_AUTO_HZ = 0
const val STREAM_REFRESH_MIN_HZ = 24
const val STREAM_REFRESH_MAX_HZ = 480

val STANDARD_STREAM_REFRESH_PRESETS_HZ: List<Int> =
    listOf(STREAM_REFRESH_AUTO_HZ, 30, 60, 90, 120, 144, 165, 240)

data class StreamQuickSettings(
    val resolution: StreamResolutionPreset = StreamResolutionPreset.AUTO,
    // 0 = Auto (probe native max display refresh up to 240 Hz+); otherwise explicit Hz.
    val refreshRateHz: Int = STREAM_REFRESH_AUTO_HZ,
    // 0 = Auto; otherwise clamped to 5..250 Mbps.
    val bitrateMbps: Int = STREAM_BITRATE_AUTO_MBPS,
    val hdr: StreamHdrPreference = StreamHdrPreference.AUTO,
    val pacing: StreamFramePacing = StreamFramePacing.BALANCED,
    val codec: StreamCodecPreference = StreamCodecPreference.AUTO,
    val chroma: StreamChromaPreference = StreamChromaPreference.YUV_420,
    val audioChannels: StreamAudioChannelsPreference = StreamAudioChannelsPreference.AUTO,
    val displayStrategy: StreamDisplayStrategyPreference = StreamDisplayStrategyPreference.AUTO,
    val sessionMode: StreamSessionModePreference = StreamSessionModePreference.AUTO,
    val soundStrategy: StreamSoundStrategyPreference = StreamSoundStrategyPreference.AUTO,
) {
    val isAllAuto: Boolean
        get() =
            resolution == StreamResolutionPreset.AUTO &&
                refreshRateHz == STREAM_REFRESH_AUTO_HZ &&
                bitrateMbps == STREAM_BITRATE_AUTO_MBPS &&
                hdr == StreamHdrPreference.AUTO &&
                pacing == StreamFramePacing.BALANCED &&
                codec == StreamCodecPreference.AUTO &&
                chroma == StreamChromaPreference.YUV_420 &&
                audioChannels == StreamAudioChannelsPreference.AUTO &&
                displayStrategy == StreamDisplayStrategyPreference.AUTO &&
                sessionMode == StreamSessionModePreference.AUTO &&
                soundStrategy == StreamSoundStrategyPreference.AUTO

    fun normalized(): StreamQuickSettings =
        copy(
            refreshRateHz = clampStreamRefreshHz(refreshRateHz),
            bitrateMbps = clampStreamBitrateMbps(bitrateMbps),
        )
}

/** Sparse per-PC, per-game, or live-session overrides. Any `null` knob inherits its parent tier. */
data class StreamSettingsOverride(
    val resolution: StreamResolutionPreset? = null,
    val refreshRateHz: Int? = null,
    val hdr: StreamHdrPreference? = null,
    val bitrateMbps: Int? = null,
    val pacing: StreamFramePacing? = null,
    val codec: StreamCodecPreference? = null,
    val chroma: StreamChromaPreference? = null,
    val audioChannels: StreamAudioChannelsPreference? = null,
    val displayStrategy: StreamDisplayStrategyPreference? = null,
    val sessionMode: StreamSessionModePreference? = null,
    val soundStrategy: StreamSoundStrategyPreference? = null,
) {
    val isEmpty: Boolean get() = overrideCount == 0

    val overrideCount: Int
        get() {
            var count = 0
            if (resolution != null) count++
            if (refreshRateHz != null) count++
            if (hdr != null) count++
            if (bitrateMbps != null) count++
            if (pacing != null) count++
            if (codec != null) count++
            if (chroma != null) count++
            if (audioChannels != null) count++
            if (displayStrategy != null) count++
            if (sessionMode != null) count++
            if (soundStrategy != null) count++
            return count
        }

    fun hasOverride(knob: StreamSettingKnob): Boolean =
        when (knob) {
            StreamSettingKnob.RESOLUTION -> resolution != null
            StreamSettingKnob.REFRESH_RATE -> refreshRateHz != null
            StreamSettingKnob.HDR -> hdr != null
            StreamSettingKnob.BITRATE -> bitrateMbps != null
            StreamSettingKnob.PACING -> pacing != null
            StreamSettingKnob.CODEC -> codec != null
            StreamSettingKnob.CHROMA -> chroma != null
            StreamSettingKnob.AUDIO_CHANNELS -> audioChannels != null
            StreamSettingKnob.DISPLAY_STRATEGY -> displayStrategy != null
            StreamSettingKnob.SESSION_MODE -> sessionMode != null
            StreamSettingKnob.SOUND_STRATEGY -> soundStrategy != null
        }

    fun clearing(knob: StreamSettingKnob): StreamSettingsOverride =
        when (knob) {
            StreamSettingKnob.RESOLUTION -> copy(resolution = null)
            StreamSettingKnob.REFRESH_RATE -> copy(refreshRateHz = null)
            StreamSettingKnob.HDR -> copy(hdr = null)
            StreamSettingKnob.BITRATE -> copy(bitrateMbps = null)
            StreamSettingKnob.PACING -> copy(pacing = null)
            StreamSettingKnob.CODEC -> copy(codec = null)
            StreamSettingKnob.CHROMA -> copy(chroma = null)
            StreamSettingKnob.AUDIO_CHANNELS -> copy(audioChannels = null)
            StreamSettingKnob.DISPLAY_STRATEGY -> copy(displayStrategy = null)
            StreamSettingKnob.SESSION_MODE -> copy(sessionMode = null)
            StreamSettingKnob.SOUND_STRATEGY -> copy(soundStrategy = null)
        }

    fun normalized(): StreamSettingsOverride =
        copy(
            refreshRateHz = refreshRateHz?.let(::clampStreamRefreshHz),
            bitrateMbps = bitrateMbps?.let(::clampStreamBitrateMbps),
        )

    fun mergedOver(base: StreamSettingsOverride): StreamSettingsOverride =
        StreamSettingsOverride(
            resolution = resolution ?: base.resolution,
            refreshRateHz = refreshRateHz ?: base.refreshRateHz,
            hdr = hdr ?: base.hdr,
            bitrateMbps = bitrateMbps ?: base.bitrateMbps,
            pacing = pacing ?: base.pacing,
            codec = codec ?: base.codec,
            chroma = chroma ?: base.chroma,
            audioChannels = audioChannels ?: base.audioChannels,
            displayStrategy = displayStrategy ?: base.displayStrategy,
            sessionMode = sessionMode ?: base.sessionMode,
            soundStrategy = soundStrategy ?: base.soundStrategy,
        )

    companion object {
        val EMPTY = StreamSettingsOverride()
    }
}

data class ResolvedStreamSources(
    val resolution: StreamSettingTier = StreamSettingTier.AUTO_DISPLAY,
    val refreshRateHz: StreamSettingTier = StreamSettingTier.AUTO_DISPLAY,
    val hdr: StreamSettingTier = StreamSettingTier.AUTO_DISPLAY,
    val bitrateMbps: StreamSettingTier = StreamSettingTier.AUTO_DISPLAY,
    val pacing: StreamSettingTier = StreamSettingTier.GLOBAL,
    val codec: StreamSettingTier = StreamSettingTier.AUTO_DISPLAY,
    val chroma: StreamSettingTier = StreamSettingTier.GLOBAL,
    val audioChannels: StreamSettingTier = StreamSettingTier.AUTO_DISPLAY,
    val displayStrategy: StreamSettingTier = StreamSettingTier.AUTO_DISPLAY,
    val sessionMode: StreamSettingTier = StreamSettingTier.AUTO_DISPLAY,
    val soundStrategy: StreamSettingTier = StreamSettingTier.AUTO_DISPLAY,
) {
    fun tierOf(knob: StreamSettingKnob): StreamSettingTier =
        when (knob) {
            StreamSettingKnob.RESOLUTION -> resolution
            StreamSettingKnob.REFRESH_RATE -> refreshRateHz
            StreamSettingKnob.HDR -> hdr
            StreamSettingKnob.BITRATE -> bitrateMbps
            StreamSettingKnob.PACING -> pacing
            StreamSettingKnob.CODEC -> codec
            StreamSettingKnob.CHROMA -> chroma
            StreamSettingKnob.AUDIO_CHANNELS -> audioChannels
            StreamSettingKnob.DISPLAY_STRATEGY -> displayStrategy
            StreamSettingKnob.SESSION_MODE -> sessionMode
            StreamSettingKnob.SOUND_STRATEGY -> soundStrategy
        }
}

data class ResolvedStreamSettings(
    val effective: StreamQuickSettings,
    val sources: ResolvedStreamSources,
    val targetWidth: Int,
    val targetHeight: Int,
    val targetRefreshHz: Int,
    val hdr10Enabled: Boolean,
    val bitrateKbps: Int,
    val resolvedAudioChannels: Int,
)

fun streamSoundStrategyPreferenceOf(wire: String?): StreamSoundStrategyPreference =
    when (wire) {
        StreamSoundStrategyPreference.VIRTUAL.wire, "virtual" -> StreamSoundStrategyPreference.VIRTUAL
        StreamSoundStrategyPreference.SHARED.wire, "shared" -> StreamSoundStrategyPreference.SHARED
        else -> StreamSoundStrategyPreference.AUTO
    }

fun resolveStreamSettings(
    global: StreamQuickSettings = StreamQuickSettings(),
    perPc: StreamSettingsOverride = StreamSettingsOverride.EMPTY,
    perGame: StreamSettingsOverride = StreamSettingsOverride.EMPTY,
    liveSession: StreamSettingsOverride = StreamSettingsOverride.EMPTY,
    displayWidth: Int = 1920,
    displayHeight: Int = 1080,
    displayRefreshHz: Int = 60,
    displayHdr10: Boolean = false,
    deviceAudioMaxChannels: Int = SOUND_CHANNELS,
): ResolvedStreamSettings {
    val (effective, sources) =
        mergeStreamSettingTiers(
            g = global.normalized(),
            pc = perPc.normalized(),
            game = perGame.normalized(),
            live = liveSession.normalized(),
        )
    return buildResolvedStreamSettings(
        effective = effective,
        sources = sources,
        displayWidth = displayWidth,
        displayHeight = displayHeight,
        displayRefreshHz = displayRefreshHz,
        displayHdr10 = displayHdr10,
        deviceAudioMaxChannels = deviceAudioMaxChannels,
    )
}

private fun mergeStreamSettingTiers(
    g: StreamQuickSettings,
    pc: StreamSettingsOverride,
    game: StreamSettingsOverride,
    live: StreamSettingsOverride,
): Pair<StreamQuickSettings, ResolvedStreamSources> {
    val (res, resTier) = pickKnob(g.resolution, pc.resolution, game.resolution, live.resolution, StreamResolutionPreset.AUTO)
    val (fps, fpsTier) = pickKnob(g.refreshRateHz, pc.refreshRateHz, game.refreshRateHz, live.refreshRateHz, STREAM_REFRESH_AUTO_HZ)
    val (hdr, hdrTier) = pickKnob(g.hdr, pc.hdr, game.hdr, live.hdr, StreamHdrPreference.AUTO)
    val (mbps, mbpsTier) = pickKnob(g.bitrateMbps, pc.bitrateMbps, game.bitrateMbps, live.bitrateMbps, STREAM_BITRATE_AUTO_MBPS)
    val (pacing, pacingTier) = pickKnob(g.pacing, pc.pacing, game.pacing, live.pacing, null)
    val (codec, codecTier) = pickKnob(g.codec, pc.codec, game.codec, live.codec, StreamCodecPreference.AUTO)
    val (chroma, chromaTier) = pickKnob(g.chroma, pc.chroma, game.chroma, live.chroma, null)
    val autoCh = StreamAudioChannelsPreference.AUTO
    val autoDisp = StreamDisplayStrategyPreference.AUTO
    val autoMode = StreamSessionModePreference.AUTO
    val autoSnd = StreamSoundStrategyPreference.AUTO
    val (audio, audioTier) = pickKnob(g.audioChannels, pc.audioChannels, game.audioChannels, live.audioChannels, autoCh)
    val (disp, dispTier) = pickKnob(g.displayStrategy, pc.displayStrategy, game.displayStrategy, live.displayStrategy, autoDisp)
    val (mode, modeTier) = pickKnob(g.sessionMode, pc.sessionMode, game.sessionMode, live.sessionMode, autoMode)
    val (snd, sndTier) = pickKnob(g.soundStrategy, pc.soundStrategy, game.soundStrategy, live.soundStrategy, autoSnd)
    val effective = StreamQuickSettings(res, fps, mbps, hdr, pacing, codec, chroma, audio, disp, mode, snd)
    val sources =
        ResolvedStreamSources(
            resTier,
            fpsTier,
            hdrTier,
            mbpsTier,
            pacingTier,
            codecTier,
            chromaTier,
            audioTier,
            dispTier,
            modeTier,
            sndTier,
        )
    return effective to sources
}

private fun buildResolvedStreamSettings(
    effective: StreamQuickSettings,
    sources: ResolvedStreamSources,
    displayWidth: Int,
    displayHeight: Int,
    displayRefreshHz: Int,
    displayHdr10: Boolean,
    deviceAudioMaxChannels: Int,
): ResolvedStreamSettings {
    val wideW = maxOf(displayWidth, displayHeight).coerceAtLeast(1)
    val wideH = minOf(displayWidth, displayHeight).coerceAtLeast(1)
    val hdr10 =
        when (effective.hdr) {
            StreamHdrPreference.ON -> true
            StreamHdrPreference.OFF -> false
            StreamHdrPreference.AUTO -> displayHdr10
        }
    return ResolvedStreamSettings(
        effective = effective,
        sources = sources,
        targetWidth = effective.resolution.width ?: wideW,
        targetHeight = effective.resolution.height ?: wideH,
        targetRefreshHz = if (effective.refreshRateHz > 0) effective.refreshRateHz else displayRefreshHz.coerceAtLeast(1),
        hdr10Enabled = hdr10,
        bitrateKbps = if (effective.bitrateMbps > 0) effective.bitrateMbps * 1000 else 0,
        resolvedAudioChannels = effective.audioChannels.channels ?: deviceAudioMaxChannels.coerceAtLeast(SOUND_CHANNELS),
    )
}

private fun <T> pickKnob(
    globalVal: T,
    perPcVal: T?,
    perGameVal: T?,
    liveVal: T?,
    autoSentinel: T?,
): Pair<T, StreamSettingTier> =
    when {
        liveVal != null -> liveVal to StreamSettingTier.LIVE_SESSION
        perGameVal != null -> perGameVal to StreamSettingTier.PER_GAME
        perPcVal != null -> perPcVal to StreamSettingTier.PER_PC
        autoSentinel != null && globalVal == autoSentinel -> globalVal to StreamSettingTier.AUTO_DISPLAY
        else -> globalVal to StreamSettingTier.GLOBAL
    }

/** Classifies which D-103/D-110 live reconfiguration path applies between [before] and [after]. */
fun classifyLiveReconfigurePath(
    before: StreamQuickSettings,
    after: StreamQuickSettings,
    isMoonlight: Boolean,
    liveAudioSwitchSupported: Boolean = false,
): LiveReconfigurePath {
    val a = before.normalized()
    val b = after.normalized()
    if (a == b) return LiveReconfigurePath.NONE
    val pacingOnly = a.copy(pacing = b.pacing, soundStrategy = b.soundStrategy) == b
    val fastPath1 = a.copy(bitrateMbps = b.bitrateMbps, pacing = b.pacing, soundStrategy = b.soundStrategy) == b
    val audioRequiresReconnect = a.audioChannels != b.audioChannels && !liveAudioSwitchSupported
    val fastPath3KnobsChanged = a.codec != b.codec || a.chroma != b.chroma || audioRequiresReconnect
    return when {
        isMoonlight && a.copy(soundStrategy = b.soundStrategy) == b -> LiveReconfigurePath.NONE
        isMoonlight && pacingOnly -> LiveReconfigurePath.FAST_PATH_1_ATOMIC
        isMoonlight -> LiveReconfigurePath.FAST_PATH_3_RECONNECT
        fastPath3KnobsChanged -> LiveReconfigurePath.FAST_PATH_3_RECONNECT
        fastPath1 -> LiveReconfigurePath.FAST_PATH_1_ATOMIC
        else -> LiveReconfigurePath.FAST_PATH_2_IN_PLACE
    }
}

/** Converts a concrete [StreamQuickSettings] diff against [parent] into a sparse [StreamSettingsOverride]. */
fun sparseOverrideFrom(
    desired: StreamQuickSettings,
    parent: StreamQuickSettings = StreamQuickSettings(),
): StreamSettingsOverride {
    val d = desired.normalized()
    val p = parent.normalized()
    return StreamSettingsOverride(
        resolution = d.resolution.takeIf { it != p.resolution },
        refreshRateHz = d.refreshRateHz.takeIf { it != p.refreshRateHz },
        hdr = d.hdr.takeIf { it != p.hdr },
        bitrateMbps = d.bitrateMbps.takeIf { it != p.bitrateMbps },
        pacing = d.pacing.takeIf { it != p.pacing },
        codec = d.codec.takeIf { it != p.codec },
        chroma = d.chroma.takeIf { it != p.chroma },
        audioChannels = d.audioChannels.takeIf { it != p.audioChannels },
        displayStrategy = d.displayStrategy.takeIf { it != p.displayStrategy },
        sessionMode = d.sessionMode.takeIf { it != p.sessionMode },
        soundStrategy = d.soundStrategy.takeIf { it != p.soundStrategy },
    )
}
