// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.ImageBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.ui.common.rememberAppArtImage
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.SatelliteRow

@Composable
internal fun rememberHomeTileArtBitmap(
    hostId: String,
    appId: String,
    variant: String,
    etag: String?,
): ImageBitmap? =
    rememberAppArtImage(
        hostId = hostId,
        appId = appId,
        variant = variant,
        expectedEtag = etag,
    ).value

@Composable
internal fun ArtReadinessWatcherLeaf(
    sources: MainShellComposeSources,
    streamDeps: MainShellStreamDeps,
) {
    val connUi by sources.viewModels.connections.ui
        .collectAsStateWithLifecycle()
    val screenController = sources.screenServices?.screenController
    val pcScreensFlow = remember(screenController) { screenController?.screens?.state }
    val pcScreens = pcScreensFlow?.collectAsStateWithLifecycle()?.value.orEmpty()
    val readyTokens =
        remember(connUi.satelliteRows, connUi.moonlightRows, pcScreens) {
            buildMap {
                for (row in connUi.satelliteRows.filterIsInstance<SatelliteRow.Known>()) {
                    if (row.summary.live == LinkState.Connected) {
                        val epoch = pcScreens[row.summary.id]?.state?.epoch ?: 0L
                        put(row.summary.id, epoch)
                    }
                }
                for (row in connUi.moonlightRows.filterIsInstance<MoonlightRow.Known>()) {
                    if (row.summary.live == LinkState.Connected || row.summary.live == LinkState.Ready) {
                        put(row.summary.id, 1L)
                    }
                }
            }
        }
    val previousTokens = remember { mutableMapOf<String, Long>() }
    LaunchedEffect(readyTokens) {
        for ((hostId, token) in readyTokens) {
            if (previousTokens[hostId] != token) {
                previousTokens[hostId] = token
                streamDeps.appArtLoader.notifyHostReady(hostId)
            }
        }
    }
}
