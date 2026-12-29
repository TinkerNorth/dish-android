// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import org.junit.Assert.assertEquals
import org.junit.Test

class ManualHostFormCoordinatorTest {
    @Test
    fun `formatSatelliteAddressPrefill omits default ports and preserves custom HTTP and UDP ports`() {
        assertEquals("192.168.1.50" to "", formatSatelliteAddressPrefill("192.168.1.50", 9443, 9876))
        assertEquals("192.168.1.50:9444" to "", formatSatelliteAddressPrefill("192.168.1.50", 9444, 9876))
        assertEquals("192.168.1.50" to "9900", formatSatelliteAddressPrefill("192.168.1.50", 9443, 9900))
        assertEquals("192.168.1.50:9500" to "9900", formatSatelliteAddressPrefill("192.168.1.50", 9500, 9900))
    }

    @Test
    fun `formatMoonlightAddressPrefill omits default HTTP port and preserves custom port`() {
        assertEquals("10.0.0.5", formatMoonlightAddressPrefill("10.0.0.5", MoonlightHost.DEFAULT_HTTP_PORT))
        assertEquals("10.0.0.5:48000", formatMoonlightAddressPrefill("10.0.0.5", 48000))
        assertEquals("10.0.0.5", formatMoonlightAddressPrefill("10.0.0.5", 0))
    }
}
