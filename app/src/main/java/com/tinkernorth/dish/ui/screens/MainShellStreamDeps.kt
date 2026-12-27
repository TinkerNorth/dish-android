// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import com.tinkernorth.dish.source.connection.SatelliteScreenApi
import com.tinkernorth.dish.source.screen.ViewerDeviceSource
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import com.tinkernorth.dish.source.store.StreamSettingsRepository
import com.tinkernorth.dish.source.system.HandheldFormFactor
import com.tinkernorth.dish.ui.common.AppArtLoader

/** Stable bundle of D-103/D-104 stream settings, artwork cache, and form-factor services for the shell. */
@Stable
internal class MainShellStreamDeps(
    val streamSettings: StreamSettingsRepository,
    val viewerDeviceSource: ViewerDeviceSource,
    val appArtLoader: AppArtLoader,
    val satelliteScreenApi: SatelliteScreenApi,
    val moonlightHostFacts: MoonlightHostFactsStore,
    val handheldFormFactor: HandheldFormFactor,
)

internal val LocalMainShellStreamDeps = compositionLocalOf<MainShellStreamDeps?> { null }
