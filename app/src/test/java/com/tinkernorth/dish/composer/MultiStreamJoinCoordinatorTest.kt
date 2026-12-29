// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.ActiveStreamInfo
import com.tinkernorth.dish.core.model.DisplaySourceInfo
import com.tinkernorth.dish.core.model.DisplaysCatalog
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.MultiStreamMeta
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenSound
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SeparateScreenReason
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.VirtualDisplayDriverInfo
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.fakes.FakeBindingOrchestrator
import com.tinkernorth.dish.fakes.FakeScreenControlPort
import com.tinkernorth.dish.source.screen.MultiStreamCreateOutcome
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ScreenResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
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
class MultiStreamJoinCoordinatorTest {
    private val v8Meta =
        MultiStreamMeta(
            supported = true,
            callerRole = "admin",
            canStartSeparateScreen = true,
            virtualDisplayDriver = VirtualDisplayDriverInfo(available = true, maxVirtualDisplays = 2),
        )

    private fun multiStreamScreen(): PcScreen =
        PcScreen(
            grant = ScreenGrant(asked = true, granted = true),
            state =
                ScreenState(
                    epoch = 3L,
                    apps = listOf(ScreenApp("steam", ScreenAppKind.STEAM_BIG_PICTURE, "Steam", running = true)),
                    app = null,
                    video = ScreenPlace.AnotherDevice,
                    audio = ScreenSound(ScreenPlace.AnotherDevice, SoundRoute.WITH_THE_PICTURE),
                    multiStream = v8Meta,
                    streams =
                        listOf(
                            ActiveStreamInfo(
                                id = 7L,
                                deviceId = "dev-other",
                                deviceName = "Shield TV",
                                displayId = "disp-1",
                                displayName = "Primary",
                            ),
                        ),
                ),
            viewing = null,
        )

    @Test
    fun `showJoinPrompt populates state and merges refreshed DisplaysCatalog`() =
        runTest {
            val screens = FakeScreenControlPort()
            val hub = FakeBindingOrchestrator()
            val endings = LocalEndingStore(scope = this, clockMs = { 100L })
            screens.fetchDisplaysAnswer =
                ScreenAnswer.Ok(
                    DisplaysCatalog(
                        displays = listOf(DisplaySourceInfo(id = "disp-live", name = "Main", active = true)),
                        canStartSeparateScreen = false,
                        unavailableReason = SeparateScreenReason.DRIVER_OUTDATED,
                    ),
                )
            val coordinator = MultiStreamJoinCoordinator(screens, hub, endings, scope = this)
            val screen = multiStreamScreen()
            val stateBefore = requireNotNull(screen.state).copy(streams = emptyList())
            val ctx = PlayAutoBindContext("Office PC", emptyList(), 0, 4)

            coordinator.showJoinPrompt("pc-1", "steam", ctx, stateBefore, v8Meta, activeStreams = 1)
            advanceUntilIdle()

            val prompt = requireNotNull(coordinator.pendingJoin.value)
            assertEquals("disp-live", prompt.activeDisplayId)
            assertFalse(prompt.canCreateVirtual)
            assertEquals(SeparateScreenReason.DRIVER_OUTDATED, prompt.separateScreenReason)
        }

    @Test
    fun `joinWatchTogether attaches with GAMEPAD_ONLY when physical pad present, auto-binds, and emits OpenPlaySurface`() =
        runTest {
            val screens = FakeScreenControlPort()
            val hub = FakeBindingOrchestrator()
            val endings = LocalEndingStore(scope = this, clockMs = { 100L })
            val coordinator = MultiStreamJoinCoordinator(screens, hub, endings, scope = this)
            val events = mutableListOf<PlayDomainEvent>()
            val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.events.collect(events::add) }

            val pad = AutoBindCandidate("pad-1", "DualSense", isPhysical = true, isDisconnecting = false, boundConnectionId = null)
            val ctx = PlayAutoBindContext("Office PC", listOf(pad), usedSlots = 0, maxSlots = 4)
            val screen = multiStreamScreen()
            coordinator.showJoinPrompt("pc-1", "steam", ctx, requireNotNull(screen.state), v8Meta, activeStreams = 1)
            coordinator.joinWatchTogether()
            advanceUntilIdle()

            val call = screens.createMultiStreamCalls.single()
            assertEquals("attach", call.displayTarget.mode)
            assertEquals("disp-1", call.displayTarget.displayId)
            assertEquals(InputControlMode.GAMEPAD_ONLY, call.requestedInputMode)
            assertNull(call.app)
            assertFalse(call.takeOver)
            assertEquals("pc-1", hub.bindings.value["pad-1"])
            assertNull(coordinator.pendingJoin.value)
            assertEquals(listOf(PlayDomainEvent.OpenPlaySurface("pc-1")), events)
            job.cancel()
        }

    @Test
    fun `virtual limit, encoder exhaustion, and generic failure settle cleanly without leaking state`() =
        runTest {
            val screens = FakeScreenControlPort()
            val hub = FakeBindingOrchestrator()
            val endings = LocalEndingStore(scope = this, clockMs = { 100L })
            val coordinator = MultiStreamJoinCoordinator(screens, hub, endings, scope = this)
            val events = mutableListOf<PlayDomainEvent>()
            val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.events.collect(events::add) }

            val ctx = PlayAutoBindContext("Office PC", emptyList(), 0, 4)
            val state = requireNotNull(multiStreamScreen().state)
            coordinator.showJoinPrompt("pc-1", "steam", ctx, state, v8Meta, activeStreams = 1)

            screens.createMultiStreamOutcome =
                MultiStreamCreateOutcome(ScreenResult.VIRTUAL_DISPLAY_LIMIT_REACHED, fallbackDisplayId = "disp-fallback")
            coordinator.joinCreateVirtualScreen(1920, 1080, 60, false)
            runCurrent()
            val updated = requireNotNull(coordinator.pendingJoin.value)
            assertTrue(updated.virtualLimitReached)
            assertFalse(updated.canCreateVirtual)
            assertEquals("disp-fallback", updated.fallbackDisplayId)

            screens.createMultiStreamOutcome = MultiStreamCreateOutcome(ScreenResult.ENCODER_CAPACITY_EXHAUSTED)
            coordinator.joinTakeOver()
            runCurrent()
            assertNull(coordinator.pendingJoin.value)
            assertEquals(PlayDomainEvent.ShowNotice(PlayDomainNotice.EncoderCapacityExhausted), events.last())

            screens.putScreen("pc-1", multiStreamScreen())
            screens.createMultiStreamOutcome = MultiStreamCreateOutcome(ScreenResult.UNREACHABLE)
            coordinator.onJoinActiveStream("pc-1", ctx)
            runCurrent()
            assertEquals(EndReason.VIEWER_FAILED, endings.activeFor("pc-1")?.reason)
            endings.clear("pc-1")
            job.cancel()
        }
}
