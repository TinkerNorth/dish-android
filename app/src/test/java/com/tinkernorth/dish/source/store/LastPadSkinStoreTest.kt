// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.repository.mapBackedPrefs
import org.junit.Assert.assertEquals
import org.junit.Test

// The style the on-screen pad last played as, so the arranger opened from Settings shows the pad a
// person actually plays with.
class LastPadSkinStoreTest {
    @Test
    fun `before the pad has played it is the style an unbound pad plays as`() {
        val (context, _) = mapBackedPrefs()

        assertEquals(GamepadSkin.Xbox360, LastPadSkinStore(context).state.value)
    }

    @Test
    fun `the style the pad played as is kept and published`() {
        val (context, backing) = mapBackedPrefs()
        val store = LastPadSkinStore(context)

        store.played(GamepadSkin.DualSense)

        assertEquals(GamepadSkin.DualSense, store.state.value)
        assertEquals("dualsense", backing[PERSISTED_KEY])
    }

    @Test
    fun `the store starts from what was kept`() {
        val (context, _) = mapBackedPrefs(mutableMapOf(PERSISTED_KEY to "switch"))

        assertEquals(GamepadSkin.Switch, LastPadSkinStore(context).state.value)
    }

    @Test
    fun `a style this build does not know reads as the default`() {
        val (context, _) = mapBackedPrefs(mutableMapOf(PERSISTED_KEY to "gamecube"))

        assertEquals(GamepadSkin.Xbox360, LastPadSkinStore(context).state.value)
    }

    @Test
    fun `the style lives in the cloud-backed user preferences file`() {
        val (context, _) = mapBackedPrefs()

        LastPadSkinStore(context).played(GamepadSkin.Switch)

        verifyOnlyPrefsFile(context, USER_PREFERENCES_FILE)
    }

    private companion object {
        const val PERSISTED_KEY = "pad_last_skin"
    }
}
