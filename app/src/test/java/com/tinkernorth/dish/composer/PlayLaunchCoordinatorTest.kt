// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.EndedPart
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenResult
import com.tinkernorth.dish.core.model.ScreenSound
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.Viewing
import com.tinkernorth.dish.fakes.FakeBindingOrchestrator
import com.tinkernorth.dish.fakes.FakeScreenControlPort
import com.tinkernorth.dish.fakes.FakeWakeOnLanPort
import com.tinkernorth.dish.fakes.WakeRequest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayLaunchCoordinatorTest {
    private val desktop = ScreenApp(id = "desktop", kind = ScreenAppKind.DESKTOP, name = "Desktop", running = false)
    private val steam = ScreenApp(id = "steam", kind = ScreenAppKind.STEAM_BIG_PICTURE, name = "Steam Big Picture", running = false)
    private val granted = ScreenGrant(asked = true, granted = true)
    private val v6Features = HostFeatureSet.SATELLITE_DEFAULT.copy(protocolVersion = 6, screen = true, sound = true)

    private class Harness(
        scope: TestScope,
        initialTimeMs: Long = 10_000L,
        isTelevision: Boolean = false,
    ) {
        var nowMs = initialTimeMs
        val screens = FakeScreenControlPort()
        val hub = FakeBindingOrchestrator()
        val wake = FakeWakeOnLanPort()
        val endings = LocalEndingStore(scope = scope, clockMs = { nowMs })
        val multiStream = MultiStreamJoinCoordinator(screens, hub, endings, scope)
        val coordinator =
            PlayLaunchCoordinator(
                screenControl = screens,
                hub = hub,
                localEndings = endings,
                multiStreamJoin = multiStream,
                wakeOnLan = wake,
                scope = scope,
                isTelevision = isTelevision,
            )
    }

    private fun grantedState(
        video: ScreenPlace = ScreenPlace.Nowhere,
        audioRoute: SoundRoute = SoundRoute.WITH_THE_PICTURE,
    ): ScreenState =
        ScreenState(
            epoch = 1L,
            apps = listOf(desktop, steam),
            app = null,
            video = video,
            audio = ScreenSound(on = ScreenPlace.Nowhere, route = audioRoute),
        )

    private fun readyPcScreen(
        video: ScreenPlace = ScreenPlace.Nowhere,
        viewing: Viewing? = null,
        ended: EndedViewing? = null,
    ): PcScreen = PcScreen(grant = granted, state = grantedState(video = video), viewing = viewing, ended = ended)

    private fun padContext(
        pcName: String = "Living Room PC",
        pads: List<AutoBindCandidate> = emptyList(),
        usedSlots: Int = 0,
        maxSlots: Int = 4,
    ): PlayAutoBindContext = PlayAutoBindContext(pcName = pcName, candidates = pads, usedSlots = usedSlots, maxSlots = maxSlots)

    @Test
    fun `pending tile press on Not connected reconnects, waits, and plays once PC answers`() =
        runTest {
            val h = Harness(this)
            val events = mutableListOf<PlayDomainEvent>()
            val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { h.coordinator.events.collect(events::add) }

            h.coordinator.onTileOrAppPlay("pc-1", "steam", PlayCardLinkState.NOT_CONNECTED, PendingPlayOrigin.Home, padContext())
            assertTrue("pc-1" in h.coordinator.state.value.pendingPlays)
            assertEquals(listOf("pc-1"), h.hub.reconnectCalls)
            assertTrue(h.screens.playCalls.isEmpty())

            h.coordinator.onTileOrAppPlay("pc-1", "desktop", PlayCardLinkState.CONNECTING, PendingPlayOrigin.Home, padContext())
            val pendingPlay = h.coordinator.state.value.pendingPlays["pc-1"]
            assertEquals("desktop", pendingPlay?.appId)
            assertEquals(1, h.hub.reconnectCalls.size)

            val pcScreen = readyPcScreen(video = ScreenPlace.Nowhere)
            h.screens.putScreen("pc-1", pcScreen)
            h.screens.screenAfterPlayById["pc-1"] =
                readyPcScreen(
                    video = ScreenPlace.Here,
                    viewing = Viewing(streamId = 1L, picture = StreamVideo(VideoCodec.H264, 1920, 1080, 60), sound = true),
                )

            h.coordinator.reconcilePendingPlays(
                linkStates = mapOf("pc-1" to PlayCardLinkState.ONLINE),
                screens = mapOf("pc-1" to pcScreen),
                hostFeatures = mapOf("pc-1" to v6Features),
                bindContextFor = { padContext() },
            )
            advanceUntilIdle()

            assertFalse("pc-1" in h.coordinator.state.value.pendingPlays)
            assertEquals(listOf("pc-1" to "desktop"), h.screens.playCalls)
            assertEquals(listOf(PlayDomainEvent.OpenPlaySurface("pc-1")), events)
            job.cancel()
        }

    @Test
    fun `pending tile press clears on failure, refusal, leaving origin scope, and leaving foreground`() =
        runTest {
            val h = Harness(this)

            h.coordinator.onTileOrAppPlay("pc-1", "steam", PlayCardLinkState.NOT_CONNECTED, PendingPlayOrigin.Home, padContext())
            h.coordinator.reconcilePendingPlays(
                linkStates = mapOf("pc-1" to PlayCardLinkState.CONNECTION_LOST),
                screens = emptyMap(),
                hostFeatures = emptyMap(),
                bindContextFor = { padContext() },
            )
            assertTrue(
                h.coordinator.state.value.pendingPlays
                    .isEmpty(),
            )

            h.coordinator.onTileOrAppPlay("pc-1", "steam", PlayCardLinkState.CONNECTING, PendingPlayOrigin.Home, padContext())
            h.coordinator.reconcilePendingPlays(
                linkStates = mapOf("pc-1" to PlayCardLinkState.ONLINE),
                screens = mapOf("pc-1" to PcScreen(grant = ScreenGrant(asked = true, granted = false, denyReason = "off"))),
                hostFeatures = mapOf("pc-1" to v6Features),
                bindContextFor = { padContext() },
            )
            assertTrue(
                h.coordinator.state.value.pendingPlays
                    .isEmpty(),
            )

            h.coordinator.onTileOrAppPlay("pc-1", "steam", PlayCardLinkState.CONNECTING, PendingPlayOrigin.Home, padContext())
            h.coordinator.onNavigationChanged(PlayOriginScope.PC_DETAIL, selectedConnectionId = null, editingBinding = false)
            assertTrue(
                h.coordinator.state.value.pendingPlays
                    .isEmpty(),
            )

            h.coordinator.onTileOrAppPlay("pc-1", "steam", PlayCardLinkState.CONNECTING, PendingPlayOrigin.PcDetail("pc-1"), padContext())
            h.coordinator.onNavigationChanged(PlayOriginScope.PC_DETAIL, selectedConnectionId = "pc-1", editingBinding = false)
            assertTrue("pc-1" in h.coordinator.state.value.pendingPlays)
            h.coordinator.onNavigationChanged(PlayOriginScope.PC_DETAIL, selectedConnectionId = "pc-2", editingBinding = false)
            assertTrue(
                h.coordinator.state.value.pendingPlays
                    .isEmpty(),
            )

            h.coordinator.onTileOrAppPlay("pc-1", "steam", PlayCardLinkState.CONNECTING, PendingPlayOrigin.Home, padContext())
            h.coordinator.onAppLeftForeground()
            assertTrue(
                h.coordinator.state.value.pendingPlays
                    .isEmpty(),
            )
        }

    @Test
    fun `playing binds unbound physical pads, suppresses Undo when opening here, and emits Undo when staying on TV`() =
        runTest {
            val h = Harness(this)
            val events = mutableListOf<PlayDomainEvent>()
            val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { h.coordinator.events.collect(events::add) }
            val pad1 = AutoBindCandidate("pad-1", "DualSense", isPhysical = true, isDisconnecting = false, boundConnectionId = null)

            h.screens.putScreen("pc-1", readyPcScreen(video = ScreenPlace.Nowhere))
            h.screens.screenAfterPlayById["pc-1"] =
                readyPcScreen(
                    video = ScreenPlace.Here,
                    viewing = Viewing(streamId = 1L, picture = StreamVideo(VideoCodec.H264, 1920, 1080, 60), sound = true),
                )
            h.coordinator.onTileOrAppPlay(
                "pc-1",
                "steam",
                PlayCardLinkState.ONLINE,
                PendingPlayOrigin.Home,
                padContext(pads = listOf(pad1)),
            )
            advanceUntilIdle()
            assertEquals("pc-1", h.hub.bindings.value["pad-1"])
            assertEquals(listOf(PlayDomainEvent.OpenPlaySurface("pc-1")), events)

            events.clear()
            val pad2 = AutoBindCandidate("pad-2", "Xbox Pad", isPhysical = true, isDisconnecting = false, boundConnectionId = null)
            h.screens.putScreen(
                "pc-2",
                readyPcScreen(video = ScreenPlace.Cast(target = "tv-1", name = "Living Room TV", sentBySelf = true)),
            )
            h.coordinator.onTileOrAppPlay(
                "pc-2",
                "steam",
                PlayCardLinkState.ONLINE,
                PendingPlayOrigin.Home,
                padContext(pads = listOf(pad2)),
            )
            advanceUntilIdle()
            assertEquals("pc-2", h.hub.bindings.value["pad-2"])
            val undoEvent = events.single() as PlayDomainEvent.AutoBoundControllers
            assertEquals(listOf("pad-2"), undoEvent.token.boundSlots.map { it.slotId })
            val boundType =
                undoEvent.token.boundSlots
                    .single()
                    .controllerType
            assertEquals(CONTROLLER_TYPE_XBOX, boundType)

            h.coordinator.undoAutoBind(undoEvent.token)
            assertNull(h.hub.bindings.value["pad-2"])
            assertEquals("pc-1", h.hub.bindings.value["pad-1"])
            job.cancel()
        }

    @Test
    fun `local endings map UNKNOWN_APP and NO_DECODER, expire without composition mutation, and clear on next play`() =
        runTest {
            val h = Harness(this, initialTimeMs = 1_000L)
            h.screens.putScreen("pc-1", readyPcScreen(video = ScreenPlace.Nowhere))

            h.screens.playResult = ScreenResult.UNKNOWN_APP
            h.coordinator.onTileOrAppPlay("pc-1", "steam", PlayCardLinkState.ONLINE, PendingPlayOrigin.Home, padContext())
            runCurrent()
            assertEquals(EndReason.LAUNCH_FAILED, h.endings.activeFor("pc-1")?.reason)

            h.nowMs += LOCAL_ENDING_TTL_MS + 1L
            assertNull(h.endings.activeFor("pc-1"))
            assertTrue("pc-1" in h.coordinator.localEndingsFlow.value)
            advanceTimeBy(LOCAL_ENDING_TTL_MS + 1L)
            runCurrent()
            assertFalse("pc-1" in h.coordinator.localEndingsFlow.value)

            h.screens.showHereResult = ScreenResult.NO_DECODER
            h.coordinator.onShowHere("pc-1", padContext())
            runCurrent()
            assertEquals(EndReason.VIEWER_FAILED, h.endings.activeFor("pc-1")?.reason)

            h.screens.playResult = ScreenResult.DONE
            h.coordinator.onTileOrAppPlay("pc-1", "desktop", PlayCardLinkState.ONLINE, PendingPlayOrigin.Home, padContext())
            runCurrent()
            assertNull(h.endings.activeFor("pc-1"))
        }

    @Test
    fun `auto-bind does not mutate bindings on failures, and wakePc emits notice and delegates to WakeOnLanPort`() =
        runTest {
            val h = Harness(this)
            val events = mutableListOf<PlayDomainEvent>()
            val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { h.coordinator.events.collect(events::add) }
            val pad = AutoBindCandidate("pad-1", "DualSense", isPhysical = true, isDisconnecting = false, boundConnectionId = null)
            h.screens.putScreen("pc-1", readyPcScreen(video = ScreenPlace.Nowhere))

            h.screens.playResult = ScreenResult.UNKNOWN_APP
            h.coordinator.onTileOrAppPlay(
                "pc-1",
                "gone",
                PlayCardLinkState.ONLINE,
                PendingPlayOrigin.Home,
                padContext(pads = listOf(pad)),
            )
            runCurrent()
            assertTrue(
                h.hub.bindings.value
                    .isEmpty(),
            )

            h.screens.showHereResult = ScreenResult.NO_VIEWER
            h.coordinator.onShowHere("pc-1", padContext(pads = listOf(pad)))
            runCurrent()
            assertTrue(
                h.hub.bindings.value
                    .isEmpty(),
            )

            h.screens.playOnCastResult = ScreenResult.UNKNOWN_TARGET
            h.coordinator.onShowOnCast("pc-1", "tv-gone", padContext(pads = listOf(pad)), targetName = "Bedroom TV")
            runCurrent()
            assertTrue(
                h.hub.bindings.value
                    .isEmpty(),
            )
            val removedTargets =
                h.coordinator.state.value.removedCastTargets["pc-1"]
                    .orEmpty()
            assertTrue("tv-gone" in removedTargets)
            assertEquals(PlayDomainEvent.ShowNotice(PlayDomainNotice.CastTargetGone("Bedroom TV")), events.last())

            h.coordinator.wakePc("pc-1", "AA:BB:CC:DD:EE:FF", "192.168.1.50")
            assertEquals(listOf(WakeRequest("pc-1", "AA:BB:CC:DD:EE:FF", "192.168.1.50")), h.wake.requests)
            assertEquals(PlayDomainEvent.ShowNotice(PlayDomainNotice.WakingPc), events.last())

            h.screens.takeTheSoundHereResult = ScreenResult.NOTHING_PLAYABLE
            h.coordinator.onSoundHereToggle("pc-1", currentlyOn = false)
            runCurrent()
            assertEquals(PlayDomainEvent.ShowSoundFailed, events.last())

            val soundEnded = EndedViewing(reason = EndReason.TAKEN_OVER, what = EndedPart.SOUND, app = null, epoch = 4L)
            h.coordinator.flushSoundEndedMessagesWhileInView(mapOf("pc-1" to readyPcScreen(ended = soundEnded)))
            assertEquals(listOf("pc-1"), h.screens.acknowledgeTheEndCalls)
            assertEquals(PlayDomainEvent.ShowSoundEnded(SoundEndedMessage.ANOTHER_DEVICE_TOOK_THE_SOUND), events.last())

            h.endings.clear("pc-1")
            job.cancel()
        }

    @Test
    fun `events channel buffers OpenPlaySurface when launch completes with zero active collectors`() =
        runTest {
            val h = Harness(this)
            h.screens.putScreen("pc-1", readyPcScreen(video = ScreenPlace.Nowhere))
            h.screens.screenAfterPlayById["pc-1"] =
                readyPcScreen(
                    video = ScreenPlace.Here,
                    viewing = Viewing(streamId = 1L, picture = StreamVideo(VideoCodec.H264, 1920, 1080, 60), sound = true),
                )

            // Launch while no collector is attached (simulating MainActivity mid-rotation).
            h.coordinator.onTileOrAppPlay(
                connectionId = "pc-1",
                appId = "steam",
                linkState = PlayCardLinkState.ONLINE,
                origin = PendingPlayOrigin.Home,
                bindContext = padContext(),
            )
            advanceUntilIdle()

            // Subscribing afterwards must still deliver the buffered OpenPlaySurface event.
            val events = mutableListOf<PlayDomainEvent>()
            val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { h.coordinator.events.collect(events::add) }
            advanceUntilIdle()

            assertEquals(listOf(PlayDomainEvent.OpenPlaySurface("pc-1")), events)
            job.cancel()
        }
}
