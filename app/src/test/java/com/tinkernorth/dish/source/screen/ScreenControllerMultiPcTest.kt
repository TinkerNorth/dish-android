// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.core.jni.ControllerRepository
import com.tinkernorth.dish.core.model.CurrentApp
import com.tinkernorth.dish.core.model.DecoderFacts
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.MediaCipher
import com.tinkernorth.dish.core.model.PanelFacts
import com.tinkernorth.dish.core.model.RememberedScreenApp
import com.tinkernorth.dish.core.model.RememberedScreenApps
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
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.ViewerLink
import com.tinkernorth.dish.core.model.ViewerPhase
import com.tinkernorth.dish.core.model.ViewerSalt
import com.tinkernorth.dish.core.model.ViewerStatus
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.repository.RememberedScreenAppsRepository
import com.tinkernorth.dish.repository.RememberedScreenGrantRepository
import com.tinkernorth.dish.repository.RememberedScreenMemory
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatellitePeer
import com.tinkernorth.dish.source.connection.SatelliteScreenApi
import com.tinkernorth.dish.source.store.SatelliteScreenFacts
import com.tinkernorth.dish.source.store.ScreenAccess
import com.tinkernorth.dish.source.store.ScreenGrantStore
import com.tinkernorth.dish.source.store.ScreenNoticeStore
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val PC_A = "satellite:mid:a"
private const val PC_B = "satellite:mid:b"

private class RecordingViewer(
    number: Int,
) : ScreenViewer {
    override val port = 50_734 + number
    override val tag = "%016x".format(number)
    private val salt = ViewerSalt("%032x".format(number))
    val soundCalls = mutableListOf<Boolean>()
    var closed = false

    override fun saltForThePc(): ViewerSalt = salt

    override fun open(offer: ViewerOffer): Boolean = true

    override fun setSound(on: Boolean) {
        soundCalls += on
    }

    override fun setSurface(surface: android.view.Surface?) = Unit

    override fun status(): ViewerStatus = ViewerStatus(ViewerPhase.STREAMING)

    override fun close() {
        closed = true
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ScreenControllerMultiPcTest {
    private val scope = TestScope(UnconfinedTestDispatcher())
    private val api = mockk<SatelliteScreenApi>()
    private val grants = ScreenGrantStore()
    private val notices = ScreenNoticeStore()
    private val native = mockk<ControllerRepository>(relaxed = true)
    private val viewersBound = mutableListOf<RecordingViewer>()
    private val viewers =
        mockk<ScreenViewers> {
            every { hasHardwareAes } returns true
            every { bind() } answers { RecordingViewer(viewersBound.size + 1).also(viewersBound::add) }
        }
    private val device =
        mockk<ViewerDeviceSource> {
            every { panel() } returns PanelFacts(1920, 1080, 60)
            every { decoders(any()) } returns listOf(DecoderFacts("hw.avc", VideoCodec.H264, true, 1920, 1080, 60))
            every { link() } returns ViewerLink.WIFI
            every { soundBurstFrames() } returns 192
            every { audioMaxChannels() } returns 2
        }
    private val satellites =
        mockk<SatelliteConnectionManager> {
            every { peerFor(PC_A) } returns SatellitePeer(DiscoveredServer("Den PC", "10.0.0.5", 9876), "dev", "p", ByteArray(32))
            every { peerFor(PC_B) } returns SatellitePeer(DiscoveredServer("Desk PC", "10.0.0.6", 9876), "dev", "p", ByteArray(32))
        }
    private val screens = PcScreenStore()
    private val prefs = mapBackedPrefs().first
    private val rememberedGrants = RememberedScreenGrantRepository(prefs, Json)
    private val rememberedApps = RememberedScreenAppsRepository(prefs, Json)
    private val controller =
        ScreenController(
            api = api,
            facts = SatelliteScreenFacts(grants, notices),
            viewers = viewers,
            device = device,
            satellites = satellites,
            native = native,
            scope = scope,
            screens = screens,
            memory = RememberedScreenMemory(rememberedGrants, rememberedApps),
        )

    private val putsA = mutableListOf<ScreenWriteDto>()
    private val putsB = mutableListOf<ScreenWriteDto>()

    private fun run(block: suspend TestScope.() -> Unit) =
        runTest(scope.testScheduler) {
            try {
                scope.block()
            } finally {
                scope.coroutineContext.job.cancelChildren()
            }
        }

    private fun stream(
        id: Long,
        viewerIndex: Int,
        withVideo: Boolean,
        withSound: Boolean = true,
    ) = ScreenStream(
        id = id,
        port = 9880,
        saltHex = "00".repeat(16),
        viewerTag = "%016x".format(viewerIndex),
        cipher = MediaCipher.AES_256_GCM,
        video = if (withVideo) StreamVideo(VideoCodec.H264, 1920, 1080, 60) else null,
        hasSound = withSound,
        reportEveryFrames = 1,
        maxFrameBytes = 1_000_000,
    )

    private suspend fun setupPcAWithSoundAlone() {
        val appsA = listOf(ScreenApp("desktop", ScreenAppKind.DESKTOP, "Desktop", running = false))
        coEvery { api.read(PC_A) } returns ScreenAnswer.Ok(ScreenState(1, apps = appsA))
        coEvery { api.read(PC_B) } returns ScreenAnswer.Ok(ScreenState(1, apps = appsA))
        controller.start()
        grants.setAccess(PC_A, ScreenAccess(1, ScreenGrant(asked = true, granted = true)))
        grants.setAccess(PC_B, ScreenAccess(2, ScreenGrant(asked = true, granted = true)))

        val soundStateA =
            ScreenState(
                epoch = 2,
                apps = appsA,
                app = CurrentApp("desktop", starting = false),
                video = ScreenPlace.Cast("cast:1", "Living room TV"),
                audio = ScreenSound(ScreenPlace.Here, SoundRoute.ONE_DEVICE),
                stream = stream(10, viewerIndex = 1, withVideo = false),
            )
        coEvery { api.write(PC_A, capture(putsA)) } returns ScreenAnswer.Ok(soundStateA)
        assertEquals(ScreenResult.DONE, controller.takeTheSoundHere(PC_A))
        putsA.clear()
        coEvery { api.write(PC_A, capture(putsA)) } returns
            ScreenAnswer.Ok(
                soundStateA.copy(
                    epoch = 3,
                    audio = ScreenSound(ScreenPlace.Nowhere, SoundRoute.OFF),
                    stream = null,
                ),
            )
    }

    @Test
    fun `taking PC B sound silences PC A sound alone with audio none and never picture`() =
        run {
            setupPcAWithSoundAlone()
            val soundStateB =
                ScreenState(
                    epoch = 2,
                    app = CurrentApp("desktop", starting = false),
                    video = ScreenPlace.Nowhere,
                    audio = ScreenSound(ScreenPlace.Here, SoundRoute.ONE_DEVICE),
                    stream = stream(20, viewerIndex = 2, withVideo = false),
                )
            coEvery { api.write(PC_B, capture(putsB)) } returns ScreenAnswer.Ok(soundStateB)

            assertEquals(ScreenResult.DONE, controller.takeTheSoundHere(PC_B))
            assertEquals(listOf(ScreenWriteDto(audio = "none", keep = 10L)), putsA)
            assertNull(screens.screenOf(PC_A)?.viewing)
            assertEquals(20L, screens.screenOf(PC_B)?.viewing?.streamId)
        }

    @Test
    fun `playing PC B picture here silences PC A sound alone with audio none`() =
        run {
            setupPcAWithSoundAlone()
            val pictureStateB =
                ScreenState(
                    epoch = 2,
                    app = CurrentApp("desktop", starting = false),
                    video = ScreenPlace.Here,
                    audio = ScreenSound(ScreenPlace.Here, SoundRoute.WITH_THE_PICTURE),
                    stream = stream(21, viewerIndex = 2, withVideo = true),
                )
            coEvery { api.write(PC_B, capture(putsB)) } returns ScreenAnswer.Ok(pictureStateB)

            assertEquals(ScreenResult.DONE, controller.play(PC_B, "desktop"))
            assertEquals(listOf(ScreenWriteDto(audio = "none", keep = 10L)), putsA)
            assertNull(screens.screenOf(PC_A)?.viewing)
            assertEquals(21L, screens.screenOf(PC_B)?.viewing?.streamId)
        }

    @Test
    fun `playing an app on PC B while PC B shows on a TV does not disturb PC A sound alone`() =
        run {
            setupPcAWithSoundAlone()
            val tvStateB =
                ScreenState(
                    epoch = 2,
                    app = CurrentApp("desktop", starting = false),
                    video = ScreenPlace.Cast("cast:2", "Bedroom TV"),
                    audio = ScreenSound(ScreenPlace.Cast("cast:2", "Bedroom TV"), SoundRoute.WITH_THE_PICTURE),
                )
            coEvery { api.read(PC_B) } returns ScreenAnswer.Ok(tvStateB)
            controller.refresh(PC_B)
            coEvery { api.write(PC_B, capture(putsB)) } returns ScreenAnswer.Ok(tvStateB.copy(epoch = 3))

            assertEquals(ScreenResult.DONE, controller.play(PC_B, "playnite"))
            assertEquals(emptyList<ScreenWriteDto>(), putsA)
            assertEquals(10L, screens.screenOf(PC_A)?.viewing?.streamId)
        }

    @Test
    fun `stopAllImmediately closes active viewer synchronously without waiting for grace period`() =
        run {
            setupPcAWithSoundAlone()
            controller.stopAllImmediately()

            assertTrue(viewersBound.first().closed)
            assertNull(screens.screenOf(PC_A)?.viewing)
            assertEquals(listOf(ScreenWriteDto(audio = "none")), putsA)
        }

    @Test
    fun `local sound mute toggles viewer audio without writing to the PC`() =
        run {
            setupPcAWithSoundAlone()
            controller.setLocalSoundMuted(PC_A, muted = true)
            controller.setLocalSoundMuted(PC_A, muted = false)

            assertEquals(listOf(true, false, true), viewersBound.first().soundCalls)
            assertEquals(emptyList<ScreenWriteDto>(), putsA)
        }

    @Test
    fun `adopting a state saves remembered apps in repository`() =
        run {
            val apps =
                listOf(
                    ScreenApp("desktop", ScreenAppKind.DESKTOP, "Desktop", running = false),
                    ScreenApp("steam", ScreenAppKind.STEAM_BIG_PICTURE, "Steam Big Picture", running = true),
                )
            coEvery { api.read(PC_A) } returns ScreenAnswer.Ok(ScreenState(1, apps = apps))
            controller.start()
            grants.setAccess(PC_A, ScreenAccess(1, ScreenGrant(asked = true, granted = true)))

            assertEquals(
                RememberedScreenApps(
                    PC_A,
                    listOf(
                        RememberedScreenApp("desktop", "desktop", "Desktop"),
                        RememberedScreenApp("steam", "steamBigPicture", "Steam Big Picture"),
                    ),
                ),
                controller.rememberedApps.value[PC_A],
            )
        }
}
