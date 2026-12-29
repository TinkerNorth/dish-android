// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_DUALSENSE
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_PLAYSTATION
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayAutoBindTest {
    private val pcId = "satellite:mid:den"
    private val otherPc = "satellite:mid:office"

    private val pad1 =
        AutoBindCandidate("1", "DualSense", isPhysical = true, isDisconnecting = false, boundConnectionId = null)
    private val pad2 =
        AutoBindCandidate("2", "Xbox Wireless", isPhysical = true, isDisconnecting = false, boundConnectionId = null)
    private val boundPad =
        AutoBindCandidate("3", "Switch Pro", isPhysical = true, isDisconnecting = false, boundConnectionId = otherPc)
    private val virtualPad =
        AutoBindCandidate("virtual", "On-screen", isPhysical = false, isDisconnecting = false, boundConnectionId = null)
    private val leavingPad =
        AutoBindCandidate("4", "Leaving", isPhysical = true, isDisconnecting = true, boundConnectionId = null)

    @Test
    fun `binds only connected unbound physical pads using remembered type or Xbox default`() {
        val remembered = mapOf((pcId to "1") to CONTROLLER_TYPE_DUALSENSE)
        val plan =
            planPlayAutoBind(
                pcId = pcId,
                candidates = listOf(pad1, pad2, boundPad, virtualPad, leavingPad),
                usedSlots = 0,
                maxSlots = 16,
                rememberedTypeFor = { pc, slot -> remembered[pc to slot] },
            )
        assertEquals(
            listOf(
                AutoBoundSlot("1", "DualSense", CONTROLLER_TYPE_DUALSENSE),
                AutoBoundSlot("2", "Xbox Wireless", CONTROLLER_TYPE_XBOX),
            ),
            plan,
        )
    }

    @Test
    fun `respects PC slot limit and leaves remaining pads unbound when full`() {
        val partial =
            planPlayAutoBind(
                pcId = pcId,
                candidates = listOf(pad1, pad2),
                usedSlots = 15,
                maxSlots = 16,
                rememberedTypeFor = { _, _ -> null },
            )
        assertEquals(listOf(AutoBoundSlot("1", "DualSense", CONTROLLER_TYPE_XBOX)), partial)

        val full =
            planPlayAutoBind(
                pcId = pcId,
                candidates = listOf(pad1, pad2),
                usedSlots = 16,
                maxSlots = 16,
                rememberedTypeFor = { _, _ -> null },
            )
        assertEquals(emptyList<AutoBoundSlot>(), full)
    }

    @Test
    fun `applyPlayAutoBind returns undo token and undo unbinds only what this play bound`() {
        val bindings = MutableStateFlow(mapOf("99" to pcId))
        val types = MutableStateFlow(mapOf((pcId to "1") to CONTROLLER_TYPE_PLAYSTATION))
        val hub =
            mockk<ConnectionCoordinator>(relaxed = true) {
                every { this@mockk.bindings } returns bindings
                every { satTypes } returns types
                every { bind(any(), any(), any()) } answers {
                    val slot = firstArg<String>()
                    val conn = secondArg<String>()
                    bindings.value = bindings.value + (slot to conn)
                    true
                }
                every { unbind(any()) } answers {
                    bindings.value = bindings.value - firstArg<String>()
                }
            }

        val token =
            applyPlayAutoBind(
                hub = hub,
                connectionId = pcId,
                pcName = "Den PC",
                candidates = listOf(pad1, pad2, boundPad),
                usedSlots = 1,
                maxSlots = 16,
            )
        assertEquals(
            PlayAutoBindUndoToken(
                connectionId = pcId,
                pcName = "Den PC",
                boundSlots =
                    listOf(
                        AutoBoundSlot("1", "DualSense", CONTROLLER_TYPE_PLAYSTATION),
                        AutoBoundSlot("2", "Xbox Wireless", CONTROLLER_TYPE_XBOX),
                    ),
            ),
            token,
        )

        // User moved pad2 to another PC before pressing Undo: Undo must leave pad2 and pre-existing pad 99 alone.
        bindings.value = bindings.value + ("2" to otherPc)
        undoPlayAutoBind(hub, token!!)

        verify(exactly = 1) { hub.unbind("1") }
        verify(exactly = 0) { hub.unbind("2") }
        verify(exactly = 0) { hub.unbind("99") }
        assertEquals(mapOf("99" to pcId, "2" to otherPc), bindings.value)
    }

    @Test
    fun `applyPlayAutoBind returns null when nothing could bind`() {
        val hub =
            mockk<ConnectionCoordinator>(relaxed = true) {
                every { satTypes } returns MutableStateFlow(emptyMap())
            }
        val token =
            applyPlayAutoBind(
                hub = hub,
                connectionId = pcId,
                pcName = "Den PC",
                candidates = listOf(boundPad, virtualPad),
                usedSlots = 0,
                maxSlots = 16,
            )
        assertNull(token)
    }
}
