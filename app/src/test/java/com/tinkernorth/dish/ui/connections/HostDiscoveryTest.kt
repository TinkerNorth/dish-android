// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import com.tinkernorth.dish.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HostDiscoveryTest {
    @Test
    fun `a picker that scans by itself shows no note`() {
        assertNull(hostDiscoveryNote(HostDiscovery.InApp))
    }

    @Test
    fun `a picker missing the grant keeps the Nearby devices note`() {
        assertEquals(R.string.bt_scan_permission_note, hostDiscoveryNote(HostDiscovery.NeedsNearbyPermission))
    }

    @Test
    fun `a picker that cannot scan says where a new host pairs`() {
        assertEquals(R.string.bt_scan_system_settings_note, hostDiscoveryNote(HostDiscovery.SystemSettings))
    }
}
