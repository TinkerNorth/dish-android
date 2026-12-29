// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.view.Surface
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.EndedPart
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenSound
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SoundRoute
import com.tinkernorth.dish.core.model.StreamHdrProfile
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.source.screen.PcScreen
import com.tinkernorth.dish.source.screen.ViewerNumbers
import com.tinkernorth.dish.source.screen.ViewerPhase
import com.tinkernorth.dish.source.screen.ViewerStatus
import com.tinkernorth.dish.source.screen.Viewing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakePlayStreamBackend(
    override val isMoonlight: Boolean = false,
) : PlayStreamBackend {
    var pollSnapshotValue = PlayMediaPollSnapshot(pcName = "Office PC")
    val surfaces = mutableListOf<Surface?>()
    val stoppedIds = mutableListOf<String>()

    override fun pollSnapshot(connectionId: String): PlayMediaPollSnapshot = pollSnapshotValue

    override fun setSurface(
        connectionId: String,
        surface: Surface?,
    ) {
        surfaces.add(surface)
    }

    override fun stopActiveViewer(connectionId: String) {
        stoppedIds.add(connectionId)
    }
}

private class FakePlaySurfaceMediaHost : PlaySurfaceMediaHost {
    var stillPicture = false
    val targetModes = mutableListOf<Triple<Int, Int, Int>>()
    val fittedVideos = mutableListOf<StreamVideo>()
    val hdrModes = mutableListOf<Boolean>()
    val closeCalls = mutableListOf<Boolean>()

    override fun setPictureStill(still: Boolean) {
        stillPicture = still
    }

    override fun setPictureTargetMode(
        width: Int,
        height: Int,
        fps: Int,
        hdr10: Boolean,
    ) {
        targetModes.add(Triple(width, height, fps))
    }

    override fun clearPictureTargetMode() = Unit

    override fun onVideoDimensionsUpdated(
        width: Int,
        height: Int,
    ) = Unit

    override fun onFitSurface(video: StreamVideo) {
        fittedVideos.add(video)
    }

    override fun applySurfaceFrameRate(
        surface: Surface?,
        fps: Int?,
    ) = Unit

    override fun applyWindowColorMode(hdr10: Boolean) {
        hdrModes.add(hdr10)
    }

    override fun onCloseSurface(stopViewer: Boolean) {
        closeCalls.add(stopViewer)
    }
}

private class RecordingMediaOverlayReceiver {
    val pcNames = mutableListOf<String>()
    val updates = mutableListOf<PlayMediaStateUpdate>()
    var soundOffCount = 0
    var soundFailedCount = 0

    fun recordSoundOff() {
        soundOffCount++
    }

    fun recordSoundFailed() {
        soundFailedCount++
    }

    fun toSink(): PlayMediaOverlaySink =
        PlayMediaOverlaySink(
            onPcName = pcNames::add,
            onStateUpdate = updates::add,
            onSoundOff = ::recordSoundOff,
            onSoundFailed = ::recordSoundFailed,
        )
}

class PlaySurfaceMediaAdapterTest {
    private val video1080 = StreamVideo(VideoCodec.HEVC, 1920, 1080, 60, StreamHdrProfile.SDR)
    private val video4kHdr = StreamVideo(VideoCodec.HEVC, 3840, 2160, 120, StreamHdrProfile.HDR10)

    private fun screenWith(
        picture: StreamVideo?,
        sound: Boolean = true,
        audioRoute: SoundRoute = SoundRoute.WITH_THE_PICTURE,
        ended: EndedViewing? = null,
    ): PcScreen =
        PcScreen(
            grant = ScreenGrant(asked = true, granted = true),
            state =
                ScreenState(
                    epoch = 1L,
                    apps = emptyList(),
                    app = null,
                    video = ScreenPlace.Here,
                    audio = ScreenSound(ScreenPlace.Here, audioRoute),
                ),
            viewing = picture?.let { Viewing(streamId = 1L, picture = it, sound = sound) },
            ended = ended,
        )

    @Test
    fun `negotiated video updates geometry, display mode, HDR color mode, and closes on terminal ending`() {
        var nowMs = 1_000L
        val backend = FakePlayStreamBackend()
        val host = FakePlaySurfaceMediaHost()
        val receiver = RecordingMediaOverlayReceiver()
        val adapter =
            PlaySurfaceMediaAdapter(
                connectionId = "pc-1",
                backend = backend,
                host = host,
                sink = receiver.toSink(),
                clockUptimeMs = { nowMs },
            )

        backend.pollSnapshotValue =
            PlayMediaPollSnapshot(
                pcName = "Office PC",
                features = HostFeatureSet.SATELLITE_DEFAULT,
                status = ViewerStatus(phase = ViewerPhase.STREAMING, numbers = ViewerNumbers(framesShown = 10L)),
            )
        adapter.handleScreenSnapshot(screenWith(video1080, sound = false, audioRoute = SoundRoute.OFF))

        assertEquals(listOf("Office PC"), receiver.pcNames)
        assertEquals(listOf(video1080), host.fittedVideos)
        assertEquals(listOf(Triple(1920, 1080, 60)), host.targetModes)
        assertEquals(1, receiver.soundOffCount)
        assertEquals(0, receiver.soundFailedCount)
        assertEquals(1, receiver.updates.size)

        adapter.handleScreenSnapshot(screenWith(video4kHdr))
        assertEquals(video4kHdr, adapter.currentVideo)
        assertTrue(host.hdrModes.last())

        val ended = EndedViewing(reason = EndReason.TAKEN_OVER, what = EndedPart.PICTURE, app = null, epoch = 2L)
        adapter.handleScreenSnapshot(screenWith(picture = null, ended = ended))
        assertEquals(listOf(false), host.closeCalls)

        nowMs += 500L
        assertFalse(host.stillPicture)
    }

    @Test
    fun `detachSurface and stopActiveStreamViewer delegate cleanly to backend`() {
        val backend = FakePlayStreamBackend()
        val host = FakePlaySurfaceMediaHost()
        val adapter =
            PlaySurfaceMediaAdapter(
                connectionId = "pc-1",
                backend = backend,
                host = host,
                sink = PlayMediaOverlaySink({}, {}, {}, {}),
                clockUptimeMs = { 100L },
            )
        adapter.detachSurface()
        adapter.stopActiveStreamViewer()
        assertEquals(listOf<Surface?>(null), backend.surfaces)
        assertEquals(listOf("pc-1"), backend.stoppedIds)
    }
}
