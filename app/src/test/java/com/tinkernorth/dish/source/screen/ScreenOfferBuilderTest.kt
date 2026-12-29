// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import android.os.Build
import android.view.Surface
import com.tinkernorth.dish.core.model.DecoderFacts
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.MediaCipher
import com.tinkernorth.dish.core.model.PanelFacts
import com.tinkernorth.dish.core.model.SOUND_CHANNELS
import com.tinkernorth.dish.core.model.SOUND_CHANNELS_71
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.StreamVideo
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.ViewerLink
import com.tinkernorth.dish.core.model.ViewerPhase
import com.tinkernorth.dish.core.model.ViewerSalt
import com.tinkernorth.dish.core.model.ViewerStatus
import com.tinkernorth.dish.source.connection.SatellitePeer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenOfferBuilderTest {
    private class StubViewer(
        override val port: Int = 55000,
        override val tag: String = "vtag",
        private val salt: ViewerSalt? = ViewerSalt("0102030405060708"),
    ) : ScreenViewer {
        override fun saltForThePc(): ViewerSalt? = salt

        override fun open(offer: ViewerOffer): Boolean = true

        override fun setSurface(surface: Surface?) = Unit

        override fun setSound(on: Boolean) = Unit

        override fun status(): ViewerStatus = ViewerStatus(ViewerPhase.OPENING)

        override fun close() = Unit
    }

    private class FakeDeviceFacts(
        private val panelFacts: PanelFacts,
        private val decoderList: List<DecoderFacts>,
        private val linkValue: ViewerLink = ViewerLink.WIFI,
        private val audioChannels: Int = 6,
    ) : ViewerDeviceFactsPort {
        override fun panel(): PanelFacts = panelFacts

        override fun decoders(panel: PanelFacts): List<DecoderFacts> = decoderList

        override fun link(): ViewerLink = linkValue

        override fun soundBurstFrames(): Int = 192

        override fun audioMaxChannels(): Int = audioChannels
    }

    private val hevcDecoder =
        DecoderFacts(
            name = "c2.qti.hevc.decoder",
            codec = VideoCodec.HEVC,
            hardware = true,
            maxWidth = 3840,
            maxHeight = 2160,
            maxFps = 120,
            hdr10 = true,
        )

    private val av1Decoder =
        DecoderFacts(
            name = "c2.qti.av1.decoder",
            codec = VideoCodec.AV1,
            hardware = true,
            maxWidth = 3840,
            maxHeight = 2160,
            maxFps = 60,
            hdr10 = false,
        )

    private val peer =
        SatellitePeer(
            server = DiscoveredServer(name = "Desk", ip = "192.168.1.20", udpPort = 9876),
            deviceId = "dev-1",
            proof = "proof-hex",
            pairingKey = ByteArray(32) { 7 },
        )

    @Test
    fun `describe filters spent codecs and scales audio channels by SDK`() {
        val device = FakeDeviceFacts(PanelFacts(1920, 1080, 60, hdr10 = true), listOf(hevcDecoder, av1Decoder))
        val builderP = ScreenOfferBuilder(device, { true }, { peer }, sdkInt = Build.VERSION_CODES.P)
        val builderO = ScreenOfferBuilder(device, { true }, { peer }, sdkInt = Build.VERSION_CODES.O)

        val held = HeldViewer(viewer = StubViewer(), spent = setOf(VideoCodec.HEVC))
        val descP = requireNotNull(builderP.describe(held))
        assertEquals(listOf(VideoCodec.AV1.wire), descP.video.map { it.codec })
        assertEquals(SOUND_CHANNELS_71, descP.audio.maxChannels)

        val descO = requireNotNull(builderO.describe(held))
        assertEquals(SOUND_CHANNELS, descO.audio.maxChannels)
    }

    @Test
    fun `offerFor rejects missing peer or unsupported codec and negotiates HDR10`() {
        val device = FakeDeviceFacts(PanelFacts(2560, 1440, 120, hdr10 = true), listOf(hevcDecoder, av1Decoder))
        val builder = ScreenOfferBuilder(device, { true }, { id -> if (id == "sat:1") peer else null })
        val hevcStream =
            ScreenStream(
                id = 1L,
                port = 9880,
                saltHex = "00".repeat(8),
                viewerTag = "vtag",
                cipher = MediaCipher.CHACHA20_POLY1305,
                video = StreamVideo(VideoCodec.HEVC, 2560, 1440, 120),
                hasSound = true,
                reportEveryFrames = 1,
                maxFrameBytes = 1024 * 1024,
            )

        assertNull(builder.offerFor("sat:missing", hevcStream))

        val okOffer = builder.offerFor("sat:1", hevcStream)
        assertNotNull(okOffer)
        assertTrue(okOffer!!.allowHdr10)
        assertEquals("c2.qti.hevc.decoder", okOffer.decoderName)

        val av1Offer = builder.offerFor("sat:1", hevcStream.copy(video = StreamVideo(VideoCodec.AV1, 1920, 1080, 60)))
        assertFalse(av1Offer!!.allowHdr10)
    }
}
