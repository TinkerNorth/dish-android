// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.core.model.LeaveBehavior
import com.tinkernorth.dish.repository.mapBackedPrefs
import org.junit.Assert.assertEquals
import org.junit.Test

class LeaveBehaviorStoreTest {
    @Test
    fun `every leave behavior round trips through storage`() {
        for (behavior in LeaveBehavior.entries) {
            assertEquals(behavior, leaveBehaviorFromStorage(behavior.toStorageValue()))
        }
    }

    @Test
    fun `nothing stored keeps a Direct controller playing in the background`() {
        assertEquals(LeaveBehavior.BACKGROUND, leaveBehaviorFromStorage(null))
    }

    @Test
    fun `an unknown storage value reads as the default`() {
        assertEquals(LeaveBehavior.BACKGROUND, leaveBehaviorFromStorage("teleport"))
    }

    @Test
    fun `a pause someone chose stays a pause`() {
        assertEquals(LeaveBehavior.PAUSE, leaveBehaviorFromStorage("pause"))
    }

    @Test
    fun `the play state starts from the same default the store reads`() {
        assertEquals(leaveBehaviorFromStorage(null), PlayState().leaveBehavior)
    }

    @Test
    fun `the storage values are the schema every backup carries`() {
        assertEquals("pause", LeaveBehavior.PAUSE.toStorageValue())
        assertEquals("tile", LeaveBehavior.TILE.toStorageValue())
        assertEquals("background", LeaveBehavior.BACKGROUND.toStorageValue())
    }

    @Test
    fun `the store hydrates from prefs on construction`() {
        val (ctx, _) = mapBackedPrefs(mutableMapOf(PERSISTED_KEY to "background"))

        assertEquals(LeaveBehavior.BACKGROUND, LeaveBehaviorStore(ctx).state.value)
    }

    @Test
    fun `the behavior lives in the cloud-backed user preferences file`() {
        val (ctx, _) = mapBackedPrefs()

        LeaveBehaviorStore(ctx).setBehavior(LeaveBehavior.TILE)

        verifyOnlyPrefsFile(ctx, USER_PREFERENCES_FILE)
    }

    @Test
    fun `setBehavior persists and republishes`() {
        val (ctx, backing) = mapBackedPrefs()
        val store = LeaveBehaviorStore(ctx)

        store.setBehavior(LeaveBehavior.BACKGROUND)

        assertEquals("background", backing[PERSISTED_KEY])
        assertEquals(LeaveBehavior.BACKGROUND, store.state.value)
    }

    private companion object {
        const val PERSISTED_KEY = "leave_behavior"
    }
}
