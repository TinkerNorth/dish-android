// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.core.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IpLiteralsTest {
    @Test
    fun `isPrivateHostLiteral rejects multi-digit IPv4 octets with leading zeros`() {
        val leadingZeroHosts =
            listOf(
                "010.8.8.8",
                "100.064.0.1",
                "0127.0.0.1",
                "10.00.0.1",
                "10.0.0.01",
                "192.168.01.1",
                "[010.8.8.8]",
                "fe80::010.8.8.8",
            )
        for (host in leadingZeroHosts) {
            assertFalse("expected leading-zero literal $host to be rejected", isPrivateHostLiteral(host))
        }
        assertFalse(isIpv6Literal("::ffff:010.8.8.8"))
    }

    @Test
    fun `isPrivateHostLiteral accepts canonical decimal IPv4 literals including single-digit zero octets`() {
        val acceptedHosts =
            listOf(
                "10.0.0.1",
                "100.64.0.1",
                "100.64.0.0",
                "100.127.255.255",
                "127.0.0.1",
            )
        for (host in acceptedHosts) {
            assertTrue("expected canonical private literal $host to be accepted", isPrivateHostLiteral(host))
        }
        assertFalse(isPrivateHostLiteral("100.63.255.255"))
        assertFalse(isPrivateHostLiteral("100.128.0.0"))
    }
}
