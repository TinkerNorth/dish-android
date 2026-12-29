// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import android.view.Surface
import com.tinkernorth.dish.composer.ScreenEndLedger
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.MediaCipher
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenResult
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.StreamFramePacing
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.ViewerPhase
import com.tinkernorth.dish.core.model.ViewerSalt
import com.tinkernorth.dish.core.model.ViewerStatus
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ScreenViewerSupervisorTest {
    private class FakeViewer(
        override val port: Int = 55001,
        override val tag: String = "tag-a",
        var openSucceeds: Boolean = true,
        private val closeEntered: CountDownLatch? = null,
        private val releaseClose: CountDownLatch? = null,
    ) : ScreenViewer {
        val soundCalls = mutableListOf<Boolean>()
        val pacingCalls = mutableListOf<Int>()
        var closed = false

        override fun saltForThePc(): ViewerSalt = ViewerSalt("0102030405060708")

        override fun open(offer: ViewerOffer): Boolean = openSucceeds

        override fun setSurface(surface: Surface?) = Unit

        override fun setSound(on: Boolean) {
            soundCalls.add(on)
        }

        override fun configurePicture(
            pacingCode: Int,
            fps: Int,
        ) {
            if (pacingCode >= 0) pacingCalls.add(pacingCode)
        }

        override fun status(): ViewerStatus = ViewerStatus(ViewerPhase.STREAMING)

        override fun close() {
            closeEntered?.countDown()
            releaseClose?.await(5, TimeUnit.SECONDS)
            closed = true
        }
    }

    private class FakeHost(
        private val screens: PcScreenStore,
    ) : ScreenViewerSupervisorHost {
        val watchedStreamIds = mutableListOf<Long>()

        override fun screen(): PcScreen? = screens.screenOf("sat:1")

        override fun currentGrant(): ScreenGrant = ScreenGrant(asked = true, granted = true)

        override fun lastEpoch(): Long = 4L

        override fun startWatch(streamId: Long) {
            watchedStreamIds.add(streamId)
        }

        override suspend fun readState(): ScreenResult = ScreenResult.DONE

        override suspend fun retryWithoutSpentCodec(streamId: Long) = Unit
    }

    private val stream =
        ScreenStream(
            id = 77L,
            port = 9880,
            saltHex = "00".repeat(8),
            viewerTag = "tag-a",
            cipher = MediaCipher.CHACHA20_POLY1305,
            video = StreamVideo(VideoCodec.HEVC, 1920, 1080, 60),
            hasSound = true,
            reportEveryFrames = 1,
            maxFrameBytes = 1024 * 1024,
        )

    @Test
    fun `transient focus mute and user mute compose independently without clobbering user mute`() {
        val screens = PcScreenStore()
        screens.update("sat:1", ScreenGrant(asked = true, granted = true)) { it }
        val viewer = FakeViewer()
        val stage = ViewerStage()
        stage.hold(viewer)
        val links =
            mockk<PcScreenLinks>(relaxed = true) {
                every { this@mockk.screens } returns screens
                every { offerFor("sat:1", stream) } returns
                    ViewerOffer("192.168.1.5", ByteArray(32), stream, "dec", 192, false, 1920, 1080)
            }
        val supervisor =
            ScreenViewerSupervisor(
                id = "sat:1",
                links = links,
                stage = stage,
                turn = Mutex(),
                endLedger = ScreenEndLedger(),
                host = FakeHost(screens),
            )

        supervisor.followTheStream(stream)
        assertEquals(listOf(true), viewer.soundCalls)

        supervisor.setUserLocalSoundMuted(true)
        assertTrue(supervisor.isUserLocalSoundMuted())
        assertEquals(false, viewer.soundCalls.last())

        // Transient call focus loss & recovery MUST NOT unmute an intentional user mute.
        supervisor.setLocalSoundMuted(true)
        supervisor.setLocalSoundMuted(false)
        assertEquals(false, viewer.soundCalls.last())

        supervisor.setUserLocalSoundMuted(false)
        assertFalse(supervisor.isUserLocalSoundMuted())
        assertEquals(true, viewer.soundCalls.last())

        supervisor.setLocalPicturePacing(StreamFramePacing.LOWEST_LATENCY)
        assertEquals(StreamFramePacing.LOWEST_LATENCY.nativeCode, viewer.pacingCalls.last())
    }

    @Test
    fun `open failure records VIEWER_FAILED in ledger and releases stage`() {
        val screens = PcScreenStore()
        screens.update("sat:1", ScreenGrant(asked = true, granted = true)) { it }
        val viewer = FakeViewer(openSucceeds = false)
        val stage = ViewerStage()
        stage.hold(viewer)
        val links =
            mockk<PcScreenLinks>(relaxed = true) {
                every { this@mockk.screens } returns screens
                every { offerFor("sat:1", stream) } returns
                    ViewerOffer("192.168.1.5", ByteArray(32), stream, "dec", 192, false, 1920, 1080)
            }
        val supervisor =
            ScreenViewerSupervisor(
                id = "sat:1",
                links = links,
                stage = stage,
                turn = Mutex(),
                endLedger = ScreenEndLedger(),
                host = FakeHost(screens),
            )

        supervisor.followTheStream(stream)

        assertTrue(viewer.closed)
        assertNull(supervisor.openStream)
        assertEquals(EndReason.VIEWER_FAILED, screens.screenOf("sat:1")?.ended?.reason)
    }

    @Test
    fun `letGo closes viewer outside viewerControlLock so Main-Thread mute, pacing, and detach never block`() {
        val screens = PcScreenStore()
        screens.update("sat:1", ScreenGrant(asked = true, granted = true)) { it }
        val closeEntered = CountDownLatch(1)
        val releaseClose = CountDownLatch(1)
        val viewer = FakeViewer(closeEntered = closeEntered, releaseClose = releaseClose)
        val stage = ViewerStage()
        stage.hold(viewer)
        val links =
            mockk<PcScreenLinks>(relaxed = true) {
                every { this@mockk.screens } returns screens
                every { offerFor("sat:1", stream) } returns
                    ViewerOffer("192.168.1.5", ByteArray(32), stream, "dec", 192, false, 1920, 1080)
            }
        val supervisor =
            ScreenViewerSupervisor(
                id = "sat:1",
                links = links,
                stage = stage,
                turn = Mutex(),
                endLedger = ScreenEndLedger(),
                host = FakeHost(screens),
            )
        supervisor.followTheStream(stream)

        val closeThread = Thread(supervisor::letGo)
        closeThread.start()
        assertTrue("letGo must enter viewer.close()", closeEntered.await(2, TimeUnit.SECONDS))

        // None of these may block while viewer.close() is held on closeThread.
        supervisor.setLocalSoundMuted(true)
        supervisor.setUserLocalSoundMuted(true)
        supervisor.setLocalPicturePacing(StreamFramePacing.LOWEST_LATENCY)
        assertNull(supervisor.detachViewerImmediately())

        releaseClose.countDown()
        closeThread.join(2_000L)
        assertFalse("closeThread must finish promptly after release", closeThread.isAlive)
        assertTrue(viewer.closed)
    }

    @Test
    fun `detachViewerImmediately clears mute and live override state so the next stream starts unmuted`() {
        val screens = PcScreenStore()
        screens.update("sat:1", ScreenGrant(asked = true, granted = true)) { it }
        val firstViewer = FakeViewer(tag = "tag-a")
        val secondViewer = FakeViewer(tag = "tag-b")
        val secondStream = stream.copy(id = 78L, viewerTag = "tag-b")
        val stage = ViewerStage()
        stage.hold(firstViewer)
        val links =
            mockk<PcScreenLinks>(relaxed = true) {
                every { this@mockk.screens } returns screens
                every { offerFor("sat:1", stream) } returns
                    ViewerOffer("192.168.1.5", ByteArray(32), stream, "dec", 192, false, 1920, 1080)
                every { offerFor("sat:1", secondStream) } returns
                    ViewerOffer("192.168.1.5", ByteArray(32), secondStream, "dec", 192, false, 1920, 1080)
            }
        val supervisor =
            ScreenViewerSupervisor(
                id = "sat:1",
                links = links,
                stage = stage,
                turn = Mutex(),
                endLedger = ScreenEndLedger(),
                host = FakeHost(screens),
            )
        supervisor.followTheStream(stream)
        supervisor.applyLivePacingAndOverride(StreamSettingsOverride(refreshRateHz = 120), StreamFramePacing.LOWEST_LATENCY)
        supervisor.setActiveV8Stream(stream)
        supervisor.setUserLocalSoundMuted(true)
        supervisor.setLocalSoundMuted(true)

        val detached = supervisor.detachViewerImmediately()
        assertEquals(firstViewer, detached)
        assertFalse(supervisor.isUserLocalSoundMuted())
        assertEquals(StreamSettingsOverride.EMPTY, supervisor.activeLiveOverride)
        assertNull(supervisor.activeV8Stream)

        // Subsequent session must start with sound ON, proving neither transient nor user mute leaked.
        stage.hold(secondViewer)
        supervisor.followTheStream(secondStream)
        assertEquals(listOf(true), secondViewer.soundCalls)
    }
}
