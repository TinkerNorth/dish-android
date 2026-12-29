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
import com.tinkernorth.dish.ui.common.isAllowedWebUrl
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.MoonlightRow
import com.tinkernorth.dish.ui.connections.SatelliteRow
import com.tinkernorth.dish.ui.connections.filterConnectionsUiForPlatform
import com.tinkernorth.dish.ui.main.DashboardRedirect
import com.tinkernorth.dish.ui.main.DishDeepLink
import com.tinkernorth.dish.ui.main.PlaySurfacePipAction
import com.tinkernorth.dish.ui.main.dashboardRedirect
import com.tinkernorth.dish.ui.main.playSurfacePipActionFor
import com.tinkernorth.dish.ui.screens.DishPlace
import com.tinkernorth.dish.ui.screens.PendingPlayOrigin
import com.tinkernorth.dish.ui.screens.PlayAutoBindContext
import com.tinkernorth.dish.ui.screens.PlaySessionCoordinator
import com.tinkernorth.dish.ui.screens.PlayUiEvent
import com.tinkernorth.dish.ui.screens.TvDrawerBackAction
import com.tinkernorth.dish.ui.screens.isDeepLinkAllowedOnTv
import com.tinkernorth.dish.ui.screens.isTvShellDetailOpen
import com.tinkernorth.dish.ui.screens.tvDrawerBackActionFor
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
    fun `DishPlatformPolicy encodes D-97 unified TV controller and multi-protocol capabilities alongside TV-only omissions`() {
        val tv = DishPlatformPolicy.Television
        val phone = DishPlatformPolicy.Phone
        val handheld = DishPlatformPolicy.Handheld

        assertTrue(tv.isTelevision)
        assertFalse(phone.isTelevision)
        assertFalse(handheld.isTelevision)
        assertEquals(4, tv.playTileLimit)
        assertEquals(3, phone.playTileLimit)
        assertEquals(4, handheld.playTileLimit)

        // D-97 / D-98: TV natively forwards Bluetooth & USB-Direct controllers and connects to Moonlight/Sunshine/Apollo/Wolf.
        assertTrue(tv.showsControllersPlace)
        assertTrue(tv.forwardsControllers)
        assertTrue(tv.supportsMoonlight)
        assertTrue(tv.showsPcCardSlotsAndPointer)
        assertTrue(tv.showsPcDetailControllerSections)
        assertTrue(tv.showsForwardedFeaturesSettings)
        assertTrue(tv.showsPlatformAndInputSettings)
        assertTrue(tv.showsControllerDatabase)
        assertTrue(tv.showsDiagnosticsControllersAndBench)

        // TV-appropriate omissions preserved: no phone-only touch controls, no BT HID gadget mode, no background service/browser.
        assertFalse(tv.runsFirstRunSetup)
        assertTrue(tv.showsHomeBindingsAndInventory)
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
        assertFalse(tv.supportsBluetoothHosts)
        assertFalse(tv.showsCustomConnectionProtocolPicker)
        assertFalse(tv.showsCopyAddress)
        assertFalse(tv.showsPinShortcut)
        assertFalse(tv.showsSoundHereOptionInPcDetail)
        assertFalse(tv.showsPlaySurfaceTouchControls)
        assertFalse(tv.showsPowerAndScreenSettings)
        assertFalse(tv.showsSetupAndSystemSettings)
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
    fun `isDeepLinkAllowedOnTv permits all four TV places including Controllers while ignoring phone-only overlays`() {
        assertTrue(isDeepLinkAllowedOnTv(DishDeepLink.Home))
        assertTrue(isDeepLinkAllowedOnTv(DishDeepLink.Controllers))
        assertTrue(isDeepLinkAllowedOnTv(DishDeepLink.ControllerDetail("pad-1")))
        assertTrue(isDeepLinkAllowedOnTv(DishDeepLink.BindingDetail("pad-1")))
        assertTrue(isDeepLinkAllowedOnTv(DishDeepLink.Connections))
        assertTrue(isDeepLinkAllowedOnTv(DishDeepLink.PcDetail("sat-1")))
        assertTrue(isDeepLinkAllowedOnTv(DishDeepLink.Settings))
        assertTrue(isDeepLinkAllowedOnTv(DishDeepLink.Diagnostics))
        assertTrue(isDeepLinkAllowedOnTv(DishDeepLink.Scan))
        assertTrue(isDeepLinkAllowedOnTv(DishDeepLink.CustomConnection()))

        assertFalse(isDeepLinkAllowedOnTv(DishDeepLink.Setup))
        assertFalse(isDeepLinkAllowedOnTv(DishDeepLink.PairRelay(pin = "1234", host = "10.0.0.5:47989", pcName = "Desk")))
        assertFalse(isDeepLinkAllowedOnTv(DishDeepLink.PlayGamepad("sat-1")))
        assertFalse(isDeepLinkAllowedOnTv(DishDeepLink.PlayTouchpad("pad-1")))
        assertFalse(isDeepLinkAllowedOnTv(DishDeepLink.PlayMouse("sat-1")))
        assertFalse(isDeepLinkAllowedOnTv(DishDeepLink.Dim))
    }

    @Test
    fun `external links route to in-app QR address screen on TV, never browser, and enforce http or https schemes`() {
        assertEquals(ExternalLinkTarget.TV_WEB_ADDRESS, externalLinkTargetFor(isTelevision = true))
        assertEquals(ExternalLinkTarget.BROWSER, externalLinkTargetFor(isTelevision = false))

        assertTrue(isAllowedWebUrl("https://github.com/TinkerNorth"))
        assertTrue(isAllowedWebUrl("http://example.org"))
        assertTrue(isAllowedWebUrl("  HTTPS://dish.tinkernorth.com/privacy  "))
        assertFalse(isAllowedWebUrl("javascript:alert(1)"))
        assertFalse(isAllowedWebUrl("file:///etc/passwd"))
        assertFalse(isAllowedWebUrl("content://com.example/secret"))
        assertFalse(isAllowedWebUrl("intent://foo"))
        assertFalse(isAllowedWebUrl(""))
    }

    @Test
    fun `TV drawer back scoping keeps Home and Settings top-level after visiting PC Detail and closes drawer over PC Detail`() {
        assertFalse(isTvShellDetailOpen(DishPlace.HOME, selectedConnectionId = "pc-1"))
        assertFalse(isTvShellDetailOpen(DishPlace.SETTINGS, selectedConnectionId = "pc-1"))
        assertFalse(isTvShellDetailOpen(DishPlace.CONNECTIONS, selectedConnectionId = null))
        assertTrue(isTvShellDetailOpen(DishPlace.CONNECTIONS, selectedConnectionId = "pc-1"))

        assertEquals(
            TvDrawerBackAction.OPEN_DRAWER,
            tvDrawerBackActionFor(drawerExpanded = false, hasOpenDetail = false, hasOpenModal = false),
        )
        assertEquals(
            TvDrawerBackAction.PASS_THROUGH,
            tvDrawerBackActionFor(drawerExpanded = true, hasOpenDetail = false, hasOpenModal = false),
        )
        assertEquals(
            TvDrawerBackAction.CLOSE_DRAWER,
            tvDrawerBackActionFor(drawerExpanded = true, hasOpenDetail = true, hasOpenModal = false),
        )
        assertEquals(
            TvDrawerBackAction.PASS_THROUGH,
            tvDrawerBackActionFor(drawerExpanded = false, hasOpenDetail = true, hasOpenModal = false),
        )
        assertEquals(
            TvDrawerBackAction.PASS_THROUGH,
            tvDrawerBackActionFor(drawerExpanded = false, hasOpenDetail = false, hasOpenModal = true),
        )
    }

    @Test
    fun `PlaySurface auto-PiP stops PC picture while keeping status tile and finishes when PiP exits`() {
        assertEquals(
            PlaySurfacePipAction.STOP_PICTURE_KEEP_TILE,
            playSurfacePipActionFor(inPictureInPicture = true, surfaceClosed = false),
        )
        assertEquals(
            PlaySurfacePipAction.NONE,
            playSurfacePipActionFor(inPictureInPicture = true, surfaceClosed = true),
        )
        assertEquals(
            PlaySurfacePipAction.FINISH_AFTER_PIP,
            playSurfacePipActionFor(inPictureInPicture = false, surfaceClosed = true),
        )
        assertEquals(
            PlaySurfacePipAction.NONE,
            playSurfacePipActionFor(inPictureInPicture = false, surfaceClosed = false),
        )
    }

    @Test
    fun `filterConnectionsUiForPlatform strips Bluetooth gadget rows on TV while preserving Satellite and Moonlight`() {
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
        assertEquals(2, filtered.moonlightRows.size)
        assertTrue(filtered.rememberedBtIds.isEmpty())
        assertTrue(filtered.moonlightScanning)
        assertTrue(filtered.scanning)

        assertEquals(raw, filterConnectionsUiForPlatform(raw, isTelevision = false))
    }

    @Test
    fun `SoundAloneCoordinator never starts background sound or MediaSession on a TV`() =
        runTest {
            val context = mockk<Context>(relaxed = true)
            val screenStore = PcScreenStore()
            val screenController = mockk<ScreenController>(relaxed = true) { every { screens } returns screenStore }
            val hub =
                mockk<ConnectionCoordinator>(relaxed = true) {
                    every { connections } returns
                        MutableStateFlow(
                            listOf(
                                ConnectionSummary("pc-1", ConnectionKind.SATELLITE, "Den PC", "10.0.0.5", LinkState.Connected, emptyList()),
                            ),
                        )
                }
            val mediaSession = mockk<SoundMediaSession>(relaxed = true)
            val tvSound =
                SoundAloneCoordinator(
                    context = context,
                    screenController = screenController,
                    hub = hub,
                    mediaSession = mediaSession,
                    serviceLiveness = StreamingServiceLiveness(),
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
        }

    @Test
    fun `StreamingServiceController never starts foreground service on a TV`() =
        runTest {
            val context = mockk<Context>(relaxed = true)
            val wakeState =
                mockk<WakeStateController> {
                    every { streamingSlotCount } returns MutableStateFlow(1)
                    every { isPlayingSoundAlone } returns MutableStateFlow(true)
                }
            val usb = mockk<UsbGamepadManager> { every { controllersByUnit } returns MutableStateFlow(emptyMap()) }
            val probe =
                StreamingServiceController(
                    context = context,
                    wakeState = wakeState,
                    usbGamepadManager = usb,
                    liveness = StreamingServiceLiveness(),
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
    fun `ForegroundDiscoveryCoordinator on TV discovers both Satellite and Moonlight hosts`() {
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
        coVerify(exactly = 1) { moonlight.sweepDiscoveryOnce() }

        assertTrue(coordinator.scanNow())
        verify(exactly = 1) { satellite.startDiscovery() }
        verify(exactly = 1) { moonlight.startDiscovery() }
    }

    @Test
    fun `PlaySessionCoordinator on TV calls playHere, auto-binds physical controllers, and rejects sound alone`() =
        runTest {
            val screenStore = tvPcScreenStoreWithCastPicture()
            val screenController =
                mockk<ScreenController>(relaxed = true) {
                    every { screens } returns screenStore
                    coEvery { playHere("pc-1", "desktop") } returns ScreenResult.DONE
                }
            val hub =
                mockk<ConnectionCoordinator>(relaxed = true) {
                    every { bindings } returns MutableStateFlow(emptyMap())
                    every { satTypes } returns MutableStateFlow(emptyMap())
                }
            val coordinator = PlaySessionCoordinator(screenController, hub, this, { 1000L }, isTelevision = true)
            val emitted = mutableListOf<PlayUiEvent>()
            val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.events.collect(emitted::add) }
            runCurrent()

            val pad = AutoBindCandidate("pad-1", "DualSense", isPhysical = true, isDisconnecting = false, boundConnectionId = null)
            coordinator.onTileOrAppPlay(
                connectionId = "pc-1",
                appId = "desktop",
                linkState = PlayCardLinkState.ONLINE,
                origin = PendingPlayOrigin.Home,
                bindContext = PlayAutoBindContext("Den PC", listOf(pad), usedSlots = 0, maxSlots = 16),
            )
            advanceUntilIdle()

            // AND-P1-4: TV must confirm before taking over a stream currently showing on a Cast TV.
            assertTrue(coordinator.state.value.pendingTakeoverPrompt != null)
            coVerify(exactly = 0) { screenController.playHere(any(), any()) }

            coordinator.confirmTvTakeover()
            advanceUntilIdle()

            coVerify(exactly = 1) { screenController.playHere("pc-1", "desktop") }
            coVerify(exactly = 0) { screenController.play(any(), any()) }
            verify(exactly = 1) { hub.bind("pad-1", "pc-1", any()) }
            assertEquals(listOf(PlayUiEvent.OpenPlaySurface("pc-1")), emitted)

            coordinator.onSoundHereToggle("pc-1", currentlyOn = false)
            advanceUntilIdle()
            coVerify(exactly = 0) { screenController.takeTheSoundHere(any()) }

            coEvery { screenController.playOnCast("pc-1", "tv-2") } returns ScreenResult.DONE
            coordinator.onShowOnCast("pc-1", "tv-2", PlayAutoBindContext("Den PC", listOf(pad), usedSlots = 0, maxSlots = 16))
            advanceUntilIdle()
            verify(exactly = 2) { hub.bind("pad-1", "pc-1", any()) }
            collector.cancel()
        }

    private fun tvPcScreenStoreWithCastPicture(): PcScreenStore {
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
        return screenStore
    }
}
