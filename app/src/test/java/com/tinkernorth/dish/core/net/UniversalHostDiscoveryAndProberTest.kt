// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import com.tinkernorth.dish.core.net.moonlight.CODEC_SUPPORT_AV1
import com.tinkernorth.dish.core.net.moonlight.ML_MOD_CTRL
import com.tinkernorth.dish.core.net.moonlight.ML_MOD_SHIFT
import com.tinkernorth.dish.core.net.moonlight.MoonlightAnnounceConfig
import com.tinkernorth.dish.core.net.moonlight.MoonlightEvent
import com.tinkernorth.dish.core.net.moonlight.MoonlightVendor
import com.tinkernorth.dish.core.net.moonlight.ServerInfo
import com.tinkernorth.dish.core.net.moonlight.androidKeyCodeToHidUsage
import com.tinkernorth.dish.core.net.moonlight.announceSdp
import com.tinkernorth.dish.core.net.moonlight.decodeMoonlightEvent
import com.tinkernorth.dish.core.net.moonlight.detectMoonlightVendor
import com.tinkernorth.dish.core.net.moonlight.frameFecStatus
import com.tinkernorth.dish.core.net.moonlight.hidUsageToWin32Vk
import com.tinkernorth.dish.core.net.moonlight.keyEvent
import com.tinkernorth.dish.core.net.moonlight.mouseHScroll
import com.tinkernorth.dish.core.net.moonlight.mouseMoveAbs
import com.tinkernorth.dish.core.net.moonlight.penEvent
import com.tinkernorth.dish.core.net.moonlight.requestIdrFrame
import com.tinkernorth.dish.core.net.moonlight.requestRfi
import com.tinkernorth.dish.core.net.moonlight.surroundAudioInfoFor
import com.tinkernorth.dish.core.net.moonlight.touchEvent
import com.tinkernorth.dish.core.net.moonlight.utf8TextPackets
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

private class FakeProbeGateway : ProtocolProbeGateway {
    override suspend fun probeSatellite(
        host: String,
        port: Int,
        timeoutMs: Int,
    ): ProtocolHostCandidate? =
        if (host == "10.0.0.5") {
            ProtocolHostCandidate("sat-1", "Den PC", host, port, HostProtocolKind.SATELLITE)
        } else {
            null
        }

    override suspend fun probeMoonlight(
        host: String,
        port: Int,
        timeoutMs: Int,
    ): ProtocolHostCandidate =
        ProtocolHostCandidate("ml-1", "Den Apollo", host, port, HostProtocolKind.SUNSHINE_APOLLO, vendor = MoonlightVendor.APOLLO)

    override suspend fun probePunktfunk(
        host: String,
        port: Int,
        timeoutMs: Int,
    ): ProtocolHostCandidate? = null
}

class UniversalHostDiscoveryAndProberTest {
    @Test
    fun `HostDeduplicator merges duplicate LAN IP and MAC candidates by priority order`() {
        val candidates =
            listOf(
                ProtocolHostCandidate(
                    id = "ml-1",
                    name = "Desk Sunshine",
                    address = "192.168.1.40",
                    port = 47989,
                    protocol = HostProtocolKind.SUNSHINE_APOLLO,
                    vendor = MoonlightVendor.SUNSHINE,
                    macAddress = "AA:BB:CC:DD:EE:FF",
                ),
                ProtocolHostCandidate(
                    id = "pf-1",
                    name = "Desk Punktfunk",
                    address = "192.168.1.40",
                    port = 47990,
                    protocol = HostProtocolKind.PUNKTFUNK,
                    macAddress = "aa-bb-cc-dd-ee-ff",
                ),
                ProtocolHostCandidate(
                    id = "sat-1",
                    name = "Desk Satellite",
                    address = "192.168.1.40",
                    port = 9443,
                    protocol = HostProtocolKind.SATELLITE,
                    macAddress = "aa:bb:cc:dd:ee:ff",
                ),
                ProtocolHostCandidate(
                    id = "pf-2",
                    name = "Linux Box",
                    address = "192.168.1.88",
                    port = 47990,
                    protocol = HostProtocolKind.PUNKTFUNK,
                ),
            )
        val cards = deduplicateHostCandidates(candidates)
        assertEquals(2, cards.size)
        val desk = cards.first { it.macAddress == "AA:BB:CC:DD:EE:FF" }
        assertEquals(HostProtocolKind.SATELLITE, desk.primary.protocol)
        assertEquals(3, desk.availableProtocols.size)
        assertEquals(
            listOf(HostProtocolKind.SATELLITE, HostProtocolKind.PUNKTFUNK, HostProtocolKind.SUNSHINE_APOLLO),
            desk.availableProtocols.map { it.protocol },
        )
    }

    @Test
    fun `UniversalHostProber probes protocols in parallel and fast-paths explicit ports`() =
        runBlocking {
            val prober = UniversalHostProber(FakeProbeGateway())
            val both = prober.probe("10.0.0.5")
            assertNotNull(both)
            assertEquals(HostProtocolKind.SATELLITE, both!!.protocol)
            assertEquals(2, both.allDetected.size)

            val explicitPort = prober.probe("10.0.0.9:47989")
            assertNotNull(explicitPort)
            assertEquals(HostProtocolKind.SUNSHINE_APOLLO, explicitPort!!.protocol)
            assertEquals(1, explicitPort.allDetected.size)
        }

    @Test
    fun `Moonlight vendor detection, SDP announce, surround bitmask, and extended control encoders match spec`() {
        val base = ServerInfo("PC", "u1", 0, 0, "FREE", 47984, 47989, null, null)
        assertEquals(MoonlightVendor.APOLLO, detectMoonlightVendor(base.copy(vendorHint = "apollo 1.2", supportsVirtualDisplay = true)))
        assertEquals(MoonlightVendor.VIBEPOLLO, detectMoonlightVendor(base.copy(vendorHint = "vibepollo 0.4")))
        assertEquals(MoonlightVendor.WOLF, detectMoonlightVendor(base.copy(vendorHint = "Wolf-0.9")))
        assertEquals(MoonlightVendor.PUNKTFUNK, detectMoonlightVendor(base.copy(vendorHint = "Punktfunk")))
        assertEquals(MoonlightVendor.SUNSHINE, detectMoonlightVendor(base.copy(serverCodecModeSupport = CODEC_SUPPORT_AV1)))

        val sdp =
            announceSdp(
                MoonlightAnnounceConfig(
                    width = 2560,
                    height = 1440,
                    fps = 120,
                    bitStreamFormat = 2,
                    hdr10 = true,
                    chroma444 = true,
                    audioChannels = 6,
                    doubleRefresh = true,
                ),
            )
        assertTrue(sdp.contains("a=x-nv-vqos[0].bitStreamFormat:2"))
        assertTrue(sdp.contains("a=x-nv-video[0].dynamicRangeMode:1"))
        assertTrue(sdp.contains("a=x-nv-video[0].chromaSamplingType:1"))
        assertTrue(sdp.contains("a=x-nv-video[0].clientRefreshRateX100:24000"))
        assertEquals((0x3F shl 16) or 6, surroundAudioInfoFor(6))
        assertEquals((0x63F shl 16) or 8, surroundAudioInfoFor(8))

        assertEquals(0x04, androidKeyCodeToHidUsage(29))
        assertEquals(0x41, hidUsageToWin32Vk(0x04))
        assertEquals(18, keyEvent(down = true, virtualKeyCode = 0x41, modifiers = ML_MOD_CTRL or ML_MOD_SHIFT).size)
        assertEquals(22, mouseMoveAbs(x = 960, y = 540, referenceWidth = 1920, referenceHeight = 1080).size)
        assertEquals(14, mouseHScroll(120).size)
        assertEquals(1, utf8TextPackets("hello").size)
        assertEquals(40, touchEvent(1, 0, 0.5f, 0.5f, 0.8f).size)
        assertEquals(40, penEvent(1, 1, 0, 0.25f, 0.75f, 0.5f).size)
        assertEquals(20, requestRfi(10L, 12L).size)
        assertEquals(8, requestIdrFrame().size)
        assertEquals(24, frameFecStatus(1, 5, 4, 1, 1, 100).size)
    }

    @Test
    fun `Moonlight inbound adaptive triggers, player LEDs, and HDR mode events parse cleanly`() {
        val adaptiveBuf =
            ByteBuffer
                .allocate(29)
                .order(ByteOrder.LITTLE_ENDIAN)
                .apply {
                    putShort(0x5503)
                    putShort(25)
                    putShort(0)
                    put(0x04)
                    put(ByteArray(11) { 1 })
                    put(ByteArray(11) { 2 })
                }.array()
        val adaptive = decodeMoonlightEvent(adaptiveBuf) as MoonlightEvent.AdaptiveTriggers
        assertEquals(0, adaptive.controllerNumber)
        assertEquals(0x04, adaptive.eventFlags)

        val ledsBuf =
            ByteBuffer
                .allocate(7)
                .order(ByteOrder.LITTLE_ENDIAN)
                .apply {
                    putShort(0x5504)
                    putShort(3)
                    putShort(1)
                    put(0x02)
                }.array()
        val leds = decodeMoonlightEvent(ledsBuf) as MoonlightEvent.PlayerLeds
        assertEquals(1, leds.controllerNumber)
        assertEquals(0x02, leds.ledMask)

        val hdrBuf =
            ByteBuffer
                .allocate(5)
                .order(ByteOrder.LITTLE_ENDIAN)
                .apply {
                    putShort(0x010E)
                    putShort(1)
                    put(1)
                }.array()
        val hdr = decodeMoonlightEvent(hdrBuf) as MoonlightEvent.HdrMode
        assertTrue(hdr.enabled)
    }
}
