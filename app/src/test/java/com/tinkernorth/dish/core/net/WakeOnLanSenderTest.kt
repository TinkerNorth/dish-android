// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WakeOnLanSenderTest {
    @Test
    fun `buildWakeOnLanPacket creates 102-byte magic packet and rejects invalid MACs`() {
        assertNull(buildWakeOnLanPacket(""))
        assertNull(buildWakeOnLanPacket("00:00:00:00:00:00"))
        assertNull(buildWakeOnLanPacket("FF:FF:FF:FF:FF:FF"))
        assertNull(buildWakeOnLanPacket("not-a-mac"))

        val packet = buildWakeOnLanPacket("aa-bb-cc-dd-ee-ff")
        assertNotNull(packet)
        assertEquals(WOL_MAGIC_PACKET_BYTES, packet!!.size)
        for (i in 0 until 6) assertEquals(0xFF.toByte(), packet[i])
        val expectedMac = byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xDD.toByte(), 0xEE.toByte(), 0xFF.toByte())
        for (rep in 0 until 16) {
            for (b in 0 until 6) {
                assertEquals(expectedMac[b], packet[6 + rep * 6 + b])
            }
        }
    }

    @Test
    fun `directedBroadcastForIpv4 computes slash-24 broadcast only for private IPv4 literals`() {
        assertEquals("192.168.1.255", directedBroadcastForIpv4(" 192.168.1.42 "))
        assertEquals("10.0.5.255", directedBroadcastForIpv4("10.0.5.1"))
        assertNull(directedBroadcastForIpv4(null))
        assertNull(directedBroadcastForIpv4("   "))
        assertNull(directedBroadcastForIpv4("8.8.8.8"))
        assertNull(directedBroadcastForIpv4("fe80::1"))
        assertNull(directedBroadcastForIpv4("gaming.local"))
    }

    @Test
    fun `sendWakeOnLan rejects invalid MAC without opening a socket`() {
        assertFalse(sendWakeOnLan("invalid-mac", hostIp = "192.168.1.42"))
    }
}
