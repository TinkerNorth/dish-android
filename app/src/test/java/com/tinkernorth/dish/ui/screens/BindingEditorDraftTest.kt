// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BindingEditorDraftTest {
    @Test
    fun `freshly seeded draft is clean and becomes dirty on host or type change`() {
        val seed = seedBindingEditorDraft(boundHostId = "pc-a", boundType = 2, lastUsedTypesByHost = mapOf("pc-b" to 3))
        assertFalse(seed.isDirty)
        assertTrue(seed.canApply)

        val changedType = seed.selectType(1)
        assertTrue(changedType.isDirty)
        assertFalse(changedType.selectType(2).isDirty)
    }

    @Test
    fun `D-5 switching host seeds last used controller type for that PC`() {
        val seed =
            seedBindingEditorDraft(
                boundHostId = "pc-a",
                boundType = 1,
                lastUsedTypesByHost = mapOf("pc-a" to 1, "pc-b" to 4),
            )
        val switched = seed.selectHost("pc-b")
        assertTrue(switched.isDirty)
        assertEquals("pc-b", switched.hostId)
        assertEquals(4, switched.emulatedType)
        assertEquals(4, switched.lastUsedTypeForSelectedHost)
    }

    @Test
    fun `committing draft clears dirty guard and records per-PC history`() {
        val draft = seedBindingEditorDraft(boundHostId = null, boundType = null).selectHost("pc-c", fallbackType = 2)
        assertTrue(draft.isDirty)
        val saved = draft.committed()
        assertFalse(saved.isDirty)
        assertEquals(2, saved.lastUsedTypesByHost["pc-c"])
    }
}
