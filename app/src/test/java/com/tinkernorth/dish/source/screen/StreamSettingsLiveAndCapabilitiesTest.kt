// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import android.view.Surface
import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.CurrentApp
import com.tinkernorth.dish.core.model.DecoderFacts
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.HostScreenEncoder
import com.tinkernorth.dish.core.model.HostScreenPipeline
import com.tinkernorth.dish.core.model.LiveReconfigurePath
import com.tinkernorth.dish.core.model.MediaCipher
import com.tinkernorth.dish.core.model.PanelFacts
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenResult
import com.tinkernorth.dish.core.model.ScreenSound
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.ScreenWriteDto
import com.tinkernorth.dish.core.model.StreamCodecPreference
import com.tinkernorth.dish.core.model.StreamFramePacing
import com.tinkernorth.dish.core.model.StreamHdrPreference
import com.tinkernorth.dish.core.model.StreamResolutionPreset
import com.tinkernorth.dish.core.model.StreamSessionModePreference
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.ViewerLink
import com.tinkernorth.dish.core.model.ViewerPhase
import com.tinkernorth.dish.core.model.ViewerSalt
import com.tinkernorth.dish.core.model.ViewerStatus
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.repository.RememberedScreenGrantRepository
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatellitePeer
import com.tinkernorth.dish.source.connection.SatelliteScreenApi
import com.tinkernorth.dish.source.store.GlobalStreamSettingsStore
import com.tinkernorth.dish.source.store.PerGameStreamSettingsStore
import com.tinkernorth.dish.source.store.SatelliteScreenFacts
import com.tinkernorth.dish.source.store.ScreenAccess
import com.tinkernorth.dish.source.store.ScreenGrantStore
import com.tinkernorth.dish.source.store.ScreenNoticeStore
import com.tinkernorth.dish.source.store.StreamQuickSettingsStore
import com.tinkernorth.dish.source.store.StreamSettingsRepository
import com.tinkernorth.dish.ui.main.LiveReconfigureBanner
import com.tinkernorth.dish.ui.main.liveReconfigureDispatchAction
import com.tinkernorth.dish.ui.screens.localDeviceStreamCapabilities
import com.tinkernorth.dish.ui.screens.satelliteStreamCapabilities
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class RecordingScreenViewer : ScreenViewer {
    override val port: Int = 50_734
    override val tag: String = "0000000000000001"
    val pacingCodes = mutableListOf<Int>()
    val frameRates = mutableListOf<Int>()

    override fun saltForThePc(): ViewerSalt = ViewerSalt("11".repeat(16))

    override fun open(offer: ViewerOffer): Boolean = true

    override fun setSound(on: Boolean) = Unit

    override fun configurePicture(
        pacingCode: Int,
        fps: Int,
    ) {
        if (pacingCode >= 0) pacingCodes += pacingCode
        if (fps > 0) frameRates += fps
    }

    override fun setSurface(surface: Surface?) = Unit

    override fun status(): ViewerStatus = ViewerStatus(ViewerPhase.STREAMING)

    override fun close() = Unit
}

@OptIn(ExperimentalCoroutinesApi::class)
class StreamSettingsLiveAndCapabilitiesTest {
    @Test
    fun `saveLiveForPc preserves sparse inheritance and never leaks active Per-Game overrides into Per-PC`() {
        val (ctx, _) = mapBackedPrefs()
        val deviceSource =
            mockk<ViewerDeviceSource>(relaxed = true) {
                every { panelState } returns MutableStateFlow(PanelFacts(3840, 2160, 120, hdr10 = true))
                every { panel() } returns PanelFacts(3840, 2160, 120, hdr10 = true)
                every { audioMaxChannels() } returns 2
            }
        val repo =
            StreamSettingsRepository(
                globalStore = GlobalStreamSettingsStore(ctx),
                perPcStore = StreamQuickSettingsStore(ctx),
                perGameStore = PerGameStreamSettingsStore(ctx),
                deviceSource = deviceSource,
            )

        // Tier 2 Per-PC has bitrate=80, Tier 3 Per-Game ("cyberpunk") has 1080p + HDR OFF.
        repo.perPcStore.updateOverride("pc-1", StreamSettingsOverride(bitrateMbps = 80))
        repo.perGameStore.update(
            "pc-1",
            "cyberpunk",
            StreamSettingsOverride(resolution = StreamResolutionPreset.FHD_1080, hdr = StreamHdrPreference.OFF),
        )

        // User edits ONLY refreshRateHz=120 mid-stream and clicks "Save for this PC".
        repo.saveLiveForPc("pc-1", StreamSettingsOverride(refreshRateHz = 120))

        val savedPc = repo.perPcStore.overrideForHost("pc-1")
        assertEquals(80, savedPc.bitrateMbps)
        assertEquals(120, savedPc.refreshRateHz)
        assertNull("Per-Game resolution must never leak into Per-PC", savedPc.resolution)
        assertNull("Per-Game HDR must never leak into Per-PC", savedPc.hdr)

        // Clicking "Save for this game" with pacing=SMOOTH merges over Per-Game without flattening Per-PC bitrate.
        repo.saveLiveForGame("pc-1", "cyberpunk", StreamSettingsOverride(pacing = StreamFramePacing.SMOOTH))
        val savedGame = repo.perGameStore.overrideFor("pc-1", "cyberpunk")
        assertEquals(StreamResolutionPreset.FHD_1080, savedGame.resolution)
        assertEquals(StreamHdrPreference.OFF, savedGame.hdr)
        assertEquals(StreamFramePacing.SMOOTH, savedGame.pacing)
        assertNull("Per-PC bitrate must remain inherited, not flattened into Per-Game", savedGame.bitrateMbps)
        assertNull("Per-PC refresh rate must remain inherited, not flattened into Per-Game", savedGame.refreshRateHz)
    }

    private class LiveSessionHarness(
        val panel: PanelFacts,
        val repo: StreamSettingsRepository,
        val controller: ScreenController,
        val viewer: RecordingScreenViewer,
        val writes: MutableList<ScreenWriteDto>,
    )

    private fun buildLiveHarness(scope: TestScope): LiveSessionHarness {
        val (ctx, _) = mapBackedPrefs()
        val panel = PanelFacts(3840, 2160, 120, hdr10 = true)
        val device = mockLiveDevice(panel)
        val repo =
            StreamSettingsRepository(
                globalStore = GlobalStreamSettingsStore(ctx),
                perPcStore = StreamQuickSettingsStore(ctx),
                perGameStore = PerGameStreamSettingsStore(ctx),
                deviceSource = device,
            )
        val api = mockk<SatelliteScreenApi>()
        val grants = ScreenGrantStore()
        val viewer = RecordingScreenViewer()
        val viewers =
            mockk<ScreenViewers> {
                every { hasHardwareAes } returns true
                every { bind() } returns viewer
            }
        val peer = SatellitePeer(DiscoveredServer("Pc", "10.0.0.5", 9876), "dev", "proof", ByteArray(32))
        val satellites = mockk<SatelliteConnectionManager> { every { peerFor("pc-1") } returns peer }
        val controller =
            ScreenController(
                api = api,
                facts = SatelliteScreenFacts(grants, ScreenNoticeStore(), streamSettings = repo),
                viewers = viewers,
                device = device,
                satellites = satellites,
                native = mockk<ControllerRepository>(relaxed = true),
                scope = scope,
                screens = PcScreenStore(),
                remembered = RememberedScreenGrantRepository(mapBackedPrefs().first, Json),
            )
        val writes = mutableListOf<ScreenWriteDto>()
        val (liveState60, liveState120) = sampleLiveStates(viewer.tag)
        coEvery { api.read("pc-1") } returns ScreenAnswer.Ok(ScreenState(epoch = 1))
        coEvery { api.write("pc-1", capture(writes)) } returnsMany
            listOf(ScreenAnswer.Ok(liveState60), ScreenAnswer.Ok(liveState120))
        controller.start()
        grants.setAccess("pc-1", ScreenAccess(1, ScreenGrant(asked = true, granted = true)))
        return LiveSessionHarness(panel, repo, controller, viewer, writes)
    }

    private fun mockLiveDevice(panel: PanelFacts): ViewerDeviceSource =
        mockk(relaxed = true) {
            every { panelState } returns MutableStateFlow(panel)
            every { panel() } returns panel
            every { decoders(any()) } returns
                listOf(DecoderFacts("c2.test.hevc", VideoCodec.HEVC, true, 3840, 2160, 120, hdr10 = true))
            every { link() } returns ViewerLink.ETHERNET
            every { soundBurstFrames() } returns 192
            every { audioMaxChannels() } returns 6
        }

    private fun sampleLiveStates(viewerTag: String): Pair<ScreenState, ScreenState> {
        val initialStream =
            ScreenStream(
                id = 77L,
                port = 9880,
                saltHex = "00".repeat(16),
                viewerTag = viewerTag,
                cipher = MediaCipher.AES_256_GCM,
                video = StreamVideo(VideoCodec.HEVC, 1920, 1080, 60),
                hasSound = true,
                reportEveryFrames = 1,
                maxFrameBytes = 1_000_000,
            )
        val state60 =
            ScreenState(
                epoch = 2,
                app = CurrentApp("game-1", starting = false),
                video = ScreenPlace.Here,
                audio = ScreenSound(ScreenPlace.Here),
                stream = initialStream,
            )
        val state120 =
            state60.copy(
                epoch = 3,
                stream = initialStream.copy(video = StreamVideo(VideoCodec.HEVC, 3840, 2160, 120)),
            )
        return state60 to state120
    }

    @Test
    fun `PcScreenSession live quickSettings emits explicit sessionMode auto, Fast Path 1 pacing, and keep updates FPS`() {
        val scope = TestScope(UnconfinedTestDispatcher())
        runTest(scope.testScheduler) {
            try {
                val harness = buildLiveHarness(scope)
                assertEquals(ScreenResult.DONE, harness.controller.playHere("pc-1", "game-1"))

                val liveOverride =
                    StreamSettingsOverride(
                        pacing = StreamFramePacing.SMOOTH,
                        sessionMode = StreamSessionModePreference.AUTO,
                    )
                val resolved = harness.repo.resolve("pc-1", "game-1", liveSession = liveOverride, panel = harness.panel)
                assertEquals(ScreenResult.DONE, harness.controller.applyLiveQuickSettings("pc-1", resolved, liveOverride))

                val liveWrite = harness.writes.last()
                assertEquals(77L, liveWrite.keep)
                assertEquals("auto", liveWrite.sessionMode)
                assertEquals("smooth", liveWrite.quickSettings?.pacingMode)
                assertEquals(0, liveWrite.quickSettings?.maxWidth)
                assertEquals(0, liveWrite.quickSettings?.maxHeight)
                assertEquals(0, liveWrite.quickSettings?.maxFps)
                assertEquals(0, liveWrite.quickSettings?.maxBitrateKbps)
                assertEquals(0, liveWrite.quickSettings?.audioChannels)
                assertEquals("auto", liveWrite.quickSettings?.codec)
                assertEquals("auto", liveWrite.quickSettings?.hdr)
                assertEquals("auto", liveWrite.quickSettings?.displayStrategy)
                val firstVideo = liveWrite.viewer?.video?.firstOrNull()
                assertEquals(listOf("420"), firstVideo?.chroma)
                assertEquals(false, liveWrite.viewer?.liveCodecSwitch)
                assertTrue(StreamFramePacing.SMOOTH.nativeCode in harness.viewer.pacingCodes)
                assertEquals(listOf(120), harness.viewer.frameRates)
            } finally {
                scope.coroutineContext.job.cancelChildren()
            }
        }
    }

    @Test
    fun `liveReconfigureDispatchAction sends Satellite Fast Path 1 without Applying pill and gates non-live hosts`() {
        val satFp1 = liveReconfigureDispatchAction(LiveReconfigurePath.FAST_PATH_1_ATOMIC, isMoonlight = false)
        assertTrue(satFp1.sendToHost)
        assertEquals(LiveReconfigureBanner.NONE, satFp1.bannerKind)

        val satFp2 = liveReconfigureDispatchAction(LiveReconfigurePath.FAST_PATH_2_IN_PLACE, isMoonlight = false)
        assertTrue(satFp2.sendToHost)
        assertEquals(LiveReconfigureBanner.APPLYING, satFp2.bannerKind)

        val satFp3 = liveReconfigureDispatchAction(LiveReconfigurePath.FAST_PATH_3_RECONNECT, isMoonlight = false)
        assertTrue(satFp3.sendToHost)
        assertEquals(LiveReconfigureBanner.SWITCHING, satFp3.bannerKind)

        val satNoLive =
            liveReconfigureDispatchAction(
                LiveReconfigurePath.FAST_PATH_2_IN_PLACE,
                isMoonlight = false,
                hostSupportsLiveReconfigure = false,
            )
        assertFalse(satNoLive.sendToHost)

        val mlFp1 = liveReconfigureDispatchAction(LiveReconfigurePath.FAST_PATH_1_ATOMIC, isMoonlight = true)
        assertFalse(mlFp1.sendToHost)
        assertEquals(LiveReconfigureBanner.NONE, mlFp1.bannerKind)
    }

    @Test
    fun `satelliteStreamCapabilities intersects local Android capabilities with Satellite D-103 host capabilities`() {
        val hdrPanel = PanelFacts(3840, 2160, 120, hdr10 = true, supportedRefreshRatesHz = setOf(60, 120))
        val allDecoders =
            listOf(
                DecoderFacts("c2.av1", VideoCodec.AV1, true, 3840, 2160, 120, hdr10 = true, chroma444 = false),
                DecoderFacts("c2.hevc", VideoCodec.HEVC, true, 3840, 2160, 120, hdr10 = true, chroma444 = false),
                DecoderFacts("c2.avc", VideoCodec.H264, true, 3840, 2160, 120, hdr10 = false, chroma444 = false),
            )

        // Local baseline never falsely advertises 4:4:4 or PyroWave.
        val local = localDeviceStreamCapabilities(hdrPanel, allDecoders)
        assertTrue(local.hdrSupported)
        assertTrue(local.av1Supported)
        assertTrue(local.hevcSupported)
        assertFalse(local.chroma444Supported)
        assertFalse(local.pyrowaveSupported)

        // Host with HEVC+H264 only, no HDR10, no virtual display, 60 Hz max, no live reconfigure.
        val limitedHost =
            HostFeatureSet(
                hasCatalog = true,
                mouseControl = true,
                keyboardControl = true,
                rumbleReturn = true,
                screen = true,
                sound = true,
                screenPipeline =
                    HostScreenPipeline(
                        hdr10Supported = false,
                        hdr10ExplicitlyUnsupported = true,
                        codecs = listOf("hevc", "h264"),
                        encoders = listOf(HostScreenEncoder("hevc", 3840, 2160, hdr10 = false, chroma444 = true)),
                        chroma444 = true,
                        pyrowave = true,
                        virtualDisplayMaxWidth = 0,
                        virtualDisplayMaxHeight = 0,
                        virtualDisplayMaxRefreshHz = 0,
                        physicalMaxRefreshHz = 60,
                        liveReconfigureSupported = false,
                        pacingModes = listOf("lowest_latency", "balanced"),
                    ),
            )
        val intersected = satelliteStreamCapabilities(hdrPanel, allDecoders, limitedHost)
        assertFalse(intersected.av1Supported)
        assertTrue(intersected.hevcSupported)
        assertFalse(intersected.hdrSupported)
        assertFalse(intersected.chroma444Supported)
        assertFalse(intersected.pyrowaveSupported)
        assertFalse(intersected.virtualDisplaySupported)
        assertFalse(intersected.liveReconfigureSupported)
        assertEquals(listOf(StreamFramePacing.LOWEST_LATENCY, StreamFramePacing.BALANCED), intersected.supportedPacingModes.toList())
        assertTrue(intersected.supportedRefreshPresetsHz.all { it <= 60 })
        assertEquals(StreamCodecPreference.H264.wire, "h264")
    }
}
