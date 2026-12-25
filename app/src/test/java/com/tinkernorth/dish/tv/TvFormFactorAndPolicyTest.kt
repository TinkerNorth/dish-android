// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.tv

import android.content.Context
import android.content.res.Configuration
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.tinkernorth.dish.architecture.testing.probe
import com.tinkernorth.dish.composer.AutoBindCandidate
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.CrashReportingController
import com.tinkernorth.dish.composer.ForegroundDiscoveryCoordinator
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.LocalNetworkProbe
import com.tinkernorth.dish.composer.PlayCardLinkState
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.composer.SoundAloneCoordinator
import com.tinkernorth.dish.composer.SoundAloneState
import com.tinkernorth.dish.composer.SoundMediaSession
import com.tinkernorth.dish.composer.StreamingServiceController
import com.tinkernorth.dish.composer.StreamingServiceLiveness
import com.tinkernorth.dish.composer.WakeStateController
import com.tinkernorth.dish.core.model.CurrentApp
import com.tinkernorth.dish.core.model.DishPlatformPolicy
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenSound
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightTrustState
import com.tinkernorth.dish.source.lowpower.LowPowerSignal
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.PcScreenStore
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ScreenResult
import com.tinkernorth.dish.source.screen.Viewing
import com.tinkernorth.dish.source.system.TvFormFactor
import com.tinkernorth.dish.source.system.isTelevisionDevice
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import com.tinkernorth.dish.ui.common.ExternalLinkTarget
import com.tinkernorth.dish.ui.common.externalLinkTargetFor
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.connections.filterConnectionsUiForPlatform
import com.tinkernorth.dish.ui.main.DashboardRedirect
import com.tinkernorth.dish.ui.main.DishDeepLink
import com.tinkernorth.dish.ui.main.dashboardRedirect
import com.tinkernorth.dish.ui.screens.PendingPlayOrigin
import com.tinkernorth.dish.ui.screens.PlayAutoBindContext
import com.tinkernorth.dish.ui.screens.PlaySessionCoordinator
import com.tinkernorth.dish.ui.screens.PlayUiEvent
import com.tinkernorth.dish.ui.screens.isDeepLinkAllowedOnTv
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TvFormFactorAndPolicyTest {
    private class TestLifecycleOwner : LifecycleOwner {
        val registry: LifecycleRegistry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private class GrantedLocalNetworkProbe : LocalNetworkProbe {
        override fun isGranted(): Boolean = true
    }

    @Test
    fun `isTelevisionDevice detects UI_MODE_TYPE_TELEVISION or FEATURE_LEANBACK`() {
        val tvNightMode = Configuration.UI_MODE_TYPE_TELEVISION or Configuration.UI_MODE_NIGHT_YES
        val phoneNightMode = Configuration.UI_MODE_TYPE_NORMAL or Configuration.UI_MODE_NIGHT_YES

        assertTrue(isTelevisionDevice(uiMode = tvNightMode, hasLeanbackFeature = false))
        assertTrue(isTelevisionDevice(uiMode = phoneNightMode, hasLeanbackFeature = true))
        assertTrue(isTelevisionDevice(uiMode = tvNightMode, hasLeanbackFeature = true))
        assertFalse(isTelevisionDevice(uiMode = phoneNightMode, hasLeanbackFeature = false))
    }

    @Test
    fun `DishPlatformPolicy encodes every D-92 TV omission consistently`() {
        val tv = DishPlatformPolicy.Television
        val phone = DishPlatformPolicy.Phone

        assertTrue(tv.isTelevision)
        assertFalse(phone.isTelevision)
        assertEquals(4, tv.playTileLimit)
        assertEquals(5, phone.playTileLimit)

        assertFalse(tv.showsControllersPlace)
        assertFalse(tv.runsFirstRunSetup)
        assertFalse(tv.showsHomeBindingsAndInventory)
        assertFalse(tv.showsPlaySoundHereOnCard)
        assertFalse(tv.showsCardContextMenu)
        assertFalse(tv.supportsPullToRefresh)
        assertFalse(tv.showsBackButton)
        assertFalse(tv.showsSessionBar)
        assertFalse(tv.postsNotifications)
        assertFalse(tv.startsBackgroundService)
        assertFalse(tv.supportsSoundAlone)
        assertFalse(tv.supportsSystemEcosystem)
        assertFalse(tv.supportsOledDim)
        assertFalse(tv.forwardsControllers)
        assertFalse(tv.supportsMoonlight)
        assertFalse(tv.supportsBluetoothHosts)
        assertFalse(tv.showsCustomConnectionProtocolPicker)
        assertFalse(tv.showsPcCardSlotsAndPointer)
        assertFalse(tv.showsPcDetailControllerSections)
        assertFalse(tv.showsCopyAddress)
        assertFalse(tv.showsPinShortcut)
        assertFalse(tv.showsSoundHereOptionInPcDetail)
        assertFalse(tv.showsPlaySurfaceTouchControls)
        assertFalse(tv.showsForwardedFeaturesSettings)
        assertFalse(tv.showsPowerAndScreenSettings)
        assertFalse(tv.showsPlatformAndInputSettings)
        assertFalse(tv.showsControllerDatabase)
        assertFalse(tv.showsSetupAndSystemSettings)
        assertFalse(tv.showsDiagnosticsControllersAndBench)
        assertFalse(tv.supportsExternalBrowser)

        assertTrue(phone.showsControllersPlace)
        assertTrue(phone.runsFirstRunSetup)
        assertTrue(phone.startsBackgroundService)
        assertTrue(phone.supportsSoundAlone)
        assertTrue(phone.supportsExternalBrowser)
    }

    @Test
    fun `dashboardRedirect skips Setup on TV while preserving native unavailable fallback`() {
        assertNull(dashboardRedirect(nativeLoadFailed = false, welcomeCompleted = false, isTelevision = true))
        assertEquals(
            DashboardRedirect.SETUP,
            dashboardRedirect(nativeLoadFailed = false, welcomeCompleted = false, isTelevision = false),
        )
        assertEquals(
            DashboardRedirect.NATIVE_UNAVAILABLE,
            dashboardRedirect(nativeLoadFailed = true, welcomeCompleted = false, isTelevision = true),
        )
    }

    @Test
    fun `isDeepLinkAllowedOnTv permits TV places and ignores omitted controller, setup, and overlay routes`() {
        assertTrue(isDeepLinkAllowedOnTv(DishDeepLink.Home))
        assertTrue(isDeepLinkAllowedOnTv(DishDeepLink.Connections))
        assertTrue(isDeepLinkAllowedOnTv(DishDeepLink.PcDetail("sat-1")))
        assertTrue(isDeepLinkAllowedOnTv(DishDeepLink.Settings))
        assertTrue(isDeepLinkAllowedOnTv(DishDeepLink.Diagnostics))
        assertTrue(isDeepLinkAllowedOnTv(DishDeepLink.Scan))
        assertTrue(isDeepLinkAllowedOnTv(DishDeepLink.CustomConnection()))

        assertFalse(isDeepLinkAllowedOnTv(DishDeepLink.Controllers))
        assertFalse(isDeepLinkAllowedOnTv(DishDeepLink.ControllerDetail("pad-1")))
        assertFalse(isDeepLinkAllowedOnTv(DishDeepLink.BindingDetail("pad-1")))
        assertFalse(isDeepLinkAllowedOnTv(DishDeepLink.Setup))
        assertFalse(isDeepLinkAllowedOnTv(DishDeepLink.PlayGamepad("sat-1")))
        assertFalse(isDeepLinkAllowedOnTv(DishDeepLink.PlayTouchpad("pad-1")))
        assertFalse(isDeepLinkAllowedOnTv(DishDeepLink.PlayMouse("sat-1")))
        assertFalse(isDeepLinkAllowedOnTv(DishDeepLink.Dim))
    }

    @Test
    fun `external links route to in-app QR address screen on TV and never browser`() {
        assertEquals(ExternalLinkTarget.TV_WEB_ADDRESS, externalLinkTargetFor(isTelevision = true))
        assertEquals(ExternalLinkTarget.BROWSER, externalLinkTargetFor(isTelevision = false))
    }

    @Test
    fun `filterConnectionsUiForPlatform strips Bluetooth and Moonlight rows on TV while preserving Satellite`() {
        val sat = ConnectionSummary("sat-1", ConnectionKind.SATELLITE, "Den PC", "10.0.0.5", LinkState.Connected, emptyList())
        val bt = ConnectionSummary("bt-1", ConnectionKind.BLUETOOTH, "Living Room", "", LinkState.Connected, emptyList())
        val ml = ConnectionSummary("ml-1", ConnectionKind.MOONLIGHT, "Sunshine PC", "10.0.0.8", LinkState.Connected, emptyList())
        val raw =
            ConnectionsUiState(
                satelliteRows = listOf(SatelliteRow.Known(sat)),
                bluetoothSummaries = listOf(bt),
                moonlightRows =
                    listOf(
                        MoonlightRow.Known(ml, MoonlightTrustState.PAIRED, controllerCount = 0),
                        MoonlightRow.Discovered(MoonlightHost(name = "New Box", address = "10.0.0.9")),
                    ),
                rememberedBtIds = setOf("bt-1"),
                scanning = true,
                moonlightScanning = true,
                lastScanAtMs = null,
            )

        val filtered = filterConnectionsUiForPlatform(raw, isTelevision = true)
        assertEquals(1, filtered.satelliteRows.size)
        assertTrue(filtered.bluetoothSummaries.isEmpty())
        assertTrue(filtered.moonlightRows.isEmpty())
        assertTrue(filtered.rememberedBtIds.isEmpty())
        assertFalse(filtered.moonlightScanning)
        assertTrue(filtered.scanning)

        assertEquals(raw, filterConnectionsUiForPlatform(raw, isTelevision = false))
    }

    @Test
    fun `SoundAloneCoordinator and StreamingServiceController never start background sound or FGS on a TV`() =
        runTest {
            val context = mockk<Context>(relaxed = true)
            val screenStore = PcScreenStore()
            val screenController =
                mockk<ScreenController>(relaxed = true) {
                    every { screens } returns screenStore
                }
            val hub =
                mockk<ConnectionCoordinator>(relaxed = true) {
                    every { connections } returns
                        MutableStateFlow(
                            listOf(
                                ConnectionSummary(
                                    "pc-1",
                                    ConnectionKind.SATELLITE,
                                    "Den PC",
                                    "10.0.0.5",
                                    LinkState.Connected,
                                    emptyList(),
                                ),
                            ),
                        )
                }
            val mediaSession = mockk<SoundMediaSession>(relaxed = true)
            val liveness = StreamingServiceLiveness()
            val tvSound =
                SoundAloneCoordinator(
                    context = context,
                    screenController = screenController,
                    hub = hub,
                    mediaSession = mediaSession,
                    serviceLiveness = liveness,
                    scope = backgroundScope,
                    tvFormFactor = TvFormFactor(isTelevision = true),
                )

            tvSound.start()
            val grant = ScreenGrant(asked = true, granted = true)
            screenStore.update("pc-1", grant) {
                PcScreen(
                    grant = grant,
                    state =
                        ScreenState(
                            epoch = 1L,
                            apps = listOf(ScreenApp("desktop", ScreenAppKind.DESKTOP, "Desktop", running = true)),
                            app = CurrentApp("desktop", starting = false),
                            video = ScreenPlace.Nowhere,
                            audio = ScreenSound(ScreenPlace.Here, SoundRoute.ONE_DEVICE),
                        ),
                    viewing = Viewing(streamId = 1L, picture = null, sound = true),
                )
            }
            advanceUntilIdle()

            assertEquals(SoundAloneState.Hidden, tvSound.state.value)
            assertNull(tvSound.syncSessionToken(SoundAloneState.Playing("pc-1", "Den PC")))
            verify(exactly = 0) { mediaSession.setCallbacks(any(), any()) }
            verify(exactly = 0) { mediaSession.sync(any()) }
            verify(exactly = 0) { context.startService(any()) }

            val slots = MutableStateFlow(1)
            val playingSound = MutableStateFlow(true)
            val wakeState =
                mockk<WakeStateController> {
                    every { streamingSlotCount } returns slots
                    every { isPlayingSoundAlone } returns playingSound
                }
            val usb =
                mockk<UsbGamepadManager> {
                    every { controllersByUnit } returns MutableStateFlow(emptyMap())
                }
            val probe =
                StreamingServiceController(
                    context = context,
                    wakeState = wakeState,
                    usbGamepadManager = usb,
                    liveness = liveness,
                    crashReporting = mockk<CrashReportingController>(relaxed = true),
                    scope = backgroundScope,
                    tvFormFactor = TvFormFactor(isTelevision = true),
                ).probe()
            probe.start()
            advanceUntilIdle()
            verify(exactly = 0) { context.startService(any()) }
            verify(exactly = 0) { context.startForegroundService(any()) }
            probe.stop()
        }

    @Test
    fun `ForegroundDiscoveryCoordinator on TV discovers Satellite only and never scans Moonlight`() {
        val scope = TestScope(StandardTestDispatcher())
        val satellite = mockk<SatelliteConnectionManager>(relaxed = true)
        val moonlight = mockk<MoonlightConnectionManager>(relaxed = true)
        val play =
            mockk<PlayComposer>(relaxed = true) {
                every { state } returns MutableStateFlow(PlayState.Idle)
            }
        val coordinator =
            ForegroundDiscoveryCoordinator(
                scope = scope.backgroundScope,
                satellite = satellite,
                moonlight = moonlight,
                play = play,
                lowPowerSignal = LowPowerSignal(),
                localNetworkProbe = GrantedLocalNetworkProbe(),
                tvFormFactor = TvFormFactor(isTelevision = true),
            )
        val owner = TestLifecycleOwner()
        owner.registry.addObserver(coordinator)
        owner.registry.currentState = Lifecycle.State.STARTED
        scope.runCurrent()

        coVerify(exactly = 1) { satellite.sweepDiscoveryOnce() }
        coVerify(exactly = 0) { moonlight.sweepDiscoveryOnce() }

        assertTrue(coordinator.scanNow())
        verify(exactly = 1) { satellite.startDiscovery() }
        verify(exactly = 0) { moonlight.startDiscovery() }
    }

    @Test
    fun `PlaySessionCoordinator on TV always calls playHere, never auto-binds controllers, and rejects sound alone`() =
        runTest {
            val screenStore = PcScreenStore()
            val otherTv = ScreenPlace.Cast(target = "tv-2", name = "Bedroom TV", sentBySelf = false)
            val grant = ScreenGrant(asked = true, granted = true)
            screenStore.update("pc-1", grant) {
                PcScreen(
                    grant = grant,
                    state =
                        ScreenState(
                            epoch = 2L,
                            apps = listOf(ScreenApp("desktop", ScreenAppKind.DESKTOP, "Desktop", running = true)),
                            app = CurrentApp("desktop", starting = false),
                            video = otherTv,
                            audio = ScreenSound(otherTv, SoundRoute.WITH_THE_PICTURE),
                        ),
                    viewing = null,
                )
            }
            val screenController =
                mockk<ScreenController>(relaxed = true) {
                    every { screens } returns screenStore
                    coEvery { playHere("pc-1", "desktop") } returns ScreenResult.DONE
                }
            val hub = mockk<ConnectionCoordinator>(relaxed = true)
            val coordinator =
                PlaySessionCoordinator(
                    screenController = screenController,
                    hub = hub,
                    scope = this,
                    clockMs = { 1000L },
                    isTelevision = true,
                )
            val emitted = mutableListOf<PlayUiEvent>()
            val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.events.collect(emitted::add) }
            runCurrent()

            coordinator.onTileOrAppPlay(
                connectionId = "pc-1",
                appId = "desktop",
                linkState = PlayCardLinkState.ONLINE,
                origin = PendingPlayOrigin.Home,
                bindContext =
                    PlayAutoBindContext(
                        pcName = "Den PC",
                        candidates =
                            listOf(
                                AutoBindCandidate(
                                    slotId = "pad-1",
                                    name = "DualSense",
                                    isPhysical = true,
                                    isDisconnecting = false,
                                    boundConnectionId = null,
                                ),
                            ),
                        usedSlots = 0,
                        maxSlots = 16,
                    ),
            )
            advanceUntilIdle()

            coVerify(exactly = 1) { screenController.playHere("pc-1", "desktop") }
            coVerify(exactly = 0) { screenController.play(any(), any()) }
            verify(exactly = 0) { hub.bind(any(), any(), any()) }
            assertEquals(listOf(PlayUiEvent.OpenPlaySurface("pc-1")), emitted)

            // Sound alone (without picture here) is a no-op on TV.
            coordinator.onSoundHereToggle("pc-1", currentlyOn = false)
            advanceUntilIdle()
            coVerify(exactly = 0) { screenController.takeTheSoundHere(any()) }

            collector.cancel()
        }
}
