// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.repository.mapBackedPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PadTitleBarStoreTest {
    @Test
    fun `the title bar shows until someone hides it`() {
        val (context, _) = mapBackedPrefs()

        assertTrue(PadTitleBarStore(context).state.value)
    }

    @Test
    fun `hiding the title bar is kept and published`() {
        val (context, backing) = mapBackedPrefs()
        val store = PadTitleBarStore(context)

        store.setShown(false)

        assertFalse(store.state.value)
        assertEquals(false, backing[PERSISTED_KEY])
    }

    @Test
    fun `the store starts from what was kept`() {
        val (context, _) = mapBackedPrefs(mutableMapOf(PERSISTED_KEY to false))

        assertFalse(PadTitleBarStore(context).state.value)
    }

    @Test
    fun `the choice lives in the cloud-backed user preferences file`() {
        val (context, _) = mapBackedPrefs()

        PadTitleBarStore(context).setShown(false)

        verifyOnlyPrefsFile(context, USER_PREFERENCES_FILE)
    }

    private companion object {
        const val PERSISTED_KEY = "pad_title_bar_shown"
    }
}
