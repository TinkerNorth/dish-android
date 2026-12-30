// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.common

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.LinkState
import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionGlyphsTest {
    @Test
    fun `Connected is green`() {
        assertEquals(R.color.colorSuccess, dotColorForState(LinkState.Connected))
    }

    @Test
    fun `Connecting and Unstable share primary cyan`() {
        assertEquals(R.color.colorPrimary, dotColorForState(LinkState.Connecting))
        assertEquals(R.color.colorPrimary, dotColorForState(LinkState.Unstable))
    }

    @Test
    fun `Stale is warning amber`() {
        assertEquals(R.color.colorWarning, dotColorForState(LinkState.Stale))
    }

    @Test
    fun `Saved Ready and Found collapse to muted`() {
        assertEquals(R.color.colorMuted, dotColorForState(LinkState.Saved))
        assertEquals(R.color.colorMuted, dotColorForState(LinkState.Ready))
        assertEquals(R.color.colorMuted, dotColorForState(LinkState.Found))
    }

    @Test
    fun `chip text matches the shared LinkState vocabulary`() {
        assertEquals(R.string.chip_status_found, statusChipTextRes(LinkState.Found))
        assertEquals(R.string.chip_status_needs_pairing, statusChipTextRes(LinkState.Stale))
        assertEquals(R.string.chip_status_offline, statusChipTextRes(LinkState.Saved))
        assertEquals(R.string.chip_status_ready, statusChipTextRes(LinkState.Ready))
        assertEquals(R.string.chip_status_connecting, statusChipTextRes(LinkState.Connecting))
        assertEquals(R.string.chip_status_online, statusChipTextRes(LinkState.Connected))
        assertEquals(R.string.chip_status_unstable, statusChipTextRes(LinkState.Unstable))
    }

    @Test
    fun `every LinkState has a chip text`() {
        for (state in LinkState.entries) statusChipTextRes(state)
    }

    @Test
    fun `every LinkState has a dot color`() {
        for (state in LinkState.entries) dotColorForState(state)
    }
}
