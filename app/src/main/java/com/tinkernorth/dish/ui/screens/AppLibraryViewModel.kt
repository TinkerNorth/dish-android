// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.effectiveActiveStreamCountFor
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.MoonlightHostFacts
import com.tinkernorth.dish.core.model.PanelFacts
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.PerGameSettingsKey
import com.tinkernorth.dish.core.model.RememberedScreenApp
import com.tinkernorth.dish.core.model.RememberedScreenApps
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.sparseOverrideFrom
import com.tinkernorth.dish.core.model.toScreenApp
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.system.TvFormFactor
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.MainShellStreamSources
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@Immutable
internal data class AppLibraryUiState(
    val connectionId: String = "",
    val pcName: String = "",
    val isMoonlight: Boolean = false,
    val items: DishList<AppLibraryItemUi> = emptyDishList(),
    val isRefreshing: Boolean = false,
    val activeViewerCount: Int = 1,
    val panel: PanelFacts = PanelFacts(width = 1920, height = 1080, refreshHz = 60, hdr10 = false),
    val capabilities: StreamCapabilitiesUi = StreamCapabilitiesUi(),
)

@Immutable
internal sealed interface AppLibraryEvent {
    data class HostArtReady(
        val connectionId: String,
    ) : AppLibraryEvent

    data class PlaySatelliteApp(
        val connectionId: String,
        val appId: String,
    ) : AppLibraryEvent
}

@Immutable
internal sealed interface AppLibraryNavigationEvent {
    data class OpenPlaySurface(
        val connectionId: String,
        val initialLayer: PlayLayer,
    ) : AppLibraryNavigationEvent
}

@Immutable
private data class AppLibraryHostInputs(
    val hostId: String,
    val fetched: List<ScreenApp>,
    val refreshing: Boolean,
)

@Immutable
private data class AppLibrarySourceSlice(
    val screens: Map<String, PcScreen>,
    val remembered: Map<String, RememberedScreenApps>,
    val hostFeatures: Map<String, HostFeatureSet>,
    val moonlightFacts: Map<String, MoonlightHostFacts>,
    val panel: PanelFacts,
    val perGame: Map<PerGameSettingsKey, StreamSettingsOverride>,
)

/**
 * ViewModel owning App Library state, single `screens.state` collection, and rotation-safe
 * app fetch/launch/close coroutines on [viewModelScope] so device rotation never aborts RTSP.
 */
@HiltViewModel
class AppLibraryViewModel internal constructor(
    private val gateway: AppLibraryGateway,
) : ViewModel() {
    @Inject
    constructor(
        screenController: ScreenController,
        moonlight: MoonlightConnectionManager,
        hub: ConnectionCoordinator,
        hostFeaturesStore: SatelliteHostFeaturesStore,
        streamSources: MainShellStreamSources,
        tvFormFactor: TvFormFactor,
    ) : this(
        DefaultAppLibraryGateway(
            screenController = screenController,
            moonlight = moonlight,
            hub = hub,
            hostFeaturesStore = hostFeaturesStore,
            streamSources = streamSources,
            tvFormFactor = tvFormFactor,
        ),
    )

    private val activeHostFlow = MutableStateFlow("")
    private val fetchedAppsFlow = MutableStateFlow<List<ScreenApp>>(emptyList())
    private val refreshingFlow = MutableStateFlow(false)
    private var fetchJob: Job? = null

    private val eventsChannel = Channel<AppLibraryEvent>(Channel.BUFFERED)
    internal val events: Flow<AppLibraryEvent> = eventsChannel.receiveAsFlow()

    private val navigationEventsChannel = Channel<AppLibraryNavigationEvent>(Channel.BUFFERED)
    internal val navigationEvents: Flow<AppLibraryNavigationEvent> = navigationEventsChannel.receiveAsFlow()

    private val hostInputs =
        combine(activeHostFlow, fetchedAppsFlow, refreshingFlow, ::AppLibraryHostInputs)

    private val sourceSlice =
        combine(
            combine(
                gateway.streams.screens,
                gateway.streams.rememberedApps,
                gateway.streams.hostFeatures,
                ::Triple,
            ),
            combine(
                gateway.streams.moonlightFacts,
                gateway.streams.panelState,
                gateway.streams.perGameOverrides,
                ::Triple,
            ),
        ) { left, right ->
            AppLibrarySourceSlice(
                screens = left.first,
                remembered = left.second,
                hostFeatures = left.third,
                moonlightFacts = right.first,
                panel = right.second,
                perGame = right.third,
            )
        }

    internal val state: StateFlow<AppLibraryUiState> =
        combine(hostInputs, sourceSlice, ::buildUiState)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), AppLibraryUiState())

    fun openHost(connectionId: String) {
        if (activeHostFlow.value == connectionId && (fetchedAppsFlow.value.isNotEmpty() || refreshingFlow.value)) {
            return
        }
        activeHostFlow.value = connectionId
        fetchedAppsFlow.value = emptyList()
        fetchForHost(connectionId, notifyEvenIfEmpty = false)
    }

    fun refresh() {
        val hostId = activeHostFlow.value
        if (hostId.isBlank()) return
        fetchForHost(hostId, notifyEvenIfEmpty = true)
    }

    fun launchApp(appId: String) {
        val connectionId = activeHostFlow.value
        if (connectionId.isBlank()) return
        val isMoonlight = connectionId.startsWith(MoonlightHost.ID_PREFIX)
        if (!isMoonlight) {
            emitHostEvent(AppLibraryEvent.PlaySatelliteApp(connectionId, appId))
            return
        }
        val appName =
            state.value.items
                .firstOrNull { it.id == appId }
                ?.name
                ?: fetchedAppsFlow.value
                    .firstOrNull { it.id == appId }
                    ?.name
                    .orEmpty()
        launchHomeMoonlightApp(connectionId = connectionId, appId = appId, appName = appName)
    }

    fun launchHomeMoonlightApp(
        connectionId: String,
        appId: String,
        appName: String,
    ) {
        if (connectionId.isBlank()) return
        val panel = gateway.streams.panelState.value
        val resolved = gateway.resolveSettings(hostId = connectionId, appId = appId, panel = panel)
        viewModelScope.launch {
            val layer = gateway.launchMoonlightApp(connectionId, appId, appName, resolved)
            if (layer != null) {
                val sent = navigationEventsChannel.trySend(AppLibraryNavigationEvent.OpenPlaySurface(connectionId, layer))
                if (sent.isSuccess) Unit
            }
        }
    }

    fun closeApp(
        appId: String,
        force: Boolean,
    ) {
        val connectionId = activeHostFlow.value
        if (connectionId.isBlank()) return
        val isMoonlight = connectionId.startsWith(MoonlightHost.ID_PREFIX)
        viewModelScope.launch {
            gateway.closeApp(connectionId, appId, force = force, isMoonlight = isMoonlight)
        }
    }

    internal fun resolveGameEditorUi(
        item: AppLibraryItemUi,
        autoSummary: String,
    ): StreamSettingsEditorUi {
        val current = state.value
        val connectionId = current.connectionId
        val resolved = gateway.resolveSettings(hostId = connectionId, appId = item.id, panel = current.panel)
        val sparse =
            gateway.streams.perGameOverrides.value[PerGameSettingsKey(connectionId, item.id)]
                ?: StreamSettingsOverride.EMPTY
        return StreamSettingsEditorUi(
            effective = resolved.effective,
            sparseOverride = sparse,
            autoDisplaySummary = autoSummary,
            capabilities = current.capabilities,
            showResetAll = !sparse.isEmpty,
            resolvedWidth = resolved.targetWidth,
            resolvedHeight = resolved.targetHeight,
            resolvedRefreshHz = resolved.targetRefreshHz,
        )
    }

    fun updateGameOverride(
        appId: String,
        override: StreamSettingsOverride,
    ) {
        val connectionId = activeHostFlow.value
        if (connectionId.isBlank()) return
        gateway.updatePerGameOverride(connectionId, appId, override)
    }

    fun updateGameEffective(
        appId: String,
        desired: StreamQuickSettings,
    ) {
        val connectionId = activeHostFlow.value
        if (connectionId.isBlank()) return
        val panel = gateway.streams.panelState.value
        val parent = gateway.resolveSettings(hostId = connectionId, appId = null, panel = panel).effective
        val sparse = sparseOverrideFrom(desired = desired, parent = parent)
        gateway.updatePerGameOverride(connectionId, appId, sparse)
    }

    fun resetGameOverride(appId: String) {
        val connectionId = activeHostFlow.value
        if (connectionId.isBlank()) return
        gateway.resetPerGameOverride(connectionId, appId)
    }

    private fun fetchForHost(
        connectionId: String,
        notifyEvenIfEmpty: Boolean,
    ) {
        fetchJob?.cancel()
        val isMoonlight = connectionId.startsWith(MoonlightHost.ID_PREFIX)
        fetchJob =
            viewModelScope.launch {
                refreshingFlow.value = true
                try {
                    val fetched = gateway.fetchApps(connectionId, isMoonlight)
                    if (activeHostFlow.value != connectionId) return@launch
                    fetchedAppsFlow.value = fetched
                    if (fetched.isNotEmpty()) {
                        gateway.rememberLibraryApps(connectionId, fetched)
                        emitHostEvent(AppLibraryEvent.HostArtReady(connectionId))
                    } else if (notifyEvenIfEmpty) {
                        emitHostEvent(AppLibraryEvent.HostArtReady(connectionId))
                    }
                } finally {
                    if (activeHostFlow.value == connectionId) {
                        refreshingFlow.value = false
                    }
                }
            }
    }

    private fun buildUiState(
        inputs: AppLibraryHostInputs,
        slice: AppLibrarySourceSlice,
    ): AppLibraryUiState {
        val connectionId = inputs.hostId
        if (connectionId.isBlank()) return AppLibraryUiState(panel = slice.panel)
        val isMoonlight = connectionId.startsWith(MoonlightHost.ID_PREFIX)
        val merged = mergeLibraryApps(connectionId, isMoonlight, inputs.fetched, slice.screens, slice.remembered)
        val items = buildAppLibraryItems(merged, slice.perGame, connectionId).toDishList()
        val screen = slice.screens[connectionId]
        val viewerCount =
            effectiveActiveStreamCountFor(screen?.state, viewingHere = screen?.viewing?.picture != null)
                .coerceAtLeast(1)
        val capabilities =
            gateway.capabilitiesFor(
                connectionId = connectionId,
                isMoonlight = isMoonlight,
                hostFeatures = slice.hostFeatures[connectionId],
                moonlightInfo = slice.moonlightFacts[connectionId],
            )
        return AppLibraryUiState(
            connectionId = connectionId,
            pcName = gateway.pcNameFor(connectionId),
            isMoonlight = isMoonlight,
            items = items,
            isRefreshing = inputs.refreshing,
            activeViewerCount = viewerCount,
            panel = slice.panel,
            capabilities = capabilities,
        )
    }

    private fun emitHostEvent(event: AppLibraryEvent) {
        val sent = eventsChannel.trySend(event)
        if (sent.isSuccess) Unit
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}

internal fun mergeLibraryApps(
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
