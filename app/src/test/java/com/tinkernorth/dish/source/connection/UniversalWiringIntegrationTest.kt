// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.connection

import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.HostProtocolKind
import com.tinkernorth.dish.core.net.ProtocolHostCandidate
import com.tinkernorth.dish.core.net.ProtocolProbeGateway
import com.tinkernorth.dish.core.net.UniversalHostProber
import com.tinkernorth.dish.core.net.WOL_MAGIC_PACKET_BYTES
import com.tinkernorth.dish.core.net.buildWakeOnLanPacket
import com.tinkernorth.dish.core.net.directedBroadcastForIpv4
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.MoonlightVendor
import com.tinkernorth.dish.ui.connections.deduplicateDiscoveredPeers
import com.tinkernorth.dish.ui.setup.FastTrackCompletionAction
import com.tinkernorth.dish.ui.setup.resolveFastTrackPlan
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Integration tests covering the live D-98 / D-101 / D-102 production wiring (AND-P1-6):
 * multi-protocol host deduplication, UniversalHostProber auto-detection, Wake-on-LAN packet
 * generation, and PC-First Fast-Track Onboarding plans.
 */
class UniversalWiringIntegrationTest {
    @Test
    fun `deduplicateDiscoveredPeers collapses same-IP Satellite and Sunshine hosts preferring Satellite`() {
        val sat =
            DiscoveredServer(
                name = "Desk PC",
                ip = "192.168.1.42",
                udpPort = 9876,
                httpPort = 9443,
                machineId = "m1",
                macAddress = "AA:BB:CC:DD:EE:FF",
            )
        val ml =
            MoonlightHost(
                name = "Desk PC Sunshine",
                address = "192.168.1.42",
                httpPort = 47989,
                vendor = MoonlightVendor.SUNSHINE,
                macAddress = "AA:BB:CC:DD:EE:FF",
            )
        val (keptSat, keptMl) =
            deduplicateDiscoveredPeers(
                satDiscovered = listOf(sat),
                mlDiscovered = listOf(ml),
                knownConnections = emptyList(),
                pairedMoonlightIds = emptySet(),
                preferredProtocols = emptyMap(),
            )
        assertEquals(1, keptSat.size)
        assertEquals(0, keptMl.size)
    }

    @Test
    fun `deduplicateDiscoveredPeers preserves paired Moonlight host over unpaired Satellite on same IP`() {
        val sat = DiscoveredServer(name = "Desk PC", ip = "192.168.1.42", machineId = "m1")
        val ml = MoonlightHost(name = "Desk PC Apollo", address = "192.168.1.42", httpPort = 47989, vendor = MoonlightVendor.APOLLO)
        val (keptSat, keptMl) =
            deduplicateDiscoveredPeers(
                satDiscovered = listOf(sat),
                mlDiscovered = listOf(ml),
                knownConnections = emptyList(),
                pairedMoonlightIds = setOf(ml.id),
                preferredProtocols = emptyMap(),
            )
        assertEquals(0, keptSat.size)
        assertEquals(1, keptMl.size)
    }

    @Test
    fun `UniversalHostProber detects Sunshine when Satellite does not answer`() =
        runTest {
            val prober = UniversalHostProber(SunshineOnlyProbeGateway())
            val result = prober.probe("192.168.1.50")
            assertNotNull(result)
            assertEquals(HostProtocolKind.SUNSHINE_APOLLO, result?.protocol)
            assertEquals(47989, result?.port)
            assertEquals("AA:BB:CC:DD:EE:01", result?.macAddress)
        }

    @Test
    fun `WakeOnLan packet and directed broadcast build cleanly`() {
        val packet = buildWakeOnLanPacket("aa-bb-cc-dd-ee-ff")
        assertNotNull(packet)
        assertEquals(WOL_MAGIC_PACKET_BYTES, packet?.size)
        assertEquals("192.168.1.255", directedBroadcastForIpv4("192.168.1.42"))
    }

    @Test
    fun `FastTrackOnboarding resolves 2-tap play plans for Phone and Tablet`() {
        val withPad = resolveFastTrackPlan(pcSupportsPlay = true, detectedPadName = "DualSense")
        assertEquals(FastTrackCompletionAction.BIND_PAD_AND_START_PLAYING, withPad.primaryAction)
        assertTrue(withPad.estimatedTapsToPlay <= 2)

        val touchOnly = resolveFastTrackPlan(pcSupportsPlay = true, detectedPadName = null)
        assertEquals(FastTrackCompletionAction.START_PLAYING, touchOnly.primaryAction)
        assertTrue(touchOnly.estimatedTapsToPlay <= 2)
    }

    private class SunshineOnlyProbeGateway : ProtocolProbeGateway {
        override suspend fun probeSatellite(
            host: String,
            port: Int,
            timeoutMs: Int,
        ): ProtocolHostCandidate? = null

        override suspend fun probeMoonlight(
            host: String,
            port: Int,
            timeoutMs: Int,
        ): ProtocolHostCandidate =
            ProtocolHostCandidate(
                id = "moonlight:$host:$port",
                name = "Gaming Rig",
                address = host,
                port = port,
                protocol = HostProtocolKind.SUNSHINE_APOLLO,
                vendor = MoonlightVendor.SUNSHINE,
                macAddress = "AA:BB:CC:DD:EE:01",
            )

        override suspend fun probePunktfunk(
            host: String,
            port: Int,
            timeoutMs: Int,
        ): ProtocolHostCandidate? = null
    }
}
