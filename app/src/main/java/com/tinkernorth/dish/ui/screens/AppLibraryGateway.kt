// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Stable
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.initialPlayLayerFor
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.MoonlightHostFacts
import com.tinkernorth.dish.core.model.PanelFacts
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.PerGameSettingsKey
import com.tinkernorth.dish.core.model.RememberedScreenApps
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppArt
import com.tinkernorth.dish.core.model.ScreenAppArtSlot
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.core.net.moonlight.MoonlightVendor
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.rememberLibraryApps
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.system.TvFormFactor
import com.tinkernorth.dish.ui.main.MainShellStreamSources
import kotlinx.coroutines.flow.StateFlow

/** Reactive state flows exposed by [AppLibraryGateway] to [AppLibraryViewModel]. */
@Stable
internal interface AppLibraryDataStreams {
    val screens: StateFlow<Map<String, PcScreen>>
    val rememberedApps: StateFlow<Map<String, RememberedScreenApps>>
    val hostFeatures: StateFlow<Map<String, HostFeatureSet>>
    val moonlightFacts: StateFlow<Map<String, MoonlightHostFacts>>
    val panelState: StateFlow<PanelFacts>
    val perGameOverrides: StateFlow<Map<PerGameSettingsKey, StreamSettingsOverride>>
}

/** Narrow gateway backing [AppLibraryViewModel] so all library I/O stays rotation-safe and JVM-testable. */
@Stable
internal interface AppLibraryGateway {
    val streams: AppLibraryDataStreams

    suspend fun fetchApps(
        connectionId: String,
        isMoonlight: Boolean,
    ): List<ScreenApp>

    fun rememberLibraryApps(
        connectionId: String,
        apps: List<ScreenApp>,
    )

    fun pcNameFor(connectionId: String): String

    fun capabilitiesFor(
        connectionId: String,
        isMoonlight: Boolean,
        hostFeatures: HostFeatureSet?,
        moonlightInfo: MoonlightHostFacts?,
    ): StreamCapabilitiesUi

    fun resolveSettings(
        hostId: String,
        appId: String?,
        panel: PanelFacts,
    ): ResolvedStreamSettings

    fun updatePerGameOverride(
        hostId: String,
        appId: String,
        override: StreamSettingsOverride,
    )

    fun resetPerGameOverride(
        hostId: String,
        appId: String,
    )

    suspend fun launchMoonlightApp(
        hostId: String,
        appId: String,
        appName: String,
        resolved: ResolvedStreamSettings,
    ): PlayLayer?

    suspend fun closeApp(
        connectionId: String,
        appId: String,
        force: Boolean,
        isMoonlight: Boolean,
    )
}

@Stable
internal class DefaultAppLibraryDataStreams(
    screenController: ScreenController,
    hostFeaturesStore: SatelliteHostFeaturesStore,
    streamSources: MainShellStreamSources,
) : AppLibraryDataStreams {
    override val screens: StateFlow<Map<String, PcScreen>> = screenController.screens.state
    override val rememberedApps: StateFlow<Map<String, RememberedScreenApps>> = screenController.rememberedApps
    override val hostFeatures: StateFlow<Map<String, HostFeatureSet>> = hostFeaturesStore.state
    override val moonlightFacts: StateFlow<Map<String, MoonlightHostFacts>> = streamSources.moonlightHostFacts.state
    override val panelState: StateFlow<PanelFacts> = streamSources.streamSettings.panelState
    override val perGameOverrides: StateFlow<Map<PerGameSettingsKey, StreamSettingsOverride>> =
        streamSources.streamSettings.perGameOverrides
}

@Stable
internal class DefaultAppLibraryGateway(
    private val screenController: ScreenController,
    private val moonlight: MoonlightConnectionManager,
    private val hub: ConnectionCoordinator,
    private val hostFeaturesStore: SatelliteHostFeaturesStore,
    private val streamSources: MainShellStreamSources,
    private val tvFormFactor: TvFormFactor,
) : AppLibraryGateway {
    override val streams: AppLibraryDataStreams =
        DefaultAppLibraryDataStreams(screenController, hostFeaturesStore, streamSources)

    override suspend fun fetchApps(
        connectionId: String,
        isMoonlight: Boolean,
    ): List<ScreenApp> =
        if (isMoonlight) {
            val activeAppId = moonlight.get(connectionId)?.sessionAppId
            moonlight.fetchAppList(connectionId).map { app ->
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
            when (val reply = streamSources.satelliteScreenApi.library(connectionId)) {
                is ScreenAnswer.Ok -> reply.value.apps
                else -> emptyList()
            }
        }

    override fun rememberLibraryApps(
        connectionId: String,
        apps: List<ScreenApp>,
    ) = screenController.rememberLibraryApps(connectionId, apps)

    override fun pcNameFor(connectionId: String): String =
        hub.summary(connectionId)?.label
            ?: moonlight.rememberedHost(connectionId)?.name
            ?: connectionId

    override fun capabilitiesFor(
        connectionId: String,
        isMoonlight: Boolean,
        hostFeatures: HostFeatureSet?,
        moonlightInfo: MoonlightHostFacts?,
    ): StreamCapabilitiesUi {
        val panel = streamSources.viewerDeviceSource.panel()
        val decoders = streamSources.viewerDeviceSource.decoders(panel)
        val vendor: MoonlightVendor? = moonlight.rememberedHost(connectionId)?.vendor
        return if (isMoonlight) {
            moonlightStreamCapabilities(panel, decoders, moonlightInfo, vendor)
        } else {
            satelliteStreamCapabilities(panel, decoders, hostFeatures, hasConnection = connectionId.isNotBlank())
        }
    }

    override fun resolveSettings(
        hostId: String,
        appId: String?,
        panel: PanelFacts,
    ): ResolvedStreamSettings = streamSources.streamSettings.resolve(hostId = hostId, appId = appId, panel = panel)

    override fun updatePerGameOverride(
        hostId: String,
        appId: String,
        override: StreamSettingsOverride,
    ) = streamSources.streamSettings.perGameStore.update(hostId, appId, override)

    override fun resetPerGameOverride(
        hostId: String,
        appId: String,
    ) = streamSources.streamSettings.perGameStore.reset(hostId, appId)

    override suspend fun launchMoonlightApp(
        hostId: String,
        appId: String,
        appName: String,
        resolved: ResolvedStreamSettings,
    ): PlayLayer? {
        val ok =
            moonlight.playAppStream(
                hostId = hostId,
                appId = appId,
                appName = appName,
                resolved = resolved,
                device = streamSources.viewerDeviceSource,
            )
        if (!ok) return null
        return if (tvFormFactor.isTelevision) {
            PlayLayer.NONE
        } else {
            initialPlayLayerFor(hostId, hub.bindings.value)
        }
    }

    override suspend fun closeApp(
        connectionId: String,
        appId: String,
        force: Boolean,
        isMoonlight: Boolean,
    ) {
        if (isMoonlight) {
            moonlight.rememberedHost(connectionId)?.let(moonlight::quitHostApp)
        } else {
            screenController.closeApp(connectionId, appId, force = force)
        }
    }
}
