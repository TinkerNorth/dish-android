// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import android.view.Surface
import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.CastTargets
import com.tinkernorth.dish.core.model.CurrentApp
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.MediaCipher
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenPutDto
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.repository.RememberedScreenGrant
import com.tinkernorth.dish.repository.RememberedScreenGrantRepository
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatellitePeer
import com.tinkernorth.dish.source.connection.SatelliteScreenApi
import com.tinkernorth.dish.source.store.SatelliteScreenFacts
import com.tinkernorth.dish.source.store.ScreenAccess
import com.tinkernorth.dish.source.store.ScreenGrantStore
import com.tinkernorth.dish.source.store.ScreenNoticeStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

private const val PC = "satellite:m1"
private const val HANDLE = 5
private const val PORT = 50_734

private val GRANTED = ScreenAccess(HANDLE, ScreenGrant(asked = true, granted = true))

// A viewer that records what it was told and reports the phase a test gives it.
private class FakeViewer : ScreenViewer {
    override val port = PORT
    val opened = mutableListOf<ViewerOffer>()
    val sounds = mutableListOf<Boolean>()
    var shownOn: Surface? = null
    var status = ViewerStatus(ViewerPhase.OPENING)
    var opens = true
    var closed = false

    override fun open(offer: ViewerOffer): Boolean {
        opened += offer
        status = ViewerStatus(ViewerPhase.OPENING)
        return opens
    }

    override fun setSound(on: Boolean) {
        sounds += on
    }

    override fun setSurface(surface: Surface?) {
        shownOn = surface
    }

    override fun status(): ViewerStatus = status

    override fun close() {
        closed = true
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ScreenControllerTest {
    private val scope = TestScope(UnconfinedTestDispatcher())
    private val api = mockk<SatelliteScreenApi>()
    private val grants = ScreenGrantStore()
    private val notices = ScreenNoticeStore()
    private val native = mockk<ControllerRepository>(relaxed = true)
    private var gateOpen = true
    private val bound = mutableListOf<FakeViewer>()
    private var socketBinds = true
    private val viewers =
        mockk<ScreenViewers> {
            every { hasHardwareAes } returns true
            every { bind() } answers { if (socketBinds) FakeViewer().also(bound::add) else null }
        }
    private var decoders = listOf(DecoderFacts("hw.avc", VideoCodec.H264, true, 1920, 1080, 60))
    private val device =
        mockk<ViewerDeviceSource> {
            every { panel() } returns PanelFacts(1920, 1080, 60)
            every { decoders(any()) } answers { decoders }
            every { link() } returns ViewerLink.WIFI
        }
    private val peer = SatellitePeer(DiscoveredServer("Pc", "10.0.0.5", 9876), "dev", "proof", ByteArray(32))
    private val satellites = mockk<SatelliteConnectionManager> { every { peerFor(PC) } returns peer }
    private val screens = PcScreenStore()
    private val remembered = RememberedScreenGrantRepository(mapBackedPrefs().first, Json)
    private val facts = SatelliteScreenFacts({ gateOpen }, grants, notices)
    private val controller =
        ScreenController(api, facts, viewers, device, satellites, native, scope, screens, remembered)

    private val puts = mutableListOf<ScreenPutDto>()

    private fun stream(
        id: Long,
        sound: Boolean = true,
    ) = ScreenStream(
        id = id,
        port = 9880,
        saltHex = "00".repeat(16),
        cipher = MediaCipher.AES_256_GCM,
        video = StreamVideo(VideoCodec.H264, 1280, 720, 60),
        hasSound = sound,
        reportEveryFrames = 1,
        maxFrameBytes = 1_000_000,
    )

    private fun idle(epoch: Long) = ScreenState(epoch)

    private fun viewingState(
        epoch: Long,
        stream: ScreenStream,
    ) = ScreenState(
        epoch = epoch,
        app = CurrentApp("desktop", starting = false),
        video = ScreenPlace.Here,
        audio = if (stream.hasSound) ScreenPlace.Here else ScreenPlace.AnotherDevice,
        stream = stream,
    )

    private fun hostSays(state: ScreenState) {
        coEvery { api.read(PC) } returns ScreenAnswer.Ok(state)
    }

    private fun writesAnswer(answer: ScreenAnswer<ScreenState>) {
        coEvery { api.write(PC, capture(puts)) } returns answer
    }

    private fun run(block: suspend TestScope.() -> Unit) =
        runTest(scope.testScheduler) {
            try {
                scope.block()
            } finally {
                scope.coroutineContext.job.cancelChildren()
            }
        }

    private fun grantAccess() {
        controller.start()
        grants.setAccess(PC, GRANTED)
    }

    private suspend fun playStream(id: Long): FakeViewer {
        hostSays(idle(1))
        grantAccess()
        writesAnswer(ScreenAnswer.Ok(viewingState(2, stream(id))))
        assertEquals(ScreenResult.DONE, controller.playHere(PC, "desktop"))
        return bound.single()
    }

    @Test
    fun `below the gate nothing is ever read`() =
        run {
            gateOpen = false
            grantAccess()
            coVerify(exactly = 0) { api.read(any()) }
            assertEquals(emptyMap<String, PcScreen>(), screens.state.value)
            assertEquals(ScreenResult.NOT_GRANTED, controller.playHere(PC, "desktop"))
        }

    @Test
    fun `a grant is followed by one read, and the heartbeat then names its epoch`() =
        run {
            hostSays(idle(41))
            grantAccess()
            coVerify(exactly = 1) { api.read(PC) }
            assertEquals(41L, screens.screenOf(PC)?.state?.epoch)
            verify { native.setScreenEpoch(HANDLE, true, 41) }
        }

    @Test
    fun `a notice is read once when its epoch is news and not at all when it is not`() =
        run {
            hostSays(idle(41))
            grantAccess()
            notices.note(HANDLE, 41)
            coVerify(exactly = 1) { api.read(PC) }
            hostSays(idle(42))
            notices.note(HANDLE, 42)
            coVerify(exactly = 2) { api.read(PC) }
            assertEquals(42L, screens.screenOf(PC)?.state?.epoch)
        }

    @Test
    fun `an unanswered read is tried again, a denied one waits for the grant's news`() =
        run {
            coEvery { api.read(PC) } returnsMany listOf(ScreenAnswer.Unreachable, ScreenAnswer.NotGranted)
            grantAccess()
            testScheduler.advanceTimeBy(PcScreenSession.READ_RETRY_MS * 5)
            coVerify(exactly = 2) { api.read(PC) }
        }

    @Test
    fun `a denial is stored with its reason and nothing is read`() =
        run {
            controller.start()
            val denied = ScreenGrant(asked = true, denyReason = "disabledByHost")
            grants.setAccess(PC, ScreenAccess(HANDLE, denied))
            assertEquals(PcScreen(denied), screens.screenOf(PC))
            coVerify(exactly = 0) { api.read(any()) }
        }

    @Test
    fun `playing here binds first, describes this device and opens what it is offered`() =
        run {
            val surface = mockk<Surface>()
            hostSays(idle(1))
            grantAccess()
            controller.setSurface(PC, surface)
            writesAnswer(ScreenAnswer.Ok(viewingState(2, stream(7))))
            assertEquals(ScreenResult.DONE, controller.playHere(PC, "desktop"))

            val put = puts.single()
            assertEquals(PORT, put.viewer?.port)
            assertEquals(listOf("aes256gcm", "chacha20poly1305"), put.viewer?.aead)
            assertNull(put.keep)
            val viewer = bound.single()
            assertSame(surface, viewer.shownOn)
            val offer = viewer.opened.single()
            assertEquals("10.0.0.5", offer.hostIp)
            assertEquals("hw.avc", offer.decoderName)
            assertEquals(7L, screens.screenOf(PC)?.viewing?.streamId)
        }

    @Test
    fun `a write that leaves this device viewing keeps its stream`() =
        run {
            val viewer = playStream(7)
            writesAnswer(ScreenAnswer.Ok(viewingState(3, stream(7, sound = false))))
            controller.playHere(PC, "playnite")
            assertEquals(7L, puts.last().keep)
            assertEquals(1, viewer.opened.size)
            assertEquals(listOf(false), viewer.sounds)
            assertEquals(false, screens.screenOf(PC)?.viewing?.sound)
        }

    @Test
    fun `a picture that joins a stream of sound alone gets a stream of its own`() =
        run {
            hostSays(idle(1))
            grantAccess()
            val soundOnly = viewingState(2, stream(7).copy(video = null)).copy(video = ScreenPlace.Nowhere)
            writesAnswer(ScreenAnswer.Ok(soundOnly))
            assertEquals(ScreenResult.DONE, controller.takeTheSoundHere(PC))
            writesAnswer(ScreenAnswer.Ok(viewingState(3, stream(8))))
            assertEquals(ScreenResult.DONE, controller.playHere(PC, "desktop"))
            assertNull(puts.last().keep)
            assertEquals(listOf(7L, 8L), bound.single().opened.map { it.stream.id })
            assertEquals(
                1280,
                screens
                    .screenOf(PC)
                    ?.viewing
                    ?.picture
                    ?.width,
            )
        }

    @Test
    fun `a PC that can serve nothing this device plays says so and may be asked again`() =
        run {
            hostSays(idle(1))
            grantAccess()
            writesAnswer(ScreenAnswer.NothingPlayable)
            assertEquals(ScreenResult.NOTHING_PLAYABLE, controller.playHere(PC, "desktop"))
            assertEquals(true, bound.single().closed)
            writesAnswer(ScreenAnswer.Ok(viewingState(2, stream(7))))
            assertEquals(ScreenResult.DONE, controller.playHere(PC, "desktop"))
        }

    @Test
    fun `stopping the picture closes the viewer and names no viewer`() =
        run {
            val viewer = playStream(7)
            writesAnswer(ScreenAnswer.Ok(idle(3)))
            assertEquals(ScreenResult.DONE, controller.stopThePicture(PC))
            assertNull(puts.last().viewer)
            assertNull(puts.last().keep)
            assertEquals(true, viewer.closed)
            assertNull(screens.screenOf(PC)?.viewing)
        }

    @Test
    fun `an END restarted reads the state and opens the new stream on the same socket`() =
        run {
            val viewer = playStream(7)
            hostSays(viewingState(3, stream(8)))
            viewer.status = ViewerStatus(ViewerPhase.ENDED, EndReason.RESTARTED)
            testScheduler.advanceTimeBy(PcScreenSession.WATCH_EVERY_MS * 3)
            assertEquals(listOf(7L, 8L), viewer.opened.map { it.stream.id })
            assertEquals(1, bound.size)
            assertEquals(8L, screens.screenOf(PC)?.viewing?.streamId)
            assertNull(screens.screenOf(PC)?.ended)
        }

    @Test
    fun `an ended viewing leaves the PC's reason until it is read`() =
        run {
            val viewer = playStream(7)
            val ended = EndedViewing(EndReason.TAKEN_OVER, "desktop", 3)
            hostSays(idle(3).copy(ended = ended))
            viewer.status = ViewerStatus(ViewerPhase.ENDED, EndReason.TAKEN_OVER)
            testScheduler.advanceTimeBy(PcScreenSession.WATCH_EVERY_MS * 2)
            assertEquals(true, viewer.closed)
            assertEquals(ended, screens.screenOf(PC)?.ended)

            controller.acknowledgeTheEnd(PC)
            controller.refresh(PC)
            assertNull(screens.screenOf(PC)?.ended)
        }

    @Test
    fun `an ending is shown as the PC says it and goes when the PC lets go of it`() =
        run {
            val ended = EndedViewing(EndReason.APP_EXITED, "playnite", 2)
            hostSays(idle(3).copy(ended = ended))
            grantAccess()
            assertEquals(ended, screens.screenOf(PC)?.ended)
            hostSays(idle(4))
            controller.refresh(PC)
            assertNull(screens.screenOf(PC)?.ended)
        }

    @Test
    fun `a PC that ends the stream and then answers nothing leaves the lane's own reason`() =
        run {
            val viewer = playStream(7)
            coEvery { api.read(PC) } returns ScreenAnswer.Unreachable
            viewer.status = ViewerStatus(ViewerPhase.ENDED, EndReason.SHUTDOWN)
            testScheduler.advanceTimeBy(PcScreenSession.WATCH_EVERY_MS * 2)
            assertEquals(EndReason.SHUTDOWN, screens.screenOf(PC)?.ended?.reason)
            assertEquals(true, viewer.closed)
        }

    @Test
    fun `silence reads the state every five seconds and keeps a stream that is still offered`() =
        run {
            val viewer = playStream(7)
            hostSays(viewingState(2, stream(7)))
            viewer.status = ViewerStatus(ViewerPhase.SILENT)
            testScheduler.advanceTimeBy(PcScreenSession.SILENT_READ_EVERY_MS + PcScreenSession.WATCH_EVERY_MS * 2)
            coVerify(exactly = 3) { api.read(PC) }
            assertEquals(ViewerPhase.SILENT, screens.screenOf(PC)?.viewing?.phase)
            assertEquals(false, viewer.closed)
        }

    @Test
    fun `a session that comes back at once keeps the viewer, one that stays away does not`() =
        run {
            val viewer = playStream(7)
            hostSays(viewingState(2, stream(7)))
            grants.clearConnection(PC)
            testScheduler.advanceTimeBy(1_000)
            grants.setAccess(PC, GRANTED.copy(handle = 6))
            testScheduler.advanceTimeBy(PcScreenSession.ACCESS_GRACE_MS * 2)
            assertEquals(false, viewer.closed)
            verify { native.setScreenEpoch(6, true, 2) }

            grants.clearConnection(PC)
            testScheduler.advanceTimeBy(PcScreenSession.ACCESS_GRACE_MS + 1)
            assertEquals(true, viewer.closed)
            assertNull(screens.screenOf(PC))
        }

    @Test
    fun `a switch turned off on the PC ends the viewing at once`() =
        run {
            val viewer = playStream(7)
            grants.setAccess(PC, ScreenAccess(HANDLE, ScreenGrant(asked = true, denyReason = "disabledByHost")))
            assertEquals(true, viewer.closed)
            assertNull(screens.screenOf(PC)?.viewing)
        }

    @Test
    fun `a device with no hardware decoder is told so and nothing is written`() =
        run {
            decoders = emptyList()
            hostSays(idle(1))
            grantAccess()
            assertEquals(ScreenResult.NO_DECODER, controller.playHere(PC, "desktop"))
            assertEquals(true, bound.single().closed)
            coVerify(exactly = 0) { api.write(any(), any()) }
        }

    @Test
    fun `a socket that will not bind is told so, and a refused write gives its socket back`() =
        run {
            hostSays(idle(1))
            grantAccess()
            socketBinds = false
            assertEquals(ScreenResult.NO_VIEWER, controller.playHere(PC, "desktop"))
            socketBinds = true
            writesAnswer(ScreenAnswer.UnknownApp)
            assertEquals(ScreenResult.UNKNOWN_APP, controller.playHere(PC, "gone"))
            assertEquals(true, bound.single().closed)
            coVerify(exactly = 2) { api.read(PC) }
        }

    @Test
    fun `closing an app leaves the picture until the PC says otherwise`() =
        run {
            val viewer = playStream(7)
            val closing = listOf(ScreenApp("playnite", ScreenAppKind.PLAYNITE, "Playnite", running = true, closing = true))
            coEvery { api.closeApp(PC, "playnite") } returns ScreenAnswer.Ok(viewingState(3, stream(7)).copy(apps = closing))
            assertEquals(ScreenResult.DONE, controller.closeApp(PC, "playnite"))
            assertEquals(closing, screens.screenOf(PC)?.state?.apps)
            assertEquals(false, viewer.closed)

            hostSays(idle(4))
            notices.note(HANDLE, 4)
            assertEquals(true, viewer.closed)
        }

    @Test
    fun `closing an app the PC no longer lists says so, and the desktop is refused`() =
        run {
            hostSays(idle(1))
            grantAccess()
            coEvery { api.closeApp(PC, "gone") } returns ScreenAnswer.UnknownApp
            coEvery { api.closeApp(PC, "desktop") } returns ScreenAnswer.Refused(400)
            assertEquals(ScreenResult.UNKNOWN_APP, controller.closeApp(PC, "gone"))
            assertEquals(ScreenResult.REFUSED, controller.closeApp(PC, "desktop"))
        }

    @Test
    fun `a tile leaves another device's picture where it is, and binds nothing here`() =
        run {
            hostSays(ScreenState(1, video = ScreenPlace.AnotherDevice, audio = ScreenPlace.AnotherDevice))
            grantAccess()
            writesAnswer(ScreenAnswer.Ok(idle(2)))
            assertEquals(ScreenResult.DONE, controller.play(PC, "playnite"))
            assertEquals(listOf(ScreenPutDto("playnite", "other", "picture")), puts)
            assertEquals(emptyList<FakeViewer>(), bound)
        }

    @Test
    fun `a tile that would bring the picture here needs a decoder`() =
        run {
            decoders = emptyList()
            hostSays(idle(1))
            grantAccess()
            assertEquals(ScreenResult.NO_DECODER, controller.play(PC, "desktop"))
            coVerify(exactly = 0) { api.write(any(), any()) }
        }

    @Test
    fun `what each PC last answered is there before any of them does`() =
        run {
            remembered.put(RememberedScreenGrant(PC, granted = true))
            assertEquals(mapOf(PC to RememberedScreenGrant(PC, granted = true)), controller.rememberedGrants.value)
            assertNull(screens.screenOf(PC))
        }

    @Test
    fun `a cast picker looks again every two seconds while it is open`() =
        run {
            coEvery { api.castTargets(PC) } returns ScreenAnswer.Ok(CastTargets(searching = true))
            val startedAt = testScheduler.currentTime
            assertEquals(
                3,
                controller
                    .castTargets(PC)
                    .take(3)
                    .toList()
                    .size,
            )
            assertEquals(4_000L, testScheduler.currentTime - startedAt)
        }
}
