// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.ui.common.StatusMarkKind
import com.tinkernorth.dish.ui.common.StatusTone
import com.tinkernorth.dish.ui.screens.showNoControllersEmptyFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControllerCardStatusTest {
    @Test
    fun `default satellite slot capacity is 16 and moonlight is 4`() {
        assertEquals(16, DEFAULT_SATELLITE_MAX_SLOTS)
        assertEquals(4, DEFAULT_MOONLIGHT_MAX_SLOTS)
        assertEquals(16, SlotAssignment(slotNumber = 1).maxSlots)
    }

    @Test
    fun `unbound physical controller shows connected status, Not bound sends-to, and filled Bind action`() {
        val row =
            ControllerRow(
                slot = ControllerSlot(id = "7", inputType = SlotInputType.PHYSICAL, name = "DualSense", physicalDeviceId = 7),
                connections = emptyList(),
            )
        val card = mapControllerCard(row)
        assertEquals(StatusMarkKind.RING, card.status.mark)
        assertEquals(StatusTone.PRIMARY, card.status.tone)
        assertEquals(StatusMarkKind.DASH, card.sendsTo.mark)
        assertTrue(card.sendsTo.muted)
        assertEquals(R.string.card_action_bind, card.actionBar.primaryLabelRes)
        assertEquals(CardButtonEmphasis.FILLED, card.actionBar.emphasis)
    }

    @Test
    fun `streaming controller reports dynamic maxSlots from server session facts`() {
        val pc =
            ConnectionSummary(
                id = "sat-1",
                kind = ConnectionKind.SATELLITE,
                label = "Desk",
                detail = "",
                live = LinkState.Connected,
                boundSlotIds = listOf("7"),
            )
        val row =
            ControllerRow(
                slot =
                    ControllerSlot(
                        id = "7",
                        inputType = SlotInputType.PHYSICAL,
                        name = "DualSense",
                        physicalDeviceId = 7,
                        boundConnectionId = pc.id,
                        boundStatus = pc,
                    ),
                connections = listOf(pc),
                slotAssignment = SlotAssignment(slotNumber = 3, maxSlots = 12, registered = true),
            )
        val card = mapControllerCard(row)
        assertEquals(StatusMarkKind.DOT, card.status.mark)
        assertEquals(StatusTone.SUCCESS, card.status.tone)
        assertEquals(3, card.sendsTo.prefix?.intArg1)
        assertEquals(12, card.sendsTo.prefix?.intArg2)
    }

    @Test
    fun `empty state shows when no physical controllers exist and virtual pad is unbound`() {
        val idle = MainUiState()
        assertTrue(showNoControllersEmptyFor(idle))

        val boundVirtual =
            idle.copy(
                slots =
                    listOf(
                        ControllerSlot(
                            id = VIRTUAL_SLOT_ID,
                            inputType = SlotInputType.VIRTUAL,
                            name = "On-screen",
                            boundConnectionId = "sat-1",
                        ),
                    ),
            )
        assertFalse(showNoControllersEmptyFor(boundVirtual))

        val withPhysical =
            idle.copy(
                slots =
                    idle.slots +
                        ControllerSlot(id = "4", inputType = SlotInputType.PHYSICAL, name = "Xbox", physicalDeviceId = 4),
            )
        assertFalse(showNoControllersEmptyFor(withPhysical))
    }
}
