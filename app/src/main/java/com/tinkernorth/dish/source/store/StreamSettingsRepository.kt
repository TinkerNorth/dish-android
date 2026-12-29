// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.core.model.AudioStreamOverride
import com.tinkernorth.dish.core.model.DecoderFacts
import com.tinkernorth.dish.core.model.PanelFacts
import com.tinkernorth.dish.core.model.PerGameSettingsKey
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.VideoStreamOverride
import com.tinkernorth.dish.core.model.resolveStreamSettings
import com.tinkernorth.dish.core.model.sparseOverrideFrom
import com.tinkernorth.dish.core.model.toAudioOverride
import com.tinkernorth.dish.core.model.toVideoOverride
import com.tinkernorth.dish.core.model.withAudioOverride
import com.tinkernorth.dish.core.model.withVideoOverride
import com.tinkernorth.dish.source.screen.AudioOutputDeviceFacts
import com.tinkernorth.dish.source.screen.ViewerDeviceSource
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Unified 3-tier stream settings resolver and persistence facade (`Global -> Per-PC -> Per-Game ->
 * Live Session`, D-103) backed by live native display probing ([ViewerDeviceSource]).
 */
@Singleton
class StreamSettingsRepository
    @Inject
    constructor(
        val globalStore: GlobalStreamSettingsStore,
        val perPcStore: StreamQuickSettingsStore,
        val perGameStore: PerGameStreamSettingsStore,
        private val deviceSource: ViewerDeviceSource,
    ) {
        val globalState: StateFlow<StreamQuickSettings> get() = globalStore.state
        val perPcOverrides: StateFlow<Map<String, StreamSettingsOverride>> get() = perPcStore.overrides
        val perGameOverrides: StateFlow<Map<PerGameSettingsKey, StreamSettingsOverride>> get() = perGameStore.state
        val panelState: StateFlow<PanelFacts> get() = deviceSource.panelState
        val audioOutputState: StateFlow<AudioOutputDeviceFacts> get() = deviceSource.audioOutputState

        fun currentPanel(): PanelFacts = deviceSource.panel()

        fun currentDecoders(panel: PanelFacts = deviceSource.panelState.value): List<DecoderFacts> = deviceSource.decoders(panel)

        fun resolve(
            hostId: String?,
            appId: String? = null,
            liveSession: StreamSettingsOverride = StreamSettingsOverride.EMPTY,
            panel: PanelFacts = deviceSource.panelState.value,
        ): ResolvedStreamSettings {
            val global = globalStore.state.value
            val perPc = hostId?.let(perPcStore::overrideForHost) ?: StreamSettingsOverride.EMPTY
            val perGame =
                if (hostId != null && !appId.isNullOrBlank()) {
                    perGameStore.overrideFor(hostId, appId)
                } else {
                    StreamSettingsOverride.EMPTY
                }
            return resolveStreamSettings(
                global = global,
                perPc = perPc,
                perGame = perGame,
                liveSession = liveSession,
                displayWidth = panel.width,
                displayHeight = panel.height,
                displayRefreshHz = panel.refreshHz,
                displayHdr10 = panel.hdr10,
                deviceAudioMaxChannels = deviceSource.audioMaxChannels(),
            )
        }

        /**
         * Promotes only the explicitly edited [liveOverride] into Tier 3 Per-Game sparse overrides,
         * merged over any existing Per-Game sparse override and re-sparsified against Tier 1+2.
         */
        fun saveLiveForGame(
            hostId: String,
            appId: String,
            liveOverride: StreamSettingsOverride,
        ) {
            val existingPerGame = perGameStore.overrideFor(hostId, appId)
            val merged = liveOverride.normalized().mergedOver(existingPerGame)
            val parent = resolve(hostId = hostId, appId = null).effective
            val effective = resolveStreamSettings(global = parent, perGame = merged).effective
            val sparse = sparseOverrideFrom(desired = effective, parent = parent)
            perGameStore.update(hostId, appId, sparse)
        }

        /**
         * Promotes only the explicitly edited [liveOverride] into Tier 2 Per-PC sparse overrides,
         * merged over any existing Per-PC sparse override and re-sparsified against Tier 1 Global.
         * Active Per-Game overrides are never flattened into the Per-PC store.
         */
        fun saveLiveForPc(
            hostId: String,
            liveOverride: StreamSettingsOverride,
        ) {
            val existingPerPc = perPcStore.overrideForHost(hostId)
            val merged = liveOverride.normalized().mergedOver(existingPerPc)
            val global = globalStore.state.value
            val effective = resolveStreamSettings(global = global, perPc = merged).effective
            val sparse = sparseOverrideFrom(desired = effective, parent = global)
            perPcStore.updateOverride(hostId, sparse)
        }

        /** Saves strictly Video knobs into Per-Game overrides without touching Audio overrides (D-110). */
        fun saveLiveVideoForGame(
            hostId: String,
            appId: String,
            videoOverride: VideoStreamOverride,
        ) {
            val existingPerGame = perGameStore.overrideFor(hostId, appId)
            val mergedVideo = videoOverride.normalized().mergedOver(existingPerGame.toVideoOverride())
            val parent = resolve(hostId = hostId, appId = null).effective
            val merged = existingPerGame.withVideoOverride(mergedVideo)
            val effective = resolveStreamSettings(global = parent, perGame = merged).effective
            val sparseVideo = sparseOverrideFrom(desired = effective, parent = parent).toVideoOverride()
            perGameStore.update(hostId, appId, existingPerGame.withVideoOverride(sparseVideo))
        }

        /** Saves strictly Video knobs into Per-PC overrides without touching Audio overrides (D-110). */
        fun saveLiveVideoForPc(
            hostId: String,
            videoOverride: VideoStreamOverride,
        ) {
            val existingPerPc = perPcStore.overrideForHost(hostId)
            val mergedVideo = videoOverride.normalized().mergedOver(existingPerPc.toVideoOverride())
            val global = globalStore.state.value
            val merged = existingPerPc.withVideoOverride(mergedVideo)
            val effective = resolveStreamSettings(global = global, perPc = merged).effective
            val sparseVideo = sparseOverrideFrom(desired = effective, parent = global).toVideoOverride()
            perPcStore.updateOverride(hostId, existingPerPc.withVideoOverride(sparseVideo))
        }

        /** Saves strictly Audio knobs into Per-Game overrides without touching Video overrides (D-110). */
        fun saveLiveAudioForGame(
            hostId: String,
            appId: String,
            audioOverride: AudioStreamOverride,
        ) {
            val existingPerGame = perGameStore.overrideFor(hostId, appId)
            val mergedAudio = audioOverride.mergedOver(existingPerGame.toAudioOverride())
            val parent = resolve(hostId = hostId, appId = null).effective
            val merged = existingPerGame.withAudioOverride(mergedAudio)
            val effective = resolveStreamSettings(global = parent, perGame = merged).effective
            val sparseAudio = sparseOverrideFrom(desired = effective, parent = parent).toAudioOverride()
            perGameStore.update(hostId, appId, existingPerGame.withAudioOverride(sparseAudio))
        }

        /** Saves strictly Audio knobs into Per-PC overrides without touching Video overrides (D-110). */
        fun saveLiveAudioForPc(
            hostId: String,
            audioOverride: AudioStreamOverride,
        ) {
            val existingPerPc = perPcStore.overrideForHost(hostId)
            val mergedAudio = audioOverride.mergedOver(existingPerPc.toAudioOverride())
            val global = globalStore.state.value
            val merged = existingPerPc.withAudioOverride(mergedAudio)
            val effective = resolveStreamSettings(global = global, perPc = merged).effective
            val sparseAudio = sparseOverrideFrom(desired = effective, parent = global).toAudioOverride()
            perPcStore.updateOverride(hostId, existingPerPc.withAudioOverride(sparseAudio))
        }
    }
