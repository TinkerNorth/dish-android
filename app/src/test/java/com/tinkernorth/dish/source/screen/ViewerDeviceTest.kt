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
    ) = DecoderFacts(name, codec, hardware, width, 1080, fps)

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
    fun `Android's own decoders are software wherever the platform does not say`() {
        assertTrue(namesASoftwareCodec("OMX.google.h264.decoder"))
        assertTrue(namesASoftwareCodec("c2.android.avc.decoder"))
        assertFalse(namesASoftwareCodec("OMX.qcom.video.decoder.avc"))
        assertFalse(namesASoftwareCodec("c2.goldfish.h264.decoder"))
    }

    @Test
    fun `the sound device's burst is a number, or nobody knows it`() {
        assertEquals(192, burstFramesOf("192"))
        assertEquals(0, burstFramesOf(null))
        assertEquals(0, burstFramesOf("fast"))
        assertEquals(0, burstFramesOf("-1"))
    }
}
