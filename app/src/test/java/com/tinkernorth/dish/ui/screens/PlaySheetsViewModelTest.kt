// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.LocalEndingStore
import com.tinkernorth.dish.composer.MultiStreamJoinCoordinator
import com.tinkernorth.dish.composer.PendingPlayOrigin
import com.tinkernorth.dish.composer.PlayAutoBindContext
import com.tinkernorth.dish.composer.PlayCardLinkState
import com.tinkernorth.dish.composer.PlayDomainNotice
import com.tinkernorth.dish.composer.PlayLaunchCoordinator
import com.tinkernorth.dish.core.model.ScreenResult
import com.tinkernorth.dish.fakes.FakeBindingOrchestrator
import com.tinkernorth.dish.fakes.FakeScreenControlPort
import com.tinkernorth.dish.fakes.FakeWakeOnLanPort
import com.tinkernorth.dish.ui.kit.DishMarkKind
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishTone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaySheetsViewModelTest {
    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun buildViewModel(
        scope: TestScope,
        screens: FakeScreenControlPort = FakeScreenControlPort(),
        hub: FakeBindingOrchestrator = FakeBindingOrchestrator(),
        wake: FakeWakeOnLanPort = FakeWakeOnLanPort(),
    ): PlaySheetsViewModel {
        val endings = LocalEndingStore(scope = scope, clockMs = { 1_000L })
        val join = MultiStreamJoinCoordinator(screens, hub, endings, scope)
        val launch = PlayLaunchCoordinator(screens, hub, endings, join, wake, scope, isTelevision = false)
        return PlaySheetsViewModel(launch)
    }

    @Test
    fun `sheet selections manage ShowOn picker, Cast Companion, and Stream Roster cleanly`() =
        runTest {
            val screens = FakeScreenControlPort()
            val vm = buildViewModel(this, screens = screens)

            vm.openShowOnPicker("pc-1")
            assertEquals("pc-1", vm.state.value.showOnPickerConnectionId)

            vm.openCastCompanion("pc-1")
            assertNull(vm.state.value.showOnPickerConnectionId)
            assertEquals("pc-1", vm.state.value.castCompanionConnectionId)

            vm.closeCastCompanion()
            assertNull(vm.state.value.castCompanionConnectionId)

            vm.openStreamRoster("pc-1")
            advanceUntilIdle()
            assertEquals("pc-1", vm.state.value.rosterConnectionId)
            assertEquals(listOf("pc-1"), screens.refreshRosterCalls)

            vm.closeStreamRoster()
            assertNull(vm.state.value.rosterConnectionId)
        }

    @Test
    fun `successful cast closes ShowOn picker while UNKNOWN_TARGET keeps picker open`() =
        runTest {
            val screens = FakeScreenControlPort()
            val vm = buildViewModel(this, screens = screens)
            val ctx = PlayAutoBindContext("Living Room PC", emptyList(), 0, 4)

            vm.openShowOnPicker("pc-1")
            screens.playOnCastResult = ScreenResult.UNKNOWN_TARGET
            vm.onShowOnCast("pc-1", "tv-gone", ctx, targetName = "Old TV")
            advanceUntilIdle()
            assertEquals("pc-1", vm.state.value.showOnPickerConnectionId)
            val removedCast =
                vm.state.value.removedCastTargets["pc-1"]
                    .orEmpty()
            assertTrue("tv-gone" in removedCast)

            screens.playOnCastResult = ScreenResult.DONE
            vm.onShowOnCast("pc-1", "tv-ok", ctx, targetName = "Main TV")
            advanceUntilIdle()
            assertNull(vm.state.value.showOnPickerConnectionId)
        }

    @Test
    fun `onNavigationChanged translates DishPlace into PlayOriginScope and PlayEventCopy maps all notices`() =
        runTest {
            val vm = buildViewModel(this)
            val ctx = PlayAutoBindContext("Desk PC", emptyList(), 0, 4)
            vm.onTileOrAppPlay("pc-1", "steam", PlayCardLinkState.CONNECTING, PendingPlayOrigin.Home, ctx)
            assertTrue("pc-1" in vm.state.value.pendingPlays)

            vm.onNavigationChanged(DishPlace.HOME, selectedConnectionId = null, editingBinding = false)
            assertTrue("pc-1" in vm.state.value.pendingPlays)

            vm.onNavigationChanged(DishPlace.SETTINGS, selectedConnectionId = null, editingBinding = false)
            assertTrue(
                vm.state.value.pendingPlays
                    .isEmpty(),
            )

            assertEquals(R.string.dish_waking_pc, playNoticeStringRes(PlayDomainNotice.WakingPc))
            assertEquals(R.string.cast_target_gone_s, playNoticeStringRes(PlayDomainNotice.CastTargetGone("TV")))
            assertEquals(R.string.cast_could_not_show_on_tv, playNoticeStringRes(PlayDomainNotice.CastCouldNotShowOnTv))
            assertEquals(R.string.multistream_encoder_shared_note, playNoticeStringRes(PlayDomainNotice.EncoderCapacityExhausted))
        }

    @Test
    fun `cancelWakePc clears active wake state for that host`() =
        runTest {
            val wake = FakeWakeOnLanPort()
            val vm = buildViewModel(this, wake = wake)

            vm.wakePc("pc-1", "AA:BB:CC:DD:EE:FF", "192.168.1.50")
            assertEquals(setOf("pc-1"), vm.wakingConnectionIds.value)

            vm.cancelWakePc("pc-1")
            assertEquals(emptySet<String>(), vm.wakingConnectionIds.value)
            assertEquals(listOf("pc-1"), wake.cancelledIds)
        }

    @Test
    fun `withWakeState shows waiting spinner and keeps PcDetailUi unchanged when idle`() {
        val base =
            PcDetailUi(
                id = "pc-1",
                name = "Desk PC",
                kindLabel = "Satellite",
                address = "192.168.1.50",
                status = DishStatusUi(DishMarkKind.DOT, DishTone.MUTED, "Offline"),
                sessionSummary = "Offline",
                pointerSummary = "",
                ownSlots = 0,
                otherSlots = 0,
                maxSlots = 4,
                showSlotMeter = false,
                boundControllerNames = emptyList(),
                canWakePc = true,
            )

        assertEquals(base, base.withWakeState("Waking PC…", isWaking = false))

        val waking = base.withWakeState("Waking PC…", isWaking = true)
        assertTrue(waking.isWakingPc)
        assertEquals(DishMarkKind.SPINNER, waking.status.mark)
        assertEquals(DishTone.PRIMARY, waking.status.tone)
        assertEquals("Waking PC…", waking.status.label)
    }
}
