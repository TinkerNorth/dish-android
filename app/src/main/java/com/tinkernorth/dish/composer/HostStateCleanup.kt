// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.repository.AppArtRepository
import com.tinkernorth.dish.source.store.PerGameStreamSettingsStore
import com.tinkernorth.dish.source.store.PlayControlModeStore
import com.tinkernorth.dish.source.store.RememberedMacStore
import com.tinkernorth.dish.source.store.StreamQuickSettingsStore
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single owner of per-PC persisted cleanup invoked by [ConnectionCoordinator.forgetConnection].
 *
 * Ensures forgetting a Satellite or Moonlight host removes every host-scoped artifact across
 * SharedPreferences stores (remembered MAC/protocol, per-PC stream overrides, per-game stream
 * overrides, per-(PC, app) control modes) and disk artwork cache (`cache/app_art/`), while
 * leaving global preferences and sibling hosts untouched.
 */
@Singleton
class HostStateCleanup
    @Inject
    constructor(
        private val appArtRepository: AppArtRepository,
        private val rememberedMacStore: RememberedMacStore,
        private val streamQuickSettingsStore: StreamQuickSettingsStore,
        private val perGameStreamSettingsStore: PerGameStreamSettingsStore,
        private val playControlModeStore: PlayControlModeStore,
    ) {
        fun clearHost(hostId: String) {
            appArtRepository.evictHost(hostId)
            rememberedMacStore.clearHost(hostId)
            streamQuickSettingsStore.reset(hostId)
            perGameStreamSettingsStore.clearHost(hostId)
            playControlModeStore.clearHost(hostId)
        }
    }
