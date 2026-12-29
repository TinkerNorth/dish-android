// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.lifecycle.SavedStateHandle
import com.tinkernorth.dish.composer.ShellEntry
import com.tinkernorth.dish.composer.ShellPlace
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.ui.main.DishDeepLink
import io.mockk.spyk
import io.mockk.verify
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

    @Test
    fun `transient overlay updates perform zero SavedStateHandle writes`() {
        val savedState = spyk(SavedStateHandle())
        val vm = MainShellNavigationViewModel(savedState)
        val server = DiscoveredServer(name = "Desk", ip = "10.0.0.4", machineId = "sat-1")

        vm.update { it.copy(activePairing = ActivePairingState(server = server, clientPin = "123456")) }
        vm.update { it.copy(activePairing = it.activePairing?.copy(expiresAtElapsedMs = 120_000L)) }
        vm.update { it.copy(pendingDeepLink = PendingDeepLink(token = 1L, link = DishDeepLink.Home)) }
        vm.update { it.copy(pendingContextUnbind = PendingUnbindPrompt(slotId = "1", controllerName = "Pad", hostName = "PC")) }
        vm.update {
            it.copy(
                pendingContextForget =
                    PendingForgetPrompt(
                        connectionId = "sat:1",
                        pcName = "PC",
                        boundControllerNames = emptyList(),
                    ),
            )
        }
        vm.update { it.copy(activePairing = null, pendingDeepLink = null, pendingContextUnbind = null, pendingContextForget = null) }

        verify(exactly = 0) { savedState.set<Any?>(any(), any()) }
    }

    @Test
    fun `remainingPairingSeconds rounds up to whole seconds and clamps at zero`() {
        assertEquals(120, remainingPairingSeconds(expiresAtElapsedMs = 130_000L, nowElapsedMs = 10_000L))
        assertEquals(1, remainingPairingSeconds(expiresAtElapsedMs = 10_001L, nowElapsedMs = 10_000L))
        assertEquals(0, remainingPairingSeconds(expiresAtElapsedMs = 10_000L, nowElapsedMs = 10_000L))
        assertEquals(0, remainingPairingSeconds(expiresAtElapsedMs = null, nowElapsedMs = 10_000L))
    }

    @Test
    fun `ordered ShellBackStack survives SavedStateHandle recreation and projects detail slots cleanly (B6)`() {
        val savedState = SavedStateHandle()
        val first = MainShellNavigationViewModel(savedState)
        val stack =
            listOf(
                ShellEntry.Tab(ShellPlace.HOME),
                ShellEntry.PcDetail("sat:1", scrollToScreenAndSound = true),
                ShellEntry.AppLibrary("sat:1"),
            )
        first.update { it.projectBackStack(stack) }

        val recreated = MainShellNavigationViewModel(savedState)
        val restored = recreated.state.value
        assertEquals(stack, restored.backStack)
        assertEquals(DishPlace.CONNECTIONS, restored.place)
        assertEquals("sat:1", restored.selectedConnectionId)
        assertEquals("sat:1", restored.selectedLibraryConnectionId)
    }
}
