// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import android.view.Surface
import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.CastTargets
import com.tinkernorth.dish.core.model.CurrentApp
import com.tinkernorth.dish.core.model.DecoderFacts
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.EndedPart
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.HostDisplayStrategy
import com.tinkernorth.dish.core.model.HostScreenPipeline
import com.tinkernorth.dish.core.model.HostSoundStrategy
import com.tinkernorth.dish.core.model.MediaCipher
import com.tinkernorth.dish.core.model.PanelFacts
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenResult
import com.tinkernorth.dish.core.model.ScreenSound
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.ScreenWriteDto
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamHdrProfile
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.ViewerLink
import com.tinkernorth.dish.core.model.ViewerNumbers
import com.tinkernorth.dish.core.model.ViewerPhase
import com.tinkernorth.dish.core.model.ViewerSalt
import com.tinkernorth.dish.core.model.ViewerStatus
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
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

private const val PC = "satellite:m1"
private const val HANDLE = 5
private const val PORT = 50_734

// The tag of the viewer that was bound as this one, counted from 1.
private fun tagOf(number: Int): String = "%016x".format(number)

private val GRANTED = ScreenAccess(HANDLE, ScreenGrant(asked = true, granted = true))

// A viewer that records what it was told and reports the phase a test gives it.
private class FakeViewer(
    number: Int,
) : ScreenViewer {
    override val port = PORT
    override val tag = tagOf(number)
    private val salt = ViewerSalt("%032x".format(number))
    val opened = mutableListOf<ViewerOffer>()
    val sounds = mutableListOf<Boolean>()
    var dropPictureCalls = 0
    var shownOn: Surface? = null
    var status = ViewerStatus(ViewerPhase.OPENING)
    var opens = true
    var closed = false

    override fun saltForThePc(): ViewerSalt = salt

    override fun open(offer: ViewerOffer): Boolean {
        assertEquals(tag, offer.stream.viewerTag)
        opened += offer
        status = ViewerStatus(ViewerPhase.OPENING)
        return opens
    }

    override fun setSound(on: Boolean) {
        sounds += on
    }

    override fun dropPicture() {
        dropPictureCalls += 1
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
    private val bound = mutableListOf<FakeViewer>()
    private var socketBinds = true
    private var opensNew = true
    private val viewers =
        mockk<ScreenViewers> {
            every { hasHardwareAes } returns true
            every { bind() } answers { if (socketBinds) FakeViewer(bound.size + 1).also { it.opens = opensNew }.also(bound::add) else null }
        }
    private var decoders = listOf(DecoderFacts("hw.avc", VideoCodec.H264, true, 1920, 1080, 60))
    private val device =
        mockk<ViewerDeviceSource> {
            every { panel() } returns PanelFacts(1920, 1080, 60)
            every { decoders(any()) } answers { decoders }
            every { link() } returns ViewerLink.WIFI
            every { soundBurstFrames() } returns 192
            every { audioMaxChannels() } returns 2
        }
    private val peer = SatellitePeer(DiscoveredServer("Pc", "10.0.0.5", 9876), "dev", "proof", ByteArray(32))
    private val satellites = mockk<SatelliteConnectionManager> { every { peerFor(PC) } returns peer }
    private val screens = PcScreenStore()
    private val remembered = RememberedScreenGrantRepository(mapBackedPrefs().first, Json)
    private val facts = SatelliteScreenFacts(grants, notices)
    private val controller =
        ScreenController(api, facts, viewers, device, satellites, native, scope, screens, remembered)

    private val puts = mutableListOf<ScreenWriteDto>()

    private fun stream(
        id: Long,
        sound: Boolean = true,
        viewer: Int = 1,
        codec: VideoCodec = VideoCodec.H264,
    ) = ScreenStream(
        id = id,
        port = 9880,
        saltHex = "00".repeat(16),
        viewerTag = tagOf(viewer),
        cipher = MediaCipher.AES_256_GCM,
        video = StreamVideo(codec, 1280, 720, 60),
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
        audio = if (stream.hasSound) ScreenSound(ScreenPlace.Here) else ScreenSound(ScreenPlace.AnotherDevice, SoundRoute.ONE_DEVICE),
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
    fun `a read that could not be had is tried again after a growing pause, and stops on terminal 401 or 403`() =
        run {
            val answers =
                listOf(ScreenAnswer.Unreachable, ScreenAnswer.Refused(503), ScreenAnswer.Refused(500), ScreenAnswer.Unreachable)
            coEvery { api.read(PC) } returnsMany answers + ScreenAnswer.Ok(idle(9))
            grantAccess()
            coVerify(exactly = 1) { api.read(PC) }
            testScheduler.advanceTimeBy(250 + 500 + 1)
            coVerify(exactly = 3) { api.read(PC) }
            testScheduler.advanceTimeBy(1_000 + 2_000)
            coVerify(exactly = 5) { api.read(PC) }
            assertEquals(9L, screens.screenOf(PC)?.state?.epoch)
            testScheduler.advanceTimeBy(60_000)
            coVerify(exactly = 5) { api.read(PC) }
        }

    @Test
    fun `readUntilAnswered exits immediately on terminal 403 SCREEN_NOT_GRANTED and 401`() =
        run {
            coEvery { api.read(PC) } returns ScreenAnswer.NotGranted
            grantAccess()
            testScheduler.advanceTimeBy(60_000)
            coVerify(exactly = 1) { api.read(PC) }

            coEvery { api.read(PC) } returns ScreenAnswer.Refused(401)
            notices.note(HANDLE, 55)
            testScheduler.advanceTimeBy(60_000)
            coVerify(exactly = 2) { api.read(PC) }
        }

    @Test
    fun `an epoch the PC says again is read again until it is had`() =
        run {
            hostSays(idle(41))
            grantAccess()
            notices.note(HANDLE, 42)
            // The answer was still the old one.
            coVerify(exactly = 2) { api.read(PC) }
            hostSays(idle(42))
            notices.note(HANDLE, 42)
            coVerify(exactly = 3) { api.read(PC) }
            assertEquals(42L, screens.screenOf(PC)?.state?.epoch)
            notices.note(HANDLE, 42)
            coVerify(exactly = 3) { api.read(PC) }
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
            assertEquals("1".padStart(32, '0'), put.viewer?.salt?.hex)
            assertEquals(listOf("aes256gcm", "chacha20poly1305"), put.viewer?.aead)
            assertNull(put.keep)
            val viewer = bound.single()
            assertSame(surface, viewer.shownOn)
            val offer = viewer.opened.single()
            assertEquals("10.0.0.5", offer.hostIp)
            assertEquals("hw.avc", offer.decoderName)
            assertEquals(192, offer.soundBurstFrames)
            assertEquals(7L, screens.screenOf(PC)?.viewing?.streamId)
        }

    @Test
    fun `a write that leaves this device viewing keeps its stream and drops picture buffers when becoming sound-only`() =
        run {
            val viewer = playStream(7)
            assertEquals(listOf(true), viewer.sounds)
            writesAnswer(ScreenAnswer.Ok(viewingState(3, stream(7, sound = false))))
            controller.playHere(PC, "playnite")
            assertEquals(7L, puts.last().keep)
            assertEquals(1, viewer.opened.size)
            assertEquals(listOf(true, false), viewer.sounds)
            assertEquals(0, viewer.dropPictureCalls)
            assertEquals(false, screens.screenOf(PC)?.viewing?.sound)

            // Transitioning a kept picture stream to sound-only releases picture resources and enables sound.
            val soundOnlyKept =
                viewingState(4, stream(7, sound = true).copy(video = null))
                    .copy(video = ScreenPlace.Cast("cast:1", "TV"), audio = ScreenSound(ScreenPlace.Here, SoundRoute.ONE_DEVICE))
            writesAnswer(ScreenAnswer.Ok(soundOnlyKept))
            controller.playOnCast(PC, "cast:1")
            assertEquals(1, viewer.dropPictureCalls)
            assertEquals(listOf(true, false, true), viewer.sounds)
            assertNull(screens.screenOf(PC)?.viewing?.picture)
            assertEquals(true, screens.screenOf(PC)?.viewing?.sound)
        }

    @Test
    fun `newly opened streams immediately enable or mute sound to match hasSound`() =
        run {
            hostSays(idle(1))
            grantAccess()
            val soundOnly =
                viewingState(2, stream(10, sound = true).copy(video = null))
                    .copy(video = ScreenPlace.Nowhere, audio = ScreenSound(ScreenPlace.Here, SoundRoute.ONE_DEVICE))
            writesAnswer(ScreenAnswer.Ok(soundOnly))
            assertEquals(ScreenResult.DONE, controller.takeTheSoundHere(PC))
            assertEquals(listOf(true), bound.single().sounds)

            // Replacing with a silent video-only stream must explicitly setSound(false) so sound does not leak.
            writesAnswer(ScreenAnswer.Ok(viewingState(3, stream(11, sound = false))))
            assertEquals(ScreenResult.DONE, controller.playHere(PC, "desktop"))
            assertEquals(listOf(true, false), bound.single().sounds)
        }

    private class BlockingCloseViewer(
        private val closeStarted: CountDownLatch,
        private val allowCloseFinish: CountDownLatch,
        private val detachedWhileClosing: AtomicBoolean,
    ) : ScreenViewer {
        override val port = PORT
        override val tag = tagOf(1)

        override fun saltForThePc(): ViewerSalt = ViewerSalt("00".repeat(16))

        override fun open(offer: ViewerOffer): Boolean = true

        override fun setSound(on: Boolean) = Unit

        override fun setSurface(surface: Surface?) {
            if (surface == null) detachedWhileClosing.set(true)
        }

        override fun status(): ViewerStatus = ViewerStatus(ViewerPhase.STREAMING)

        override fun close() {
            closeStarted.countDown()
            allowCloseFinish.await(5, TimeUnit.SECONDS)
        }
    }

    @Test
    fun `ViewerStage detaches surface on an in-flight closing viewer before show(null) returns`() {
        val stage = ViewerStage()
        val closeStarted = CountDownLatch(1)
        val allowCloseFinish = CountDownLatch(1)
        val detachedWhileClosing = AtomicBoolean(false)
        val slowViewer = BlockingCloseViewer(closeStarted, allowCloseFinish, detachedWhileClosing)
        stage.hold(slowViewer)
        val closer = Thread { stage.letGo() }
        closer.start()
        assertEquals(true, closeStarted.await(5, TimeUnit.SECONDS))
        stage.show(null)
        assertEquals(true, detachedWhileClosing.get())
        allowCloseFinish.countDown()
        closer.join(5_000)
    }

    @Test
    fun `stopAllImmediately mutes and clears synchronously while offloading viewer close off caller thread`() =
        run {
            val closeDispatcher = StandardTestDispatcher(testScheduler)
            val asyncController =
                ScreenController(
                    api,
                    facts,
                    viewers,
                    device,
                    satellites,
                    native,
                    ScreenControllerWork(scope, closeDispatcher),
                    screens,
                    remembered,
                )
            hostSays(idle(1))
            asyncController.start()
            grants.setAccess(PC, GRANTED)
            writesAnswer(ScreenAnswer.Ok(viewingState(2, stream(7))))
            assertEquals(ScreenResult.DONE, asyncController.playHere(PC, "desktop"))
            val viewer = bound.single()
            writesAnswer(ScreenAnswer.Ok(idle(3)))

            asyncController.stopAllImmediately()
            // Synchronously muted and viewing cleared without blocking caller on native close().
            assertEquals(false, viewer.closed)
            assertEquals(listOf(true, false), viewer.sounds)
            assertNull(screens.screenOf(PC)?.viewing)

            testScheduler.runCurrent()
            assertEquals(true, viewer.closed)
        }

    @Test
    fun `a picture that joins a stream of sound alone gets a stream of its own`() =
        run {
            hostSays(idle(1))
            grantAccess()
            val soundOnly =
                viewingState(2, stream(7).copy(video = null))
                    .copy(video = ScreenPlace.Nowhere, audio = ScreenSound(ScreenPlace.Here, SoundRoute.ONE_DEVICE))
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
            writesAnswer(ScreenAnswer.Ok(viewingState(2, stream(7, viewer = 2))))
            assertEquals(ScreenResult.DONE, controller.playHere(PC, "desktop"))
        }

    @Test
    fun `stopping the picture closes the viewer and names no viewer`() =
        run {
            val viewer = playStream(7)
            writesAnswer(ScreenAnswer.Ok(idle(3)))
            assertEquals(ScreenResult.DONE, controller.stopThePicture(PC))
            assertEquals(ScreenWriteDto(video = "none", keep = 7L), puts.last())
            assertNull(puts.last().viewer)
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
            val ended = EndedViewing(EndReason.TAKEN_OVER, EndedPart.PICTURE, "desktop", 3)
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
            val ended = EndedViewing(EndReason.APP_EXITED, EndedPart.PICTURE, "playnite", 2)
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
            hostSays(ScreenState(1, video = ScreenPlace.AnotherDevice, audio = ScreenSound(ScreenPlace.AnotherDevice)))
            grantAccess()
            writesAnswer(ScreenAnswer.Ok(idle(2)))
            assertEquals(ScreenResult.DONE, controller.play(PC, "playnite"))
            assertEquals(listOf(ScreenWriteDto(app = "playnite")), puts)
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

    private val twoDecoders =
        listOf(
            DecoderFacts("hw.hevc", VideoCodec.HEVC, true, 3840, 2160, 60),
            DecoderFacts("hw.avc", VideoCodec.H264, true, 1920, 1080, 60),
        )

    private fun takenOff(
        video: String? = "none",
        audio: String? = null,
    ) = ScreenWriteDto(video = video, audio = audio)

    @Test
    fun `what an earlier process was shown is taken off this device and never opened`() =
        run {
            hostSays(viewingState(5, stream(7, viewer = 99)))
            writesAnswer(ScreenAnswer.Ok(idle(6)))
            grantAccess()
            assertEquals(listOf(takenOff()), puts)
            assertEquals(6L, screens.screenOf(PC)?.state?.epoch)
            assertNull(screens.screenOf(PC)?.ended)
            assertEquals(emptyList<FakeViewer>(), bound)
        }

    @Test
    fun `a sound an earlier process held alone is turned off, and the picture stays where it is`() =
        run {
            val alone = ScreenSound(ScreenPlace.Here, SoundRoute.ONE_DEVICE)
            val soundOnly = stream(7, viewer = 99).copy(video = null)
            hostSays(viewingState(5, soundOnly).copy(video = ScreenPlace.AnotherDevice, audio = alone))
            writesAnswer(ScreenAnswer.Ok(idle(6)))
            grantAccess()
            assertEquals(listOf(takenOff(video = null, audio = "none")), puts)
        }

    // The review's own sequence: the stream was opened a second time after the 404.
    @Test
    fun `an app that is gone does not open the stream an earlier process was offered`() =
        run {
            hostSays(viewingState(5, stream(7, viewer = 99)))
            writesAnswer(ScreenAnswer.Unreachable)
            grantAccess()
            writesAnswer(ScreenAnswer.UnknownApp)
            assertEquals(ScreenResult.UNKNOWN_APP, controller.playHere(PC, "gone"))
            assertEquals(emptyList<ViewerOffer>(), bound.single().opened)
            assertEquals(true, bound.single().closed)
            assertEquals(takenOff(), puts.last())
        }

    @Test
    fun `a tile plays here when only an earlier process was shown the picture`() =
        run {
            hostSays(viewingState(5, stream(7, viewer = 99)))
            writesAnswer(ScreenAnswer.Unreachable)
            grantAccess()
            writesAnswer(ScreenAnswer.Ok(viewingState(6, stream(8))))
            assertEquals(ScreenResult.DONE, controller.play(PC, "desktop"))
            assertEquals(listOf(8L), bound.single().opened.map { it.stream.id })
        }

    @Test
    fun `taking it off is asked once for each answer, however the PC takes it`() =
        run {
            hostSays(viewingState(5, stream(7, viewer = 99)))
            writesAnswer(ScreenAnswer.Ok(viewingState(5, stream(7, viewer = 99))))
            grantAccess()
            testScheduler.advanceTimeBy(60_000)
            assertEquals(1, puts.size)
            controller.refresh(PC)
            assertEquals(2, puts.size)
        }

    @Test
    fun `a surface that comes before the PC's session is there for its viewer`() =
        run {
            val surface = mockk<Surface>()
            controller.setSurface(PC, surface)
            assertSame(surface, playStream(7).shownOn)
        }

    @Test
    fun `a stream that will not open ends as one this device could not show, until it is read`() =
        run {
            hostSays(idle(1))
            grantAccess()
            opensNew = false
            coEvery { api.write(PC, capture(puts)) } returnsMany
                listOf(ScreenAnswer.Ok(viewingState(2, stream(7))), ScreenAnswer.Ok(idle(3)))
            assertEquals(ScreenResult.NO_VIEWER, controller.playHere(PC, "desktop"))
            val failed = EndedViewing(EndReason.VIEWER_FAILED, EndedPart.PICTURE, "desktop", 2)
            assertEquals(failed, screens.screenOf(PC)?.ended)
            assertEquals(takenOff(), puts.last())
            hostSays(idle(4))
            controller.refresh(PC)
            assertEquals(failed, screens.screenOf(PC)?.ended)
            controller.acknowledgeTheEnd(PC)
            controller.refresh(PC)
            assertNull(screens.screenOf(PC)?.ended)
        }

    @Test
    fun `a failure of this device's own gives way to what is viewed next, and to a newer ending`() =
        run {
            hostSays(idle(1))
            grantAccess()
            opensNew = false
            writesAnswer(ScreenAnswer.Ok(viewingState(2, stream(7))))
            controller.playHere(PC, "desktop")
            val later = EndedViewing(EndReason.STOPPED, EndedPart.SOUND, "desktop", 9)
            hostSays(idle(9).copy(ended = later))
            controller.refresh(PC)
            assertEquals(later, screens.screenOf(PC)?.ended)
            hostSays(idle(10))
            opensNew = true
            writesAnswer(ScreenAnswer.Ok(viewingState(11, stream(8, viewer = 2))))
            assertEquals(ScreenResult.DONE, controller.playHere(PC, "desktop"))
            assertNull(screens.screenOf(PC)?.ended)
        }

    @Test
    fun `a decoder that shows nothing is followed by the other codec, asked for alone`() =
        run {
            decoders = twoDecoders
            hostSays(idle(1))
            grantAccess()
            writesAnswer(ScreenAnswer.Ok(viewingState(2, stream(7, codec = VideoCodec.HEVC))))
            controller.playHere(PC, "desktop")
            writesAnswer(ScreenAnswer.Ok(viewingState(3, stream(8))))
            val viewer = bound.single()
            viewer.status = ViewerStatus(ViewerPhase.STREAMING, decoderSpent = true)
            testScheduler.advanceTimeBy(PcScreenSession.WATCH_EVERY_MS * 2)
            val again = puts.last()
            assertNull(again.keep)
            assertNull(again.app)
            assertEquals("self", again.video)
            assertNull(again.audio)
            assertEquals(listOf("h264"), again.viewer?.video?.map { it.codec })
            assertEquals(listOf(7L, 8L), viewer.opened.map { it.stream.id })
            assertNull(screens.screenOf(PC)?.ended)

            // That one shows nothing either.
            writesAnswer(ScreenAnswer.Ok(idle(4)))
            viewer.status = ViewerStatus(ViewerPhase.STREAMING, decoderSpent = true)
            testScheduler.advanceTimeBy(PcScreenSession.WATCH_EVERY_MS * 2)
            assertEquals(3, puts.size)
            assertEquals(takenOff(), puts.last())
            assertEquals(EndReason.VIEWER_FAILED, screens.screenOf(PC)?.ended?.reason)
            assertEquals(true, viewer.closed)

            // Asked again by a person, everything is tried again.
            writesAnswer(ScreenAnswer.Ok(viewingState(5, stream(9, viewer = 2, codec = VideoCodec.HEVC))))
            controller.playHere(PC, "desktop")
            assertEquals(
                listOf("hevc", "h264"),
                puts
                    .last()
                    .viewer
                    ?.video
                    ?.map { it.codec },
            )
        }

    @Test
    fun `a PC that has only the codec this device cannot show ends the viewing`() =
        run {
            decoders = twoDecoders
            hostSays(idle(1))
            grantAccess()
            writesAnswer(ScreenAnswer.Ok(viewingState(2, stream(7, codec = VideoCodec.HEVC))))
            controller.playHere(PC, "desktop")
            coEvery { api.write(PC, capture(puts)) } returnsMany listOf(ScreenAnswer.NothingPlayable, ScreenAnswer.Ok(idle(3)))
            bound.single().status = ViewerStatus(ViewerPhase.STREAMING, decoderSpent = true)
            testScheduler.advanceTimeBy(PcScreenSession.WATCH_EVERY_MS * 2)
            assertEquals(takenOff(), puts.last())
            assertEquals(EndedPart.PICTURE, screens.screenOf(PC)?.ended?.what)
            assertEquals(EndReason.VIEWER_FAILED, screens.screenOf(PC)?.ended?.reason)
        }

    @Test
    fun `an END restarted whose read fails keeps the viewer and reads again`() =
        run {
            val viewer = playStream(7)
            coEvery { api.read(PC) } returnsMany
                listOf(ScreenAnswer.Unreachable, ScreenAnswer.Unreachable, ScreenAnswer.Ok(viewingState(3, stream(8))))
            viewer.status = ViewerStatus(ViewerPhase.ENDED, EndReason.RESTARTED)
            testScheduler.advanceTimeBy(PcScreenSession.WATCH_EVERY_MS * 2 + 250)
            assertEquals(false, viewer.closed)
            testScheduler.advanceTimeBy(1_000)
            assertEquals(listOf(7L, 8L), viewer.opened.map { it.stream.id })
            assertEquals(false, viewer.closed)
        }

    @Test
    fun `an END restarted that nothing follows is given up after ten seconds`() =
        run {
            val viewer = playStream(7)
            coEvery { api.read(PC) } returns ScreenAnswer.Unreachable
            viewer.status = ViewerStatus(ViewerPhase.ENDED, EndReason.RESTARTED)
            testScheduler.advanceTimeBy(9_900)
            assertEquals(false, viewer.closed)
            testScheduler.advanceTimeBy(1_000)
            assertEquals(true, viewer.closed)
            assertEquals(EndReason.RESTARTED, screens.screenOf(PC)?.ended?.reason)
        }

    @Test
    fun `a sound that stopped here by itself is turned off and starts no other device`() =
        run {
            hostSays(idle(1))
            grantAccess()
            val alone = ScreenSound(ScreenPlace.Here, SoundRoute.ONE_DEVICE)
            val soundOnly = viewingState(2, stream(7).copy(video = null)).copy(video = ScreenPlace.AnotherDevice, audio = alone)
            writesAnswer(ScreenAnswer.Ok(soundOnly))
            controller.takeTheSoundHere(PC)
            writesAnswer(ScreenAnswer.Ok(idle(3)))
            assertEquals(ScreenResult.DONE, controller.silenceTheSound(PC))
            assertEquals(ScreenWriteDto(audio = "none", keep = 7L), puts.last())
        }

    @Test
    fun `a cast picture's ending is told beside the sound that goes on here`() =
        run {
            hostSays(idle(1))
            grantAccess()
            val alone = ScreenSound(ScreenPlace.Here, SoundRoute.ONE_DEVICE)
            val soundOnly = viewingState(2, stream(7).copy(video = null)).copy(video = ScreenPlace.Nowhere, audio = alone)
            writesAnswer(ScreenAnswer.Ok(soundOnly))
            controller.takeTheSoundHere(PC)
            val ended = EndedViewing(EndReason.STOPPED, EndedPart.PICTURE, "desktop", 3)
            hostSays(soundOnly.copy(epoch = 3, ended = ended))
            controller.refresh(PC)
            assertEquals(ended, screens.screenOf(PC)?.ended)
            assertEquals(7L, screens.screenOf(PC)?.viewing?.streamId)
        }

    @Test
    fun `a mute that crosses the app exit leaves the ending on screen and names no app`() =
        run {
            val viewer = playStream(7)
            val exited = EndedViewing(EndReason.APP_EXITED, EndedPart.PICTURE, "desktop", 3)
            writesAnswer(ScreenAnswer.Ok(idle(3).copy(ended = exited)))
            assertEquals(ScreenResult.DONE, controller.silenceTheSound(PC))
            assertEquals(ScreenWriteDto(audio = "none", keep = 7L), puts.last())
            assertEquals(true, viewer.closed)
            assertEquals(exited, screens.screenOf(PC)?.ended)
        }

    @Test
    fun `show here crossing the app exit releases the socket and shows the ending without error`() =
        run {
            val onTv =
                ScreenState(
                    epoch = 1,
                    app = CurrentApp("playnite", starting = false),
                    video = ScreenPlace.Cast("cast:1", "TV"),
                    audio = ScreenSound(ScreenPlace.Cast("cast:1", "TV"), SoundRoute.WITH_THE_PICTURE),
                )
            hostSays(onTv)
            grantAccess()
            val exited = EndedViewing(EndReason.APP_EXITED, EndedPart.PICTURE, "playnite", 2)
            writesAnswer(ScreenAnswer.Ok(idle(2).copy(ended = exited)))
            assertEquals(ScreenResult.DONE, controller.showHere(PC))
            assertNull(puts.last().app)
            assertEquals("self", puts.last().video)
            assertEquals(true, bound.single().closed)
            assertEquals(exited, screens.screenOf(PC)?.ended)
            assertNull(screens.screenOf(PC)?.viewing)
        }

    @Test
    fun `a press for the sound fails only when an app is current and the sound is still nowhere`() =
        run {
            val onTv =
                ScreenState(
                    epoch = 1,
                    app = CurrentApp("playnite", starting = false),
                    video = ScreenPlace.Cast("cast:1", "TV"),
                    audio = ScreenSound(ScreenPlace.Nowhere, SoundRoute.WITH_THE_PICTURE),
                )
            hostSays(onTv)
            grantAccess()
            writesAnswer(ScreenAnswer.Ok(onTv.copy(epoch = 2)))
            assertEquals(ScreenResult.NOTHING_PLAYABLE, controller.takeTheSoundHere(PC))
            assertEquals(true, bound.single().closed)
            assertEquals(ScreenResult.NOTHING_PLAYABLE, controller.giveTheSoundBack(PC))
        }

    @Test
    fun `taking the sound as the app exits releases its socket and shows the ending without error`() =
        run {
            val onTv =
                ScreenState(
                    epoch = 1,
                    app = CurrentApp("playnite", starting = false),
                    video = ScreenPlace.Cast("cast:1", "TV"),
                    audio = ScreenSound(ScreenPlace.Cast("cast:1", "TV"), SoundRoute.WITH_THE_PICTURE),
                )
            hostSays(onTv)
            grantAccess()
            val exited = EndedViewing(EndReason.APP_EXITED, EndedPart.PICTURE, "playnite", 2)
            writesAnswer(ScreenAnswer.Ok(idle(2).copy(ended = exited)))
            assertEquals(ScreenResult.DONE, controller.takeTheSoundHere(PC))
            assertNull(puts.last().app)
            assertEquals("self", puts.last().audio)
            assertEquals(true, bound.single().closed)
            assertEquals(exited, screens.screenOf(PC)?.ended)
            assertNull(screens.screenOf(PC)?.viewing)
        }

    @Test
    fun `HDR10 panel and Main10 decoder allow HDR10 decode and expose a 14-field telemetry snapshot`() =
        run {
            every { device.panel() } returns PanelFacts(2560, 1440, 120, hdr10 = true, maxLuminanceNits = 1000)
            decoders = listOf(DecoderFacts("c2.qti.hevc", VideoCodec.HEVC, true, 3840, 2160, 120, hdr10 = true))
            val hdrVideo =
                StreamVideo(
                    codec = VideoCodec.HEVC,
                    width = 2560,
                    height = 1440,
                    fps = 120,
                    hdr = StreamHdrProfile.HDR10,
                    displayMode = HostDisplayStrategy.VIRTUAL_DRIVER_ENCODE,
                )
            val hdrStream = stream(id = 77, codec = VideoCodec.HEVC).copy(video = hdrVideo, soundStrategy = HostSoundStrategy.VIRTUAL_SINK)
            hostSays(idle(1))
            grantAccess()
            writesAnswer(ScreenAnswer.Ok(viewingState(2, hdrStream)))
            assertEquals(ScreenResult.DONE, controller.playHere(PC, "desktop"))

            val viewer = bound.single()
            assertEquals(true, viewer.opened.single().allowHdr10)
            val liveNumbers =
                ViewerNumbers(
                    roundTripUs = 480,
                    bitsPerSecond = 40_000_000,
                    shownPerSecond = 120,
                    captureUs = 620,
                    encodeUs = 1_150,
                    hostQueueUs = 180,
                    decodeUs = 1_820,
                    renderUs = 140,
                    clientPipelineUs = 2_400,
                    jitterUs = 90,
                    lossPerMillion = 0,
                )
            viewer.status = ViewerStatus(phase = ViewerPhase.STREAMING, hdr10Active = true, numbers = liveNumbers)
            val pipeline =
                HostScreenPipeline(
                    displayStrategyActive = HostDisplayStrategy.VIRTUAL_DRIVER_ENCODE,
                    soundStrategyActive = HostSoundStrategy.VIRTUAL_SINK,
                )
            val snapshot = controller.telemetrySnapshot(PC, pipeline)
            assertEquals(620L, snapshot?.captureUs)
            assertEquals(1_150L, snapshot?.encodeUs)
            assertEquals(180L, snapshot?.hostQueueUs)
            assertEquals(480L, snapshot?.networkRttUs)
            assertEquals(1_820L, snapshot?.clientDecodeUs)
            assertEquals(2_400L, snapshot?.clientPipelineUs)
            assertEquals(120, snapshot?.fps)
            assertEquals(40_000_000L, snapshot?.bitrateBps)
            assertEquals(0L, snapshot?.lossPerMillion)
            assertEquals("hevc", snapshot?.codec)
            assertEquals("hdr10", snapshot?.hdr)
            assertEquals("virtual_driver_encode", snapshot?.displayMode)
            assertEquals("virtual_driver_encode", snapshot?.strategyActive)
            assertEquals("virtual_sink", snapshot?.soundStrategyActive)
        }
}
