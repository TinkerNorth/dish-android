// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.core.model.MediaCipher
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.ViewerDisplayDto
import com.tinkernorth.dish.core.model.ViewerSalt
import com.tinkernorth.dish.core.model.ViewerVideoDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerDeviceTest {
    private fun decoder(
        name: String,
        codec: VideoCodec,
        hardware: Boolean = true,
        width: Int = 1920,
        fps: Int = 60,
        lowLatency: Boolean = false,
        alias: Boolean = false,
        excluded: Boolean = false,
    ) = DecoderFacts(name, codec, hardware, width, 1080, fps, lowLatency, alias, excluded)

    @Test
    fun `hardware decoders only, the better codec first, the largest of each`() {
        val offered =
            decodersToOffer(
                listOf(
                    decoder("soft.avc", VideoCodec.H264, hardware = false, width = 4096),
                    decoder("hw.avc.small", VideoCodec.H264),
                    decoder("hw.avc", VideoCodec.H264, width = 4096),
                    decoder("hw.hevc.dead", VideoCodec.HEVC, width = 8192, fps = 0),
                    decoder("hw.hevc", VideoCodec.HEVC),
                ),
            )
        assertEquals(listOf("hw.hevc", "hw.avc"), offered.map { it.name })
        assertEquals(emptyList<DecoderFacts>(), decodersToOffer(listOf(decoder("soft", VideoCodec.HEVC, hardware = false))))
    }

    @Test
    fun `the descriptor holds the panel wide, whichever way the phone is held`() {
        val viewer =
            viewerDescriptor(
                port = 50_734,
                salt = ViewerSalt("5a".repeat(16)),
                panel = PanelFacts(1080, 2400, 120),
                decoders = listOf(decoder("hw.hevc", VideoCodec.HEVC, width = 3840, fps = 120)),
                link = ViewerLink.WIFI,
                hasHardwareAes = true,
            )
        assertEquals(ViewerDisplayDto(2400, 1080, 120), viewer.display)
        assertEquals(listOf(ViewerVideoDto("hevc", 3840, 1080, 120)), viewer.video)
        assertEquals(listOf("aes256gcm", "chacha20poly1305"), viewer.aead)
        assertEquals("wifi", viewer.link)
        assertEquals(50_734, viewer.port)
        assertEquals("5a".repeat(16), viewer.salt.hex)
        assertFalse(viewer.toString().contains("5a5a"))
    }

    @Test
    fun `AES is offered only where the CPU runs it`() {
        assertEquals(listOf(MediaCipher.CHACHA20_POLY1305), ciphersToOffer(hasHardwareAes = false))
    }

    @Test
    fun `a decoder's rate is asked for at the largest picture the panel can use`() {
        val panel = PanelFacts(1920, 1080, 60)
        assertEquals(1920 to 1080, largestUsefulPicture(4096, 2304, panel))
        assertEquals(1280 to 720, largestUsefulPicture(1280, 720, panel))
    }

    @Test
    fun `the link is what the active network says, and a plain one is Wi-Fi`() {
        assertEquals(ViewerLink.WIFI, viewerLinkOf(ethernet = false, usb = false))
        assertEquals(ViewerLink.ETHERNET, viewerLinkOf(ethernet = true, usb = false))
        assertEquals(ViewerLink.USB, viewerLinkOf(ethernet = true, usb = true))
    }

    @Test
    fun `Android's own and OEM software decoders are recognized wherever the platform does not say`() {
        val software =
            listOf(
                "OMX.google.h264.decoder",
                "c2.android.avc.decoder",
                "OMX.qcom.video.decoder.hevcswvdec",
                "OMX.qcom.video.decoder.avcswvdec",
                "omx.qcom.video.decoder.sw.avc",
                "OMX.SEC.avc.sw.dec",
                "OMX.SEC.hevc.sw.dec",
                "OMX.ffmpeg.h264.decoder",
                "OMX.ittiam.video.decoder.avc",
                "OMX.sprd.soft.h264.decoder",
                "OMX.rk.soft.avc.decoder",
            )
        for (name in software) assertTrue(name, namesASoftwareCodec(name))
        val hardware =
            listOf(
                "OMX.qcom.video.decoder.avc",
                "OMX.qcom.video.decoder.hevc",
                "OMX.Exynos.avc.dec",
                "c2.qti.avc.decoder",
                "c2.goldfish.h264.decoder",
            )
        for (name in hardware) assertFalse(name, namesASoftwareCodec(name))
    }

    @Test
    fun `the sound device's burst is a number, or nobody knows it`() {
        assertEquals(192, burstFramesOf("192"))
        assertEquals(0, burstFramesOf(null))
        assertEquals(0, burstFramesOf("fast"))
        assertEquals(0, burstFramesOf("-1"))
    }

    @Test
    fun `equal-resolution decoders prefer low-latency, canonical and Codec2 over legacy OMX`() {
        val offered =
            decodersToOffer(
                listOf(
                    decoder("OMX.qcom.video.decoder.hevc", VideoCodec.HEVC, width = 3840),
                    decoder("c2.qti.hevc.decoder.alias", VideoCodec.HEVC, width = 3840, alias = true),
                    decoder("c2.qti.hevc.decoder", VideoCodec.HEVC, width = 3840),
                    decoder("c2.qti.hevc.decoder.low_latency", VideoCodec.HEVC, width = 3840, lowLatency = true),
                    decoder("OMX.qcom.video.decoder.avc", VideoCodec.H264, width = 3840),
                    decoder("c2.qti.avc.decoder", VideoCodec.H264, width = 3840, alias = true),
                    decoder("c2.qti.avc.decoder.canonical", VideoCodec.H264, width = 3840),
                ),
            )
        assertEquals(listOf("c2.qti.hevc.decoder.low_latency", "c2.qti.avc.decoder.canonical"), offered.map { it.name })
        val codec2OverOmx =
            decodersToOffer(
                listOf(
                    decoder("OMX.MTK.VIDEO.DECODER.AVC", VideoCodec.H264, width = 3840),
                    decoder("c2.mtk.avc.decoder", VideoCodec.H264, width = 3840),
                ),
            )
        assertEquals(listOf("c2.mtk.avc.decoder"), codec2OverOmx.map { it.name })
    }

    @Test
    fun `secure and tunneled-required decoders are excluded`() {
        assertTrue(isExcludedDecoder("c2.qti.avc.decoder.secure", securePlayback = false, tunneledRequired = false))
        assertTrue(isExcludedDecoder("OMX.qcom.video.decoder.avc.secure.low_latency", securePlayback = false, tunneledRequired = false))
        assertTrue(isExcludedDecoder("c2.vendor.avc", securePlayback = true, tunneledRequired = false))
        assertTrue(isExcludedDecoder("c2.vendor.avc.tunneled", securePlayback = false, tunneledRequired = true))
        assertFalse(isExcludedDecoder("c2.amlogic.avc.decoder", securePlayback = false, tunneledRequired = false))

        val offered =
            decodersToOffer(
                listOf(
                    decoder("c2.qti.hevc.decoder.secure", VideoCodec.HEVC, width = 4096),
                    decoder("c2.qti.hevc.decoder.tunneled", VideoCodec.HEVC, width = 4096, excluded = true),
                    decoder("c2.qti.hevc.decoder", VideoCodec.HEVC, width = 3840),
                ),
            )
        assertEquals(listOf("c2.qti.hevc.decoder"), offered.map { it.name })
    }

    @Test
    fun `non-16-aligned phone panels align down and fall back to supported reference sizes`() {
        val phone2340 = PanelFacts(2340, 1080, 120)
        val bounds = VideoBounds(maxWidth = 4096, maxHeight = 2304, widthAlignment = 16, heightAlignment = 16)
        assertEquals(2336 to 1072, probeSizesFor(bounds, phone2340).first())

        val strict16AlignedRate =
            supportedFrameRateFor(
                bounds = bounds,
                panel = phone2340,
                isSizeSupported = { w, h -> w % 16 == 0 && h % 16 == 0 },
                maxRateFor = { w, h -> if (w == 2336 && h == 1072) 120 else 0 },
            )
        assertEquals(120, strict16AlignedRate)

        val phone2400 = PanelFacts(2400, 1080, 120)
        val referenceFallbackRate =
            supportedFrameRateFor(
                bounds = VideoBounds(maxWidth = 4096, maxHeight = 2160, widthAlignment = 2, heightAlignment = 2),
                panel = phone2400,
                isSizeSupported = { w, h -> w == 1920 && h == 1080 },
                maxRateFor = { w, h -> if (w == 1920 && h == 1080) 120 else 0 },
            )
        assertEquals(120, referenceFallbackRate)

        val hdFallbackRate =
            supportedFrameRateFor(
                bounds = bounds,
                panel = phone2400,
                isSizeSupported = { w, h -> w == 1280 && h == 720 },
                maxRateFor = { w, h -> if (w == 1280 && h == 720) 60 else 0 },
            )
        assertEquals(60, hdFallbackRate)
    }

    @Test
    fun `fallback panel uses positive display metrics or a 1080p60 default`() {
        assertEquals(PanelFacts(2400, 1080, 60), fallbackPanel(2400, 1080))
        assertEquals(PanelFacts(1920, 1080, 60), fallbackPanel(0, 0))
        assertEquals(PanelFacts(1920, 1080, 60), fallbackPanel(1920, -1))
    }
}
