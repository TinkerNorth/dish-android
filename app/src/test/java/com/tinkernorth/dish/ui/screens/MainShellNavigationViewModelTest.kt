// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MainShellNavigationViewModelTest {
    @Test
    fun `navigation place, detail selection, sheets, and dismiss flags survive recreation`() {
        val savedState = SavedStateHandle()
        val first = MainShellNavigationViewModel(savedState)

        first.update {
            it.copy(
                place = DishPlace.CONTROLLERS,
                selectedSlotId = "slot-1",
                showingRemapForSlotId = "slot-1",
                selectedConnectionId = "pc-42",
                showAddAddressSheet = true,
                updateChipDismissed = true,
            )
        }

        val recreated = MainShellNavigationViewModel(savedState)
        val restored = recreated.state.value
        assertEquals(DishPlace.CONTROLLERS, restored.place)
        assertEquals("slot-1", restored.selectedSlotId)
        assertEquals("slot-1", restored.showingRemapForSlotId)
        assertEquals("pc-42", restored.selectedConnectionId)
        assertTrue(restored.showAddAddressSheet)
        assertTrue(restored.updateChipDismissed)
    }

    @Test
    fun `unknown persisted place falls back cleanly to HOME`() {
        val savedState = SavedStateHandle(mapOf("shell_place" to "NON_EXISTENT"))
        val restored = MainShellNavigationViewModel(savedState).state.value
        assertEquals(DishPlace.HOME, restored.place)
    }
}
