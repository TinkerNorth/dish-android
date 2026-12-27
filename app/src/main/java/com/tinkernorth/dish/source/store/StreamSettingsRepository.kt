// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.resolveStreamSettings
import com.tinkernorth.dish.core.model.sparseOverrideFrom
import com.tinkernorth.dish.source.screen.PanelFacts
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

        fun currentPanel(): PanelFacts = deviceSource.panel()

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

        /** Promotes live-session settings into Tier 3 Per-Game sparse overrides relative to Tier 1+2. */
        fun saveLiveForGame(
            hostId: String,
            appId: String,
            liveEffective: StreamQuickSettings,
        ) {
            val parent = resolve(hostId = hostId, appId = null).effective
            val sparse = sparseOverrideFrom(desired = liveEffective, parent = parent)
            perGameStore.update(hostId, appId, sparse)
        }

        /** Promotes live-session settings into Tier 2 Per-PC sparse overrides relative to Tier 1 Global. */
        fun saveLiveForPc(
            hostId: String,
            liveEffective: StreamQuickSettings,
        ) {
            val global = globalStore.state.value
            val sparse = sparseOverrideFrom(desired = liveEffective, parent = global)
            perPcStore.updateOverride(hostId, sparse)
        }
    }
