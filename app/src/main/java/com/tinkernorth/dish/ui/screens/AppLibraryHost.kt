// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.initialPlayLayerFor
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppArt
import com.tinkernorth.dish.core.model.ScreenAppArtSlot
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.sparseOverrideFrom
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.repository.RememberedScreenApp
import com.tinkernorth.dish.repository.RememberedScreenApps
import com.tinkernorth.dish.repository.toScreenApp
import com.tinkernorth.dish.source.screen.PanelFacts
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.store.PerGameSettingsKey
import com.tinkernorth.dish.ui.kit.toDishList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun MainShellController.openAppLibrary(connectionId: String) {
    dispatchBackStack(
        com.tinkernorth.dish.composer.ShellNavEvent
            .PushDetail(
                com.tinkernorth.dish.composer.ShellEntry
                    .AppLibrary(connectionId),
            ),
    )
    screenController?.refreshAsync(connectionId)
}

internal fun MainShellController.closeAppLibrary() {
    if (state.value.toShellNavState().topEntry is com.tinkernorth.dish.composer.ShellEntry.AppLibrary) {
        dispatchBackStack(com.tinkernorth.dish.composer.ShellNavEvent.PopDetail)
    } else {
        navViewModel.update { it.copy(selectedLibraryConnectionId = null) }
    }
}

@Composable
internal fun AppLibraryPlaceHost(
    connectionId: String,
    sources: MainShellComposeSources,
    onIntent: (ShellIntent) -> Unit,
) {
    BackHandler(enabled = true) { onIntent(ShellIntent.CloseAppLibrary) }
    val streamDeps = LocalMainShellStreamDeps.current ?: return
    val isMoonlight = connectionId.startsWith(MoonlightHost.ID_PREFIX)
    val panel by streamDeps.streamSettings.panelState.collectAsStateWithLifecycle()
    val perGameMap by streamDeps.streamSettings.perGameOverrides.collectAsStateWithLifecycle()
    val screenController = sources.controller.screenController
    val pcScreensFlow = remember(screenController) { screenController?.screens?.state }
    val rememberedFlow = remember(screenController) { screenController?.rememberedApps }
    val pcScreens = pcScreensFlow?.collectAsStateWithLifecycle()?.value.orEmpty()
    val rememberedApps = rememberedFlow?.collectAsStateWithLifecycle()?.value.orEmpty()

    var fetchedApps by remember(connectionId) { mutableStateOf<List<ScreenApp>>(emptyList()) }
    var isRefreshing by remember(connectionId) { mutableStateOf(false) }
    var refreshToken by remember(connectionId) { mutableIntStateOf(0) }

    LaunchedEffect(connectionId, refreshToken) {
        isRefreshing = true
        val fetched = fetchLibraryAppsForHost(connectionId, isMoonlight, sources, streamDeps)
        fetchedApps = fetched
        if (fetched.isNotEmpty()) {
            screenController?.rememberLibraryApps(connectionId, fetched)
            streamDeps.appArtLoader.notifyHostReady(connectionId)
        } else if (refreshToken > 0) {
            streamDeps.appArtLoader.notifyHostReady(connectionId)
        }
        isRefreshing = false
    }

    val mergedApps =
        remember(connectionId, isMoonlight, fetchedApps, pcScreens, rememberedApps) {
            mergeLibraryApps(connectionId, isMoonlight, fetchedApps, pcScreens, rememberedApps)
        }
    val items =
        remember(mergedApps, perGameMap, connectionId) {
            buildAppLibraryItems(mergedApps, perGameMap, connectionId).toDishList()
        }
    val snapshot = remember(mergedApps, panel, perGameMap) { AppLibraryHostSnapshot(mergedApps, panel, perGameMap) }
    AppLibraryPlaceHostContent(
        connectionId = connectionId,
        isMoonlight = isMoonlight,
        snapshot = snapshot,
        items = items,
        isRefreshing = isRefreshing,
        sources = sources,
        streamDeps = streamDeps,
        onRefresh = { refreshToken += 1 },
        onIntent = onIntent,
    )
}

@Immutable
private data class AppLibraryHostSnapshot(
    val mergedApps: List<ScreenApp>,
    val panel: PanelFacts,
    val perGameMap: Map<PerGameSettingsKey, StreamSettingsOverride>,
)

@Composable
private fun AppLibraryPlaceHostContent(
    connectionId: String,
    isMoonlight: Boolean,
    snapshot: AppLibraryHostSnapshot,
    items: com.tinkernorth.dish.ui.kit.DishList<AppLibraryItemUi>,
    isRefreshing: Boolean,
    sources: MainShellComposeSources,
    streamDeps: MainShellStreamDeps,
    onRefresh: () -> Unit,
    onIntent: (ShellIntent) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val connUi by sources.viewModels.connections.ui
        .collectAsStateWithLifecycle()
    val screensFlow =
        remember(sources) {
            sources.controller.screenController
                ?.screens
                ?.state
        }
    val pcScreens = screensFlow?.collectAsStateWithLifecycle()?.value.orEmpty()
    val hostFeatures by sources.hostFeatures.state.collectAsStateWithLifecycle()
    val moonlightFacts by streamDeps.moonlightHostFacts.state.collectAsStateWithLifecycle()
    val activeViewerCount =
        remember(pcScreens, connectionId) {
            val screen = pcScreens[connectionId]
            com.tinkernorth.dish.composer
                .effectiveActiveStreamCountFor(screen?.state, viewingHere = screen?.viewing?.picture != null)
                .coerceAtLeast(1)
        }
    val pcName =
        remember(connUi, connectionId, sources.controller) {
            sources.controller.deps.hub
                .summary(connectionId)
                ?.label
                ?: sources.controller.deps.moonlight
                    .rememberedHost(connectionId)
                    ?.name
                ?: connectionId
        }
    val capabilities =
        remember(connectionId, isMoonlight, snapshot.panel, hostFeatures, moonlightFacts, streamDeps) {
            val vendor =
                sources.controller.deps.moonlight
                    .rememberedHost(connectionId)
                    ?.vendor
            capabilitiesForHost(connectionId, isMoonlight, streamDeps, hostFeatures[connectionId], moonlightFacts[connectionId], vendor)
        }
    val autoSummary = remember(context, snapshot.panel) { formatAutoDisplaySummary(context, snapshot.panel) }
    RichAppLibraryScreen(
        hostId = connectionId,
        pcName = pcName,
        items = items,
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        onBack = { onIntent(ShellIntent.CloseAppLibrary) },
        onLaunchApp = { launchLibraryApp(connectionId, it, isMoonlight, snapshot, sources, streamDeps, scope, onIntent) },
        onCloseApp = { appId, force -> closeLibraryApp(connectionId, appId, force, isMoonlight, sources, scope) },
        resolveGameEditorUi = { buildGameEditorUi(connectionId, it, snapshot, autoSummary, capabilities, streamDeps) },
        onGameOverrideChange = { appId, ov -> streamDeps.streamSettings.perGameStore.update(connectionId, appId, ov) },
        onGameEffectiveChange = { appId, desired ->
            updateGameEffectiveOverride(connectionId, appId, desired, snapshot.panel, streamDeps)
        },
        onResetGameOverride = { streamDeps.streamSettings.perGameStore.reset(connectionId, it) },
        viewerCount = activeViewerCount,
    )
}

private suspend fun fetchLibraryAppsForHost(
    connectionId: String,
    isMoonlight: Boolean,
    sources: MainShellComposeSources,
    streamDeps: MainShellStreamDeps,
): List<ScreenApp> =
    if (isMoonlight) {
        val activeAppId =
            sources.controller.deps.moonlight
                .get(connectionId)
                ?.sessionAppId
        sources.controller.deps.moonlight.fetchAppList(connectionId).map { app ->
            ScreenApp(
                id = app.id,
                kind = ScreenAppKind.OTHER,
                name = app.title,
                running = activeAppId == app.id,
                hasArt = true,
                source = "moonlight",
                hdrSupported = app.hdrSupported,
                art = ScreenAppArt(cover = ScreenAppArtSlot(available = true, aspect = "2:3")),
            )
        }
    } else {
        when (val reply = streamDeps.satelliteScreenApi.library(connectionId)) {
            is ScreenAnswer.Ok -> reply.value.apps
            else -> emptyList()
        }
    }

private fun mergeLibraryApps(
    connectionId: String,
    isMoonlight: Boolean,
    fetchedApps: List<ScreenApp>,
    pcScreens: Map<String, PcScreen>,
    rememberedApps: Map<String, RememberedScreenApps>,
): List<ScreenApp> {
    val byId = LinkedHashMap<String, ScreenApp>()
    rememberedApps[connectionId]?.apps?.map(RememberedScreenApp::toScreenApp)?.forEach { byId[it.id] = it }
    if (!isMoonlight) {
        pcScreens[connectionId]?.state?.apps?.forEach { byId[it.id] = it }
    }
    for (app in fetchedApps) {
        if (app.hidden) {
            byId.remove(app.id)
        } else {
            val live = byId[app.id]
            byId[app.id] =
                if (live != null) {
                    app.copy(running = live.running || app.running, closing = live.closing || app.closing)
                } else {
                    app
                }
        }
    }
    return byId.values.filterNot { it.hidden }
}

private fun launchLibraryApp(
    connectionId: String,
    appId: String,
    isMoonlight: Boolean,
    snapshot: AppLibraryHostSnapshot,
    sources: MainShellComposeSources,
    streamDeps: MainShellStreamDeps,
    scope: CoroutineScope,
    onIntent: (ShellIntent) -> Unit,
) {
    if (!isMoonlight) {
        onIntent(ShellIntent.PcDetail(connectionId, PcDetailIntent.PlayApp(appId)))
        return
    }
    val appName =
        snapshot.mergedApps
            .firstOrNull { it.id == appId }
            ?.name
            .orEmpty()
    val resolved = streamDeps.streamSettings.resolve(hostId = connectionId, appId = appId, panel = snapshot.panel)
    scope.launch {
        val ok =
            sources.controller.deps.moonlight.playAppStream(
                hostId = connectionId,
                appId = appId,
                appName = appName,
                resolved = resolved,
                device = streamDeps.viewerDeviceSource,
            )
        if (ok) {
            val layer =
                if (sources.controller.deps.isTelevision) {
                    PlayLayer.NONE
                } else {
                    initialPlayLayerFor(
                        connectionId,
                        sources.controller.deps.hub.bindings.value,
                    )
                }
            sources.controller.deps.nav
                .toPlaySurface(connectionId = connectionId, initialLayer = layer)
        }
    }
}

private fun closeLibraryApp(
    connectionId: String,
    appId: String,
    force: Boolean,
    isMoonlight: Boolean,
    sources: MainShellComposeSources,
    scope: CoroutineScope,
) {
    if (isMoonlight) {
        sources.controller.deps.moonlight
            .rememberedHost(connectionId)
            ?.let(sources.controller.deps.moonlight::quitHostApp)
    } else {
        scope.launch { sources.controller.screenController?.closeApp(connectionId, appId, force = force) }
    }
}

private fun buildGameEditorUi(
    connectionId: String,
    item: AppLibraryItemUi,
    snapshot: AppLibraryHostSnapshot,
    autoSummary: String,
    capabilities: StreamCapabilitiesUi,
    streamDeps: MainShellStreamDeps,
): StreamSettingsEditorUi {
    val resolved = streamDeps.streamSettings.resolve(hostId = connectionId, appId = item.id, panel = snapshot.panel)
    val sparse = snapshot.perGameMap[PerGameSettingsKey(connectionId, item.id)] ?: StreamSettingsOverride.EMPTY
    return StreamSettingsEditorUi(
        effective = resolved.effective,
        sparseOverride = sparse,
        autoDisplaySummary = autoSummary,
        capabilities = capabilities,
        showResetAll = !sparse.isEmpty,
        resolvedWidth = resolved.targetWidth,
        resolvedHeight = resolved.targetHeight,
        resolvedRefreshHz = resolved.targetRefreshHz,
    )
}

private fun updateGameEffectiveOverride(
    connectionId: String,
    appId: String,
    desired: StreamQuickSettings,
    panel: PanelFacts,
    streamDeps: MainShellStreamDeps,
) {
    val parent = streamDeps.streamSettings.resolve(hostId = connectionId, appId = null, panel = panel).effective
    val sparse = sparseOverrideFrom(desired = desired, parent = parent)
    streamDeps.streamSettings.perGameStore.update(connectionId, appId, sparse)
}
