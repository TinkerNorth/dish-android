// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Pure stateless Compose host for the App Library place.
 * All library fetching, screens-state observation, and rotation-safe RTSP launches live in
 * [AppLibraryViewModel].
 */
@Composable
internal fun AppLibraryPlaceHost(
    connectionId: String,
    viewModel: AppLibraryViewModel,
    onIntent: (ShellIntent) -> Unit,
) {
    BackHandler(enabled = true) { onIntent(ShellIntent.CloseAppLibrary) }
    val context = LocalContext.current
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val streamDeps = LocalMainShellStreamDeps.current

    LaunchedEffect(connectionId, viewModel) {
        viewModel.openHost(connectionId)
    }
    LaunchedEffect(viewModel, streamDeps, onIntent) {
        viewModel.events.collect { event -> handleAppLibraryHostEvent(event, streamDeps, onIntent) }
    }

    val autoSummary = remember(context, ui.panel) { formatAutoDisplaySummary(context, ui.panel) }
    RichAppLibraryScreen(
        hostId = connectionId,
        pcName = ui.pcName,
        items = ui.items,
        isRefreshing = ui.isRefreshing,
        onRefresh = viewModel::refresh,
        onBack = { onIntent(ShellIntent.CloseAppLibrary) },
        onLaunchApp = viewModel::launchApp,
        onCloseApp = viewModel::closeApp,
        resolveGameEditorUi = { item -> viewModel.resolveGameEditorUi(item, autoSummary) },
        onGameOverrideChange = viewModel::updateGameOverride,
        onGameEffectiveChange = viewModel::updateGameEffective,
        onResetGameOverride = viewModel::resetGameOverride,
        viewerCount = ui.activeViewerCount,
    )
}

private fun handleAppLibraryHostEvent(
    event: AppLibraryEvent,
    streamDeps: MainShellStreamDeps?,
    onIntent: (ShellIntent) -> Unit,
) {
    when (event) {
        is AppLibraryEvent.HostArtReady -> streamDeps?.appArtLoader?.notifyHostReady(event.connectionId)
        is AppLibraryEvent.PlaySatelliteApp ->
            onIntent(ShellIntent.PcDetail(event.connectionId, PcDetailIntent.PlayApp(event.appId)))
        is AppLibraryEvent.OpenPlaySurface -> Unit
    }
}
