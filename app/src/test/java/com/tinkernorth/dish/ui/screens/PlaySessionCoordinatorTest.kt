// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.composer.AutoBindCandidate
import com.tinkernorth.dish.composer.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.PlayCardLinkState
import com.tinkernorth.dish.composer.SoundEndedMessage
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.EndedPart
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenSound
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.PcScreenStore
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ScreenResult
import com.tinkernorth.dish.source.screen.Viewing
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaySessionCoordinatorTest {
    private val desktop = ScreenApp(id = "desktop", kind = ScreenAppKind.DESKTOP, name = "Desktop", running = false)
    private val steam = ScreenApp(id = "steam", kind = ScreenAppKind.STEAM_BIG_PICTURE, name = "Steam Big Picture", running = false)
    private val granted = ScreenGrant(asked = true, granted = true)
    private val v6Features = HostFeatureSet.SATELLITE_DEFAULT.copy(protocolVersion = 6, screen = true, sound = true)

    private class Harness(
        scope: TestScope,
        initialTimeMs: Long = 10_000L,
    ) {
        var nowMs = initialTimeMs
        val store = PcScreenStore()
        val bindings = MutableStateFlow<Map<String, String>>(emptyMap())
        val satTypes = MutableStateFlow<Map<Pair<String, String>, Int>>(emptyMap())

        val screenController: ScreenController =
            mockk(relaxed = true) {
                every { screens } returns store
                coEvery { play(any(), any()) } returns ScreenResult.DONE
                coEvery { showHere(any()) } returns ScreenResult.DONE
                coEvery { playOnCast(any(), any()) } returns ScreenResult.DONE
                coEvery { takeTheSoundHere(any()) } returns ScreenResult.DONE
                coEvery { giveTheSoundBack(any()) } returns ScreenResult.DONE
                coEvery { silenceTheSound(any()) } returns ScreenResult.DONE
                coEvery { stopThePicture(any()) } returns ScreenResult.DONE
                coEvery { closeApp(any(), any()) } returns ScreenResult.DONE
            }

        val hub: ConnectionCoordinator =
            mockk(relaxed = true) {
                every { this@mockk.bindings } returns this@Harness.bindings
                every { this@mockk.satTypes } returns this@Harness.satTypes
                every { bind(any(), any(), any()) } answers {
                    val slotId = firstArg<String>()
                    val pcId = secondArg<String>()
                    this@Harness.bindings.value = this@Harness.bindings.value + (slotId to pcId)
                    true
                }
                every { unbind(any()) } answers {
                    val slotId = firstArg<String>()
                    this@Harness.bindings.value = this@Harness.bindings.value - slotId
                }
            }

        val coordinator =
            PlaySessionCoordinator(
                screenController = screenController,
                hub = hub,
                scope = scope,
                clockMs = { nowMs },
            )

        fun putScreen(
            id: String,
            screen: PcScreen,
        ) {
            store.update(id, screen.grant) { screen }
        }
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
    ): PcScreen =
        PcScreen(
            grant = granted,
            state = grantedState(video = video),
            viewing = viewing,
            ended = ended,
        )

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
            val events = mutableListOf<PlayUiEvent>()
            val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { h.coordinator.events.collect(events::add) }

            h.coordinator.onTileOrAppPlay(
                connectionId = "pc-1",
                appId = "steam",
                linkState = PlayCardLinkState.NOT_CONNECTED,
                origin = PendingPlayOrigin.Home,
                bindContext = padContext(),
            )
            assertTrue("pc-1" in h.coordinator.state.value.pendingPlays)
            verify(exactly = 1) { h.hub.reconnectForThePerson("pc-1") }
            coVerify(exactly = 0) { h.screenController.play(any(), any()) }

            h.coordinator.onTileOrAppPlay(
                connectionId = "pc-1",
                appId = "desktop",
                linkState = PlayCardLinkState.CONNECTING,
                origin = PendingPlayOrigin.Home,
                bindContext = padContext(),
            )
            assertEquals(
                "desktop",
                h.coordinator.state.value.pendingPlays["pc-1"]
                    ?.appId,
            )
            verify(exactly = 1) { h.hub.reconnectForThePerson("pc-1") }

            val pcScreen = readyPcScreen(video = ScreenPlace.Nowhere)
            h.putScreen("pc-1", pcScreen)
            coEvery { h.screenController.play("pc-1", "desktop") } answers {
                h.putScreen(
                    "pc-1",
                    readyPcScreen(
                        video = ScreenPlace.Here,
                        viewing = Viewing(streamId = 1L, picture = StreamVideo(VideoCodec.H264, 1920, 1080, 60), sound = true),
                    ),
                )
                ScreenResult.DONE
            }

            h.coordinator.reconcilePendingPlays(
                linkStates = mapOf("pc-1" to PlayCardLinkState.ONLINE),
                screens = mapOf("pc-1" to pcScreen),
                hostFeatures = mapOf("pc-1" to v6Features),
                bindContextFor = { padContext() },
            )
            advanceUntilIdle()

            assertFalse("pc-1" in h.coordinator.state.value.pendingPlays)
            coVerify(exactly = 1) { h.screenController.play("pc-1", "desktop") }
            assertEquals(listOf(PlayUiEvent.OpenPlaySurface("pc-1")), events)
            job.cancel()
        }

    @Test
    fun `pending tile press is forgotten on failure, refusal, leaving Home or PC detail, and leaving Dish`() =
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
                screens =
                    mapOf(
                        "pc-1" to
                            PcScreen(grant = ScreenGrant(asked = true, granted = false, denyReason = ScreenGrant.DENY_DISABLED_BY_HOST)),
                    ),
                hostFeatures = mapOf("pc-1" to v6Features),
                bindContextFor = { padContext() },
            )
            assertTrue(
                h.coordinator.state.value.pendingPlays
                    .isEmpty(),
            )

            h.coordinator.onTileOrAppPlay("pc-1", "steam", PlayCardLinkState.CONNECTING, PendingPlayOrigin.Home, padContext())
            h.coordinator.onNavigationChanged(DishPlace.CONNECTIONS, selectedConnectionId = null, editingBinding = false)
            assertTrue(
                h.coordinator.state.value.pendingPlays
                    .isEmpty(),
            )

            h.coordinator.onTileOrAppPlay(
                "pc-1",
                "steam",
                PlayCardLinkState.CONNECTING,
                PendingPlayOrigin.PcDetail("pc-1"),
                padContext(),
            )
            h.coordinator.onNavigationChanged(DishPlace.CONNECTIONS, selectedConnectionId = "pc-1", editingBinding = false)
            assertTrue("pc-1" in h.coordinator.state.value.pendingPlays)
            h.coordinator.onNavigationChanged(DishPlace.CONNECTIONS, selectedConnectionId = "pc-2", editingBinding = false)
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
    fun `playing binds unbound physical pads, suppresses Undo when play surface opens here, and shows Undo when staying on TV`() =
        runTest {
            val h = Harness(this)
            val events = mutableListOf<PlayUiEvent>()
            val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { h.coordinator.events.collect(events::add) }
            val pad1 = AutoBindCandidate("pad-1", "DualSense", isPhysical = true, isDisconnecting = false, boundConnectionId = null)

            h.putScreen("pc-1", readyPcScreen(video = ScreenPlace.Nowhere))
            coEvery { h.screenController.play("pc-1", "steam") } answers {
                h.putScreen(
                    "pc-1",
                    readyPcScreen(
                        video = ScreenPlace.Here,
                        viewing = Viewing(streamId = 1L, picture = StreamVideo(VideoCodec.H264, 1920, 1080, 60), sound = true),
                    ),
                )
                ScreenResult.DONE
            }
            h.coordinator.onTileOrAppPlay(
                "pc-1",
                "steam",
                PlayCardLinkState.ONLINE,
                PendingPlayOrigin.Home,
                padContext(pads = listOf(pad1)),
            )
            advanceUntilIdle()
            assertEquals("pc-1", h.bindings.value["pad-1"])
            assertEquals(listOf(PlayUiEvent.OpenPlaySurface("pc-1")), events)

            events.clear()
            val pad2 = AutoBindCandidate("pad-2", "Xbox Pad", isPhysical = true, isDisconnecting = false, boundConnectionId = null)
            h.putScreen(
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
            assertEquals("pc-2", h.bindings.value["pad-2"])
            val undoEvent = events.single() as PlayUiEvent.AutoBoundControllers
            assertEquals(listOf("pad-2"), undoEvent.token.boundSlots.map { it.slotId })
            assertEquals(
                CONTROLLER_TYPE_XBOX,
                undoEvent.token.boundSlots
                    .single()
                    .controllerType,
            )

            h.coordinator.undoAutoBind(undoEvent.token)
            assertNull(h.bindings.value["pad-2"])
            assertEquals("pc-1", h.bindings.value["pad-1"])
            job.cancel()
        }

    @Test
    fun `local endings map UNKNOWN_APP and NO_DECODER, expire via timer without composition mutation, and clear on next play`() =
        runTest {
            val h = Harness(this, initialTimeMs = 1_000L)
            h.putScreen("pc-1", readyPcScreen(video = ScreenPlace.Nowhere))

            coEvery { h.screenController.play("pc-1", "steam") } returns ScreenResult.UNKNOWN_APP
            h.coordinator.onTileOrAppPlay("pc-1", "steam", PlayCardLinkState.ONLINE, PendingPlayOrigin.Home, padContext())
            runCurrent()
            assertEquals(EndReason.LAUNCH_FAILED, h.coordinator.activeLocalEndingFor("pc-1")?.reason)
            assertTrue("pc-1" in h.coordinator.state.value.localEndings)

            // Advancing clock past TTL makes activeLocalEndingFor return null purely (without mutating state),
            // and the scheduled timer prunes _state outside composition.
            h.nowMs += LOCAL_ENDING_TTL_MS + 1L
            assertNull(h.coordinator.activeLocalEndingFor("pc-1"))
            assertTrue("pc-1" in h.coordinator.state.value.localEndings)
            advanceTimeBy(LOCAL_ENDING_TTL_MS + 1L)
            runCurrent()
            assertFalse("pc-1" in h.coordinator.state.value.localEndings)

            coEvery { h.screenController.showHere("pc-1") } returns ScreenResult.NO_DECODER
            h.coordinator.onShowHere("pc-1", padContext())
            runCurrent()
            assertEquals(EndReason.VIEWER_FAILED, h.coordinator.activeLocalEndingFor("pc-1")?.reason)

            coEvery { h.screenController.play("pc-1", "desktop") } returns ScreenResult.DONE
            h.coordinator.onTileOrAppPlay("pc-1", "desktop", PlayCardLinkState.ONLINE, PendingPlayOrigin.Home, padContext())
            runCurrent()
            assertNull(h.coordinator.activeLocalEndingFor("pc-1"))
        }

    @Test
    fun `auto-bind does not mutate bindings when play, showHere, or playOnCast fails`() =
        runTest {
            val h = Harness(this)
            val pad = AutoBindCandidate("pad-1", "DualSense", isPhysical = true, isDisconnecting = false, boundConnectionId = null)
            h.putScreen("pc-1", readyPcScreen(video = ScreenPlace.Nowhere))

            coEvery { h.screenController.play("pc-1", "gone") } returns ScreenResult.UNKNOWN_APP
            h.coordinator.onTileOrAppPlay(
                "pc-1",
                "gone",
                PlayCardLinkState.ONLINE,
                PendingPlayOrigin.Home,
                padContext(pads = listOf(pad)),
            )
            runCurrent()
            assertTrue(h.bindings.value.isEmpty())

            coEvery { h.screenController.showHere("pc-1") } returns ScreenResult.NO_VIEWER
            h.coordinator.onShowHere("pc-1", padContext(pads = listOf(pad)))
            runCurrent()
            assertTrue(h.bindings.value.isEmpty())

            coEvery { h.screenController.playOnCast("pc-1", "tv-gone") } returns ScreenResult.UNKNOWN_TARGET
            h.coordinator.onShowOnCast("pc-1", "tv-gone", padContext(pads = listOf(pad)))
            runCurrent()
            assertTrue(h.bindings.value.isEmpty())

            // Cancel any pending local-ending expiry timer cleanly.
            h.coordinator.onTileOrAppPlay(
                "pc-1",
                "desktop",
                PlayCardLinkState.ONLINE,
                PendingPlayOrigin.Home,
                padContext(),
            )
            advanceUntilIdle()
        }

    @Test
    fun `UNKNOWN_TARGET removes cast TV from picker and sound failures and endings emit events`() =
        runTest {
            val h = Harness(this)
            val events = mutableListOf<PlayUiEvent>()
            val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { h.coordinator.events.collect(events::add) }

            h.coordinator.openShowOnPicker("pc-1")
            assertEquals("pc-1", h.coordinator.state.value.showOnPickerConnectionId)

            coEvery { h.screenController.playOnCast("pc-1", "tv-gone") } returns ScreenResult.UNKNOWN_TARGET
            h.coordinator.onShowOnCast("pc-1", "tv-gone", padContext())
            advanceUntilIdle()
            assertEquals("pc-1", h.coordinator.state.value.showOnPickerConnectionId)
            assertTrue(
                "tv-gone" in
                    h.coordinator.state.value.removedCastTargets["pc-1"]
                        .orEmpty(),
            )

            coEvery { h.screenController.takeTheSoundHere("pc-1") } returns ScreenResult.NOTHING_PLAYABLE
            h.coordinator.onSoundHereToggle("pc-1", currentlyOn = false)
            advanceUntilIdle()
            assertEquals(PlayUiEvent.ShowSoundFailed, events.last())

            val soundEnded = EndedViewing(reason = EndReason.TAKEN_OVER, what = EndedPart.SOUND, app = null, epoch = 4L)
            h.coordinator.flushSoundEndedMessagesWhileInView(mapOf("pc-1" to readyPcScreen(ended = soundEnded)))
            advanceUntilIdle()
            verify(exactly = 1) { h.screenController.acknowledgeTheEnd("pc-1") }
            val endedEvent = events.last() as? PlayUiEvent.ShowSoundEnded
            assertNotNull(endedEvent)
            assertEquals(SoundEndedMessage.ANOTHER_DEVICE_TOOK_THE_SOUND, endedEvent?.message)
            job.cancel()
        }
}
