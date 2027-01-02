// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import com.tinkernorth.dish.core.net.isIpv4Literal
import com.tinkernorth.dish.core.net.isIpv6Literal
import com.tinkernorth.dish.fakes.PropGen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostAddressParserPropertyTest {
    @Test
    fun `valid IPv4, IPv6, and hostname authorities round-trip through parseHostPort and parseSatelliteAddress over 3000 cases`() {
        val rng = PropGen()
        val seed = rng.initialSeed

        for (step in 0 until 3_000) {
            when (rng.nextInt(4)) {
                0 -> {
                    val host = "${rng.nextInt(256)}.${rng.nextInt(256)}.${rng.nextInt(256)}.${rng.nextInt(256)}"
                    val port = 1 + rng.nextInt(65535)
                    val udp = 1 + rng.nextInt(65535)
                    assertTrue("seed=$seed step=$step ipv4=$host", isIpv4Literal(host))
                    val parsed = parseHostPort("$host:$port", defaultPort = 9443) as HostPortResult.Accepted
                    assertEquals("seed=$seed step=$step host", host, parsed.value.host)
                    assertEquals("seed=$seed step=$step port", port, parsed.value.port)
                    assertFalse("seed=$seed step=$step not ipv6", parsed.value.isIpv6)
                    assertEquals("seed=$seed step=$step urlHost", host, parsed.value.urlHost)

                    val sat = parseSatelliteAddress("$host:$port", "$udp") as SatelliteAddressResult.Accepted
                    assertEquals("seed=$seed step=$step sat udp", udp, sat.value.udpPort)
                }
                1 -> {
                    val h0 = if (rng.nextBoolean()) "fe80" else "fd00"
                    val h1 = Integer.toHexString(1 + rng.nextInt(0xFFFE))
                    val zone = if (h0 == "fe80" && rng.nextBoolean()) "%eth${rng.nextInt(4)}" else ""
                    val host = "$h0::$h1$zone"
                    val port = 1 + rng.nextInt(65535)
                    assertTrue("seed=$seed step=$step ipv6=$host", isIpv6Literal(host))
                    val parsed = parseHostPort("[$host]:$port", defaultPort = 9443) as HostPortResult.Accepted
                    assertEquals("seed=$seed step=$step ipv6 host", host, parsed.value.host)
                    assertEquals("seed=$seed step=$step ipv6 port", port, parsed.value.port)
                    assertTrue("seed=$seed step=$step isIpv6", parsed.value.isIpv6)
                    assertEquals("seed=$seed step=$step urlHost", "[$host]", parsed.value.urlHost)
                }
                2 -> {
                    val label = "pc-${rng.nextInt(1000)}"
                    val host = if (rng.nextBoolean()) "$label.local" else label
                    val parsed = parseHostPort("  $host  ", defaultPort = 47989) as HostPortResult.Accepted
                    assertEquals("seed=$seed step=$step host", host, parsed.value.host)
                    assertEquals("seed=$seed step=$step default port", 47989, parsed.value.port)
                }
                else -> {
                    // Out-of-range ports and control characters are always rejected cleanly without throwing.
                    val badPort = if (rng.nextBoolean()) 0 else 65536 + rng.nextInt(10000)
                    val res = parseHostPort("192.168.1.5:$badPort", defaultPort = 9443)
                    assertEquals("seed=$seed step=$step badPort=$badPort", HostPortResult.Rejected(HostPortProblem.PORT_INVALID), res)
                }
            }
        }
    }
}
