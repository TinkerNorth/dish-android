// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.PlayControlsChromeEvent
import com.tinkernorth.dish.composer.PlayHudLabels
import com.tinkernorth.dish.composer.PlayOverlayAction
import com.tinkernorth.dish.composer.PlayOverlayEvent
import com.tinkernorth.dish.composer.PlayOverlayFrame
import com.tinkernorth.dish.core.model.PanelFacts
import com.tinkernorth.dish.core.model.PlayControlMode
import com.tinkernorth.dish.core.model.PlayTelemetryHudMode
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.ViewerPhase
import com.tinkernorth.dish.core.model.ViewerStatus
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.screen.PcScreenStore
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ScreenSessionRegistry
import com.tinkernorth.dish.source.store.GlobalStreamSettingsStore
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import com.tinkernorth.dish.source.store.PerGameStreamSettingsStore
import com.tinkernorth.dish.source.store.PlayControlModeStore
import com.tinkernorth.dish.source.store.PlayTelemetryPreferenceStore
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.StreamQuickSettingsStore
import com.tinkernorth.dish.source.store.StreamSettingsRepository
import com.tinkernorth.dish.ui.main.overlay.PlaySurfaceOverlayPanel
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaySurfaceViewModelTest {
    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun buildVm(isTelevision: Boolean = false): PlaySurfaceViewModel {
        val (ctx, _) = mapBackedPrefs()
        val panelFacts = PanelFacts(1920, 1080, 60, hdr10 = false)
        val deviceSource =
            mockk<com.tinkernorth.dish.source.screen.ViewerDeviceSource>(relaxed = true) {
                every { panelState } returns MutableStateFlow(panelFacts)
                every { panel() } returns panelFacts
                every { audioMaxChannels() } returns 2
            }
        val streamSettings =
            StreamSettingsRepository(
                globalStore = GlobalStreamSettingsStore(ctx),
                perPcStore = StreamQuickSettingsStore(ctx),
                perGameStore = PerGameStreamSettingsStore(ctx),
                deviceSource = deviceSource,
            )
        val screenStore = PcScreenStore()
        val registry =
            mockk<ScreenSessionRegistry> {
                every { sessionOf(any()) } returns null
            }
        val screenController =
            mockk<ScreenController>(relaxUnitFun = true) {
                every { screens } returns screenStore
                every { this@mockk.registry } returns registry
            }
        val moonlight =
            mockk<MoonlightConnectionManager>(relaxUnitFun = true) {
                every { this@mockk.get(any()) } returns null
                every { rememberedHost(any()) } returns null
            }
        val hub =
            mockk<ConnectionCoordinator>(relaxUnitFun = true) {
                every { bindings } returns MutableStateFlow(emptyMap())
            }
        val deps =
            PlaySurfaceViewModelDeps(
                screenController = screenController,
                moonlight = moonlight,
                hub = hub,
                streamSettings = streamSettings,
                deviceSource = deviceSource,
                hostFeaturesStore = SatelliteHostFeaturesStore(),
                moonlightHostFacts = MoonlightHostFactsStore(),
                telemetryPreferenceStore = PlayTelemetryPreferenceStore(ctx),
                controlModeStore = PlayControlModeStore(ctx),
            )
        return PlaySurfaceViewModel(deps = deps, isTelevision = isTelevision, clockUptimeMs = { 1_000L })
    }

    @Test
    fun `overlayHostVisible stays false at rest AND while Telemetry HUD is ON, obeying ERR-R4-18`() =
        runTest {
            val vm = buildVm(isTelevision = false)
            vm.attachSession(
                connectionId = "pc-1",
                initialMode = PlayControlMode.NONE,
                pcName = "Den PC",
                labels = PlayHudLabels("Virtual", "Mirror", "On", "Off", "Elsewhere", "None"),
                condensed = false,
            )
            assertFalse(vm.overlayHostVisible.value)

            val mode = vm.cycleTelemetryMode()
            assertEquals(PlayTelemetryHudMode.COMPACT, mode)
            vm.onMediaUpdate(
                PlayMediaStateUpdate(
                    screen = null,
                    features = null,
                    status = ViewerStatus(ViewerPhase.STREAMING),
                    phase = ViewerPhase.STREAMING,
                    hasFirstPicture = true,
                    hostHidesScreen = false,
                    nowMs = 2_000L,
                    mediaSnapshot =
                        com.tinkernorth.dish.composer.PlayOverlayMediaSnapshot(
                            video = StreamVideo(VideoCodec.H264, 1920, 1080, 60),
                            runningApp = null,
                            soundActive = true,
                        ),
                ),
            )
            assertNotNull(vm.ui.value.telemetryHud.formattedText)
            assertFalse("ERR-R4-18: PlaySurfaceOverlayHost must stay GONE when only Telemetry HUD is ON", vm.overlayHostVisible.value)
        }

    @Test
    fun `overlay stack transitions drive activePanel and overlayHostVisible cleanly`() =
        runTest {
            val vm = buildVm(isTelevision = false)
            vm.attachSession(
                connectionId = "pc-1",
                initialMode = PlayControlMode.NONE,
                pcName = "Den PC",
                labels = PlayHudLabels("Virtual", "Mirror", "On", "Off", "Elsewhere", "None"),
                condensed = false,
            )
            vm.dispatchOverlay(PlayOverlayEvent.OpenRoot(PlayOverlayFrame.CommandOverlay()))
            assertEquals(PlaySurfaceOverlayPanel.None, vm.activePanel.value)
            assertFalse(vm.overlayHostVisible.value)

            vm.dispatchOverlay(PlayOverlayEvent.PushFromCommand(PlayOverlayFrame.VideoStream, PlayOverlayAction.QUALITY))
            assertEquals(PlaySurfaceOverlayPanel.VideoStream(hasParent = true), vm.activePanel.value)
            assertTrue(vm.overlayHostVisible.value)

            vm.dispatchOverlay(PlayOverlayEvent.BackPressed)
            assertEquals(PlaySurfaceOverlayPanel.None, vm.activePanel.value)
            assertFalse(vm.overlayHostVisible.value)

            vm.dispatchChrome(PlayControlsChromeEvent.SelectModeByUser(PlayControlMode.GAMEPAD))
            assertTrue(vm.overlayHostVisible.value)
        }

    @Test
    fun `ControlsQuickPill clears overlayNav on mode selection, Close, DismissAll, and stop resets transient chrome`() =
        runTest {
            val vm = buildVm(isTelevision = false)
            vm.attachSession(
                connectionId = "pc-1",
                initialMode = PlayControlMode.NONE,
                pcName = "Den PC",
                labels = PlayHudLabels("Virtual", "Mirror", "On", "Off", "Elsewhere", "None"),
                condensed = false,
            )

            // Mode selection from ControlsQuickPill must pop ControlsQuickPill so input/mouse are not blocked.
            vm.dispatchOverlay(PlayOverlayEvent.OpenRoot(PlayOverlayFrame.CommandOverlay()))
            vm.dispatchOverlay(PlayOverlayEvent.PushFromCommand(PlayOverlayFrame.ControlsQuickPill, PlayOverlayAction.CONTROLS))
            assertTrue(vm.overlayNav.value.isAnyOpen)
            assertTrue(vm.controlsChrome.value.pillExpanded)

            vm.dispatchChrome(PlayControlsChromeEvent.SelectModeByUser(PlayControlMode.GAMEPAD))
            assertFalse("ControlsQuickPill must not stay stuck open after mode selection", vm.overlayNav.value.isAnyOpen)
            assertFalse(vm.controlsChrome.value.pillExpanded)

            // Closing the quick pill directly must also clear overlayNav.
            vm.dispatchOverlay(PlayOverlayEvent.OpenRoot(PlayOverlayFrame.CommandOverlay()))
            vm.dispatchOverlay(PlayOverlayEvent.PushFromCommand(PlayOverlayFrame.ControlsQuickPill, PlayOverlayAction.CONTROLS))
            vm.dispatchChrome(PlayControlsChromeEvent.SetPillExpanded(false))
            assertFalse("Closing quick pill must clear overlayNav", vm.overlayNav.value.isAnyOpen)
            assertFalse(vm.controlsChrome.value.pillExpanded)

            // DismissAll while ControlsQuickPill is open must also collapse pillExpanded.
            vm.dispatchOverlay(PlayOverlayEvent.OpenRoot(PlayOverlayFrame.CommandOverlay()))
            vm.dispatchOverlay(PlayOverlayEvent.PushFromCommand(PlayOverlayFrame.ControlsQuickPill, PlayOverlayAction.CONTROLS))
            vm.dispatchOverlay(PlayOverlayEvent.DismissAll)
            assertFalse(vm.overlayNav.value.isAnyOpen)
            assertFalse("DismissAll must collapse pillExpanded", vm.controlsChrome.value.pillExpanded)

            // clearOverlayStackOnStop must reset transient arranging/dragLocked/ime/pill flags across rotation/stop.
            vm.dispatchChrome(PlayControlsChromeEvent.SetArranging(true))
            vm.dispatchChrome(PlayControlsChromeEvent.ToggleDragLock)
            vm.dispatchChrome(PlayControlsChromeEvent.InsetsChanged(topInsetPx = 0, imeVisible = true, imeBottomPx = 400))
            vm.dispatchChrome(PlayControlsChromeEvent.SetPillExpanded(true))
            vm.clearOverlayStackOnStop()

            val chrome = vm.controlsChrome.value
            assertFalse(vm.overlayNav.value.isAnyOpen)
            assertFalse(chrome.arranging)
            assertFalse(chrome.dragLocked)
            assertFalse(chrome.imeVisible)
            assertFalse(chrome.pillExpanded)
            assertFalse(chrome.overlayOpen)
        }

    @Test
    fun `sessionMeta stays 0 Hz across 2 Hz onMediaUpdate ticks and events channel buffers across zero subscribers`() =
        runTest {
            val vm = buildVm(isTelevision = false)
            vm.attachSession(
                connectionId = "pc-1",
                initialMode = PlayControlMode.NONE,
                pcName = "Den PC",
                labels = PlayHudLabels("Virtual", "Mirror", "On", "Off", "Elsewhere", "None"),
                condensed = false,
            )

            // Emit an overlay event with zero active collectors (simulating rotation).
            vm.dispatchOverlay(PlayOverlayEvent.OpenRoot(PlayOverlayFrame.CommandOverlay()))
            val received = mutableListOf<PlaySurfaceVmEvent>()
            val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.events.collect(received::add) }
            assertTrue("Buffered event must deliver when collector attaches", received.any { it is PlaySurfaceVmEvent.OverlayEffects })
            job.cancel()

            // Verify 2 Hz onMediaUpdate never churns sessionMeta.
            val initialMeta = vm.sessionMeta.value
            vm.onMediaUpdate(
                PlayMediaStateUpdate(
                    screen = null,
                    features = null,
                    status = ViewerStatus(ViewerPhase.STREAMING),
                    phase = ViewerPhase.STREAMING,
                    hasFirstPicture = true,
                    hostHidesScreen = false,
                    nowMs = 2_000L,
                    mediaSnapshot =
                        com.tinkernorth.dish.composer.PlayOverlayMediaSnapshot(
                            video = StreamVideo(VideoCodec.H264, 1920, 1080, 60),
                            runningApp = null,
                            soundActive = true,
                        ),
                ),
            )
            assertSame(initialMeta, vm.sessionMeta.value)

            vm.updatePcName("Office PC")
            assertEquals("Office PC", vm.sessionMeta.value.pcName)
        }
}
