// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellBackStackTest {
    @Test
    fun `non-Home tab Back returns to Home before allowing system exit`() {
        val root = ShellNavState()
        val onSettings = reduceShellNav(root, ShellNavEvent.SelectTab(ShellPlace.SETTINGS)).state
        assertEquals(ShellPlace.SETTINGS, onSettings.activePlace)
        assertEquals(listOf(ShellEntry.Tab(ShellPlace.HOME), ShellEntry.Tab(ShellPlace.SETTINGS)), onSettings.backStack)

        val backToHome = reduceShellNav(onSettings, ShellNavEvent.BackPressed)
        assertEquals(ShellPlace.HOME, backToHome.state.activePlace)
        assertNull(backToHome.effect)

        val exitFromHome = reduceShellNav(backToHome.state, ShellNavEvent.BackPressed)
        assertEquals(ShellNavEffect.AllowSystemExit, exitFromHome.effect)
    }

    @Test
    fun `cross-tab PcDetail to AppLibrary pops one entry at a time and active tab retap pops or scrolls`() {
        val s1 = reduceShellNav(ShellNavState(), ShellNavEvent.PushDetail(ShellEntry.PcDetail("pc1", scrollToScreenAndSound = true))).state
        val s2 = reduceShellNav(s1, ShellNavEvent.PushDetail(ShellEntry.AppLibrary("pc1"))).state
        assertTrue(s2.hasOpenDetail)
        assertEquals(ShellPlace.HOME, s2.activePlace)

        val back1 = reduceShellNav(s2, ShellNavEvent.BackPressed).state
        assertEquals(ShellEntry.PcDetail("pc1", scrollToScreenAndSound = true), back1.topEntry)

        // Retapping active tab HOME pops PcDetail back to HOME root.
        val retap1 = reduceShellNav(back1, ShellNavEvent.SelectTab(ShellPlace.HOME))
        assertEquals(listOf(ShellEntry.Tab(ShellPlace.HOME)), retap1.state.backStack)
        assertNull(retap1.effect)

        // Retapping HOME at root scrolls to top.
        val retap2 = reduceShellNav(retap1.state, ShellNavEvent.SelectTab(ShellPlace.HOME))
        assertEquals(ShellNavEffect.ScrollActiveTabToTop, retap2.effect)
    }

    @Test
    fun `dirty EditBinding intercepts leaving navigation while permitting ControllerDetail and ButtonRemap`() {
        val edit = reduceShellNav(ShellNavState(), ShellNavEvent.PushDetail(ShellEntry.EditBinding("slot1", "pc1"))).state

        // Opening ButtonRemap or ControllerDetail from EditBinding stays inside the draft flow.
        val remap = reduceShellNav(edit, ShellNavEvent.PushDetail(ShellEntry.ButtonRemap("slot1")), editBindingDirty = true)
        assertNull(remap.effect)
        assertEquals(ShellEntry.ButtonRemap("slot1"), remap.state.topEntry)

        // Popping back from ButtonRemap returns to EditBinding without discard prompt.
        val backToEdit = reduceShellNav(remap.state, ShellNavEvent.BackPressed, editBindingDirty = true)
        assertNull(backToEdit.effect)
        assertEquals(ShellEntry.EditBinding("slot1", "pc1"), backToEdit.state.topEntry)

        // Leaving EditBinding while dirty emits ConfirmDiscardEditBinding.
        val backDirty = reduceShellNav(backToEdit.state, ShellNavEvent.BackPressed, editBindingDirty = true)
        assertEquals(ShellNavEffect.ConfirmDiscardEditBinding(ShellNavEvent.PopDetail), backDirty.effect)

        val tabDirty = reduceShellNav(backToEdit.state, ShellNavEvent.SelectTab(ShellPlace.SETTINGS), editBindingDirty = true)
        assertEquals(
            ShellNavEffect.ConfirmDiscardEditBinding(ShellNavEvent.SelectTab(ShellPlace.SETTINGS)),
            tabDirty.effect,
        )
    }

    @Test
    fun `TV Drawer LIFO Back closes drawer over detail, returns non-Home tab to Home, and exits only from Home drawer`() {
        val onSettings = reduceShellNav(ShellNavState(), ShellNavEvent.SelectTab(ShellPlace.SETTINGS), isTelevision = true).state
        // Top-level Settings -> Back opens TV drawer.
        val opened = reduceShellNav(onSettings, ShellNavEvent.BackPressed, isTelevision = true)
        assertTrue(opened.state.tvDrawerExpanded)
        assertNull(opened.effect)

        // Drawer open on Settings -> Back returns to HOME root with drawer closed.
        val backToHome = reduceShellNav(opened.state, ShellNavEvent.BackPressed, isTelevision = true)
        assertEquals(ShellPlace.HOME, backToHome.state.activePlace)
        assertFalse(backToHome.state.tvDrawerExpanded)
        assertNull(backToHome.effect)

        // Top-level HOME -> Back opens TV drawer; Back again exits Dish.
        val homeDrawer = reduceShellNav(backToHome.state, ShellNavEvent.BackPressed, isTelevision = true).state
        assertTrue(homeDrawer.tvDrawerExpanded)
        val exit = reduceShellNav(homeDrawer, ShellNavEvent.BackPressed, isTelevision = true)
        assertEquals(ShellNavEffect.AllowSystemExit, exit.effect)

        // Drawer open over AppLibrary -> Back closes ONLY the drawer, keeping AppLibrary mounted!
        val withLib =
            reduceShellNav(ShellNavState(), ShellNavEvent.PushDetail(ShellEntry.AppLibrary("pc1")), isTelevision = true)
                .state
                .copy(tvDrawerExpanded = true)
        val closeDrawerOnly = reduceShellNav(withLib, ShellNavEvent.BackPressed, isTelevision = true)
        assertFalse(closeDrawerOnly.state.tvDrawerExpanded)
        assertEquals(ShellEntry.AppLibrary("pc1"), closeDrawerOnly.state.topEntry)
    }

    @Test
    fun `EntitiesChanged prunes disconnected slots and forgotten PCs and round-trips serialization`() {
        val stack =
            listOf(
                ShellEntry.Tab(ShellPlace.HOME),
                ShellEntry.PcDetail("pc1", scrollToScreenAndSound = true),
                ShellEntry.AppLibrary("pc1"),
                ShellEntry.ControllerDetail("slot1"),
                ShellEntry.EditBinding("slot2", preselectedHostId = "pc2"),
                ShellEntry.ButtonRemap("slot2"),
            )
        val encoded = encodeShellBackStack(stack)
        assertEquals(stack, decodeShellBackStack(encoded))

        val colonStack =
            listOf(
                ShellEntry.Tab(ShellPlace.HOME),
                ShellEntry.PcDetail("sat:[fe80::1]:9876", scrollToScreenAndSound = true),
                ShellEntry.EditBinding("slot:1", preselectedHostId = "bt:AA:BB:CC:DD:EE:FF"),
            )
        assertEquals(colonStack, decodeShellBackStack(encodeShellBackStack(colonStack)))
        assertEquals(listOf(ShellEntry.Tab(ShellPlace.HOME)), decodeShellBackStack(listOf("legacy:corrupt")))

        val pruned =
            reduceShellNav(
                ShellNavState(backStack = stack),
                ShellNavEvent.EntitiesChanged(knownSlotIds = setOf("slot1"), knownConnectionIds = setOf("pc2")),
            ).state
        assertEquals(
            listOf(ShellEntry.Tab(ShellPlace.HOME), ShellEntry.ControllerDetail("slot1")),
            pruned.backStack,
        )
    }

    @Test
    fun `cross-tab detail history preserves ControllerDetail and EditBinding parents on Back (NAV-AND-11-12)`() {
        // HOME -> PcDetail -> Back -> HOME (not CONNECTIONS).
        val pcFromHome =
            reduceShellNav(ShellNavState(), ShellNavEvent.PushDetail(ShellEntry.PcDetail("pc1", true))).state
        val backHome = reduceShellNav(pcFromHome, ShellNavEvent.BackPressed).state
        assertEquals(listOf(ShellEntry.Tab(ShellPlace.HOME)), backHome.backStack)

        // HOME -> ControllerDetail -> Tab(SETTINGS) -> Back -> ControllerDetail -> Back -> HOME.
        val ctrl = reduceShellNav(ShellNavState(), ShellNavEvent.PushDetail(ShellEntry.ControllerDetail("slot1"))).state
        val toSettings = ctrl.copy(backStack = ctrl.backStack + ShellEntry.Tab(ShellPlace.SETTINGS))
        val backToCtrl = reduceShellNav(toSettings, ShellNavEvent.BackPressed).state
        assertEquals(ShellEntry.ControllerDetail("slot1"), backToCtrl.topEntry)
        val backToRoot = reduceShellNav(backToCtrl, ShellNavEvent.BackPressed).state
        assertEquals(ShellEntry.Tab(ShellPlace.HOME), backToRoot.topEntry)

        // HOME -> EditBinding -> Tab(CONNECTIONS) -> Back -> EditBinding.
        val edit = reduceShellNav(ShellNavState(), ShellNavEvent.PushDetail(ShellEntry.EditBinding("slot1"))).state
        val toConns = edit.copy(backStack = edit.backStack + ShellEntry.Tab(ShellPlace.CONNECTIONS))
        val backToEdit = reduceShellNav(toConns, ShellNavEvent.BackPressed).state
        assertEquals(ShellEntry.EditBinding("slot1"), backToEdit.topEntry)
    }
}
