// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.clampStreamBitrateMbps
import com.tinkernorth.dish.core.model.clampStreamRefreshHz
import com.tinkernorth.dish.core.model.streamAudioChannelsPreferenceOf
import com.tinkernorth.dish.core.model.streamChromaPreferenceOf
import com.tinkernorth.dish.core.model.streamCodecPreferenceOf
import com.tinkernorth.dish.core.model.streamDisplayStrategyPreferenceOf
import com.tinkernorth.dish.core.model.streamFramePacingOf
import com.tinkernorth.dish.core.model.streamHdrPreferenceOf
import com.tinkernorth.dish.core.model.streamResolutionPresetOf
import com.tinkernorth.dish.core.model.streamSessionModePreferenceOf
import com.tinkernorth.dish.core.model.streamSoundStrategyPreferenceOf
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class PersistedStreamOverrideDto(
    val resolution: String? = null,
    val refreshRateHz: Int? = null,
    val hdr: String? = null,
    val bitrateMbps: Int? = null,
    val pacing: String? = null,
    val codec: String? = null,
    val chroma: String? = null,
    val audioChannels: String? = null,
    val displayStrategy: String? = null,
    val sessionMode: String? = null,
    val soundStrategy: String? = null,
)

internal val streamSettingsJson =
    Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

internal fun StreamSettingsOverride.toPersistedDto(): PersistedStreamOverrideDto {
    val n = normalized()
    return PersistedStreamOverrideDto(
        resolution = n.resolution?.wire,
        refreshRateHz = n.refreshRateHz,
        hdr = n.hdr?.wire,
        bitrateMbps = n.bitrateMbps,
        pacing = n.pacing?.wire,
        codec = n.codec?.wire,
        chroma = n.chroma?.wire,
        audioChannels = n.audioChannels?.wire,
        displayStrategy = n.displayStrategy?.wire,
        sessionMode = n.sessionMode?.wire,
        soundStrategy = n.soundStrategy?.wire,
    )
}

internal fun PersistedStreamOverrideDto.toStreamSettingsOverride(): StreamSettingsOverride =
    StreamSettingsOverride(
        resolution = resolution?.let(::streamResolutionPresetOf),
        refreshRateHz = refreshRateHz?.let(::clampStreamRefreshHz),
        hdr = hdr?.let(::streamHdrPreferenceOf),
        bitrateMbps = bitrateMbps?.let(::clampStreamBitrateMbps),
        pacing = pacing?.let(::streamFramePacingOf),
        codec = codec?.let(::streamCodecPreferenceOf),
        chroma = chroma?.let(::streamChromaPreferenceOf),
        audioChannels = audioChannels?.let(::streamAudioChannelsPreferenceOf),
        displayStrategy = displayStrategy?.let(::streamDisplayStrategyPreferenceOf),
        sessionMode = sessionMode?.let(::streamSessionModePreferenceOf),
        soundStrategy = soundStrategy?.let(::streamSoundStrategyPreferenceOf),
    )

internal fun StreamQuickSettings.toPersistedDto(): PersistedStreamOverrideDto {
    val n = normalized()
    return PersistedStreamOverrideDto(
        resolution = n.resolution.wire,
        refreshRateHz = n.refreshRateHz,
        hdr = n.hdr.wire,
        bitrateMbps = n.bitrateMbps,
        pacing = n.pacing.wire,
        codec = n.codec.wire,
        chroma = n.chroma.wire,
        audioChannels = n.audioChannels.wire,
        displayStrategy = n.displayStrategy.wire,
        sessionMode = n.sessionMode.wire,
        soundStrategy = n.soundStrategy.wire,
    )
}

internal fun PersistedStreamOverrideDto.toStreamQuickSettings(): StreamQuickSettings =
    StreamQuickSettings(
        resolution = streamResolutionPresetOf(resolution),
        refreshRateHz = clampStreamRefreshHz(refreshRateHz ?: 0),
        hdr = streamHdrPreferenceOf(hdr),
        bitrateMbps = clampStreamBitrateMbps(bitrateMbps ?: 0),
        pacing = streamFramePacingOf(pacing),
        codec = streamCodecPreferenceOf(codec),
        chroma = streamChromaPreferenceOf(chroma),
        audioChannels = streamAudioChannelsPreferenceOf(audioChannels),
        displayStrategy = streamDisplayStrategyPreferenceOf(displayStrategy),
        sessionMode = streamSessionModePreferenceOf(sessionMode),
        soundStrategy = streamSoundStrategyPreferenceOf(soundStrategy),
    )
