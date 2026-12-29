// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.bench.BenchFixtureSeeder
import com.tinkernorth.dish.composer.AwayMeter
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ForegroundDiscoveryCoordinator
import com.tinkernorth.dish.composer.MicIndicatorCoordinator
import com.tinkernorth.dish.composer.PhysicalReachabilityComposer
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.repository.AppArtRepository
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteScreenApi
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.inputrate.FrameworkInputTimingStore
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ViewerDeviceSource
import com.tinkernorth.dish.source.store.DimTimeoutStore
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import com.tinkernorth.dish.source.store.OnboardingPreferenceStore
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.StreamSettingsRepository
import com.tinkernorth.dish.source.system.BackgroundPlayLedger
import com.tinkernorth.dish.source.system.BluetoothPermissionStateObserver
import com.tinkernorth.dish.source.system.TvFormFactor
import com.tinkernorth.dish.source.update.UpdateNotices
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import com.tinkernorth.dish.ui.common.AppArtLoader
import com.tinkernorth.dish.ui.common.LowPowerDims
import com.tinkernorth.dish.ui.common.NotificationsAsks
import com.tinkernorth.dish.ui.common.NotificationsOffers
import com.tinkernorth.dish.ui.common.StreamTiles
import com.tinkernorth.dish.ui.connections.ConnectionsBlockerFeed
import com.tinkernorth.dish.ui.screens.MainShellStreamDeps
import javax.inject.Inject

/** Unscoped startup and lifecycle dependencies for [MainActivity]. */
class MainStartupDeps
    @Inject
    constructor(
        val onboarding: OnboardingPreferenceStore,
        val tvFormFactor: TvFormFactor,
        val benchFixtureSeeder: BenchFixtureSeeder,
        val foregroundDiscovery: ForegroundDiscoveryCoordinator,
        val viewerDeviceSource: ViewerDeviceSource,
        val usbGamepadManager: UsbGamepadManager,
        val screenController: ScreenController,
    )

/** Unscoped gamepad-host and PiP tile dependencies for [MainActivity]. */
class MainGamepadChromeDeps
    @Inject
    constructor(
        val gamepadRegistry: PhysicalGamepadRegistry,
        val inputTiming: FrameworkInputTimingStore,
        val reachability: PhysicalReachabilityComposer,
        val capabilityComposer: CapabilityComposer,
        val play: PlayComposer,
        val lowPowerDims: LowPowerDims,
        val dimTimeoutStore: DimTimeoutStore,
        val streamTiles: StreamTiles,
    )

/** Unscoped stream-settings and artwork dependencies shared by the shell and app library. */
class MainShellStreamSources
    @Inject
    constructor(
        val streamSettings: StreamSettingsRepository,
        val viewerDeviceSource: ViewerDeviceSource,
        val appArtRepository: AppArtRepository,
        val satelliteScreenApi: SatelliteScreenApi,
        val moonlightHostFacts: MoonlightHostFactsStore,
    ) {
        internal fun toStreamDeps(): MainShellStreamDeps =
            MainShellStreamDeps(
                streamSettings = streamSettings,
                viewerDeviceSource = viewerDeviceSource,
                appArtLoader = AppArtLoader(appArtRepository),
                satelliteScreenApi = satelliteScreenApi,
                moonlightHostFacts = moonlightHostFacts,
            )
    }

/** Unscoped chrome, permission, and Compose-source dependencies for [MainActivity]. */
class MainSessionChromeDeps
    @Inject
    constructor(
        val gamepad: MainGamepadChromeDeps,
        val notificationsOffers: NotificationsOffers,
        val notificationsAsks: NotificationsAsks,
        val btPermissionState: BluetoothPermissionStateObserver,
        val blockerFeed: ConnectionsBlockerFeed,
        val hostFeatures: SatelliteHostFeaturesStore,
        val streamSources: MainShellStreamSources,
    )

/** Unscoped event, notification, and coordinator dependencies for [MainActivity]. */
class MainActivityEventDeps
    @Inject
    constructor(
        val satellite: SatelliteConnectionManager,
        val moonlight: MoonlightConnectionManager,
        val hub: ConnectionCoordinator,
        val btRegistry: BluetoothGamepadRegistry,
        val notifications: DishNotifications,
        val backgroundPlayLedger: BackgroundPlayLedger,
        val awayMeter: AwayMeter,
        val updateNotices: UpdateNotices,
        val micIndicator: MicIndicatorCoordinator,
    )
