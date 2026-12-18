// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.system

import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import org.junit.Assert.assertEquals
import org.junit.Test

class DishShortcutsControllerTest {
    @Test
    fun `buildDynamicShortcuts ranks streaming above connected above saved, excludes Found and Stale, and respects 4-item budget`() {
        val connections =
            listOf(
                ConnectionSummary("saved-z", ConnectionKind.SATELLITE, "Zeta", "", LinkState.Saved, emptyList()),
                ConnectionSummary("found-1", ConnectionKind.SATELLITE, "Found PC", "", LinkState.Found, emptyList()),
                ConnectionSummary("stale-1", ConnectionKind.BLUETOOTH, "Stale BT", "", LinkState.Stale, emptyList()),
                ConnectionSummary("conn-0", ConnectionKind.MOONLIGHT, "Living Room", "", LinkState.Connected, emptyList()),
                ConnectionSummary("stream-2", ConnectionKind.SATELLITE, "Desk", "", LinkState.Connected, listOf("1", "2")),
                ConnectionSummary("stream-1", ConnectionKind.SATELLITE, "Arcade", "", LinkState.Connected, listOf("3")),
                ConnectionSummary("ready-1", ConnectionKind.BLUETOOTH, "Steam Deck", "", LinkState.Ready, emptyList()),
                ConnectionSummary("saved-a", ConnectionKind.MOONLIGHT, "Alpha", "", LinkState.Saved, emptyList()),
            )

        val ranked = buildDynamicShortcuts(connections)
        assertEquals(4, ranked.size)
        assertEquals(listOf("stream-2", "stream-1", "conn-0", "ready-1"), ranked.map { it.connectionId })
        assertEquals(listOf(0, 1, 2, 3), ranked.map { it.rank })
        assertEquals("pc:stream-2", ranked.first().shortcutId)
    }

    @Test
    fun `availableDynamicShortcutSlots stays within launcher limit minus static shortcuts`() {
        assertEquals(1, availableDynamicShortcutSlots(maxPerActivity = 4, staticCount = 3, budget = 4))
        assertEquals(4, availableDynamicShortcutSlots(maxPerActivity = 10, staticCount = 3, budget = 4))
        assertEquals(0, availableDynamicShortcutSlots(maxPerActivity = 2, staticCount = 3, budget = 4))
    }

    @Test
    fun `forgottenShortcutIds keeps Stale Bluetooth hosts enabled and detects re-paired shortcuts`() {
        val before =
            rememberedConnectionIdsForShortcuts(
                listOf(
                    ConnectionSummary("bt-1", ConnectionKind.BLUETOOTH, "Deck", "", LinkState.Connected, emptyList()),
                    ConnectionSummary("sat-1", ConnectionKind.SATELLITE, "Desk", "", LinkState.Connected, emptyList()),
                    ConnectionSummary("found-1", ConnectionKind.SATELLITE, "Nearby", "", LinkState.Found, emptyList()),
                ),
            )
        val afterStale =
            rememberedConnectionIdsForShortcuts(
                listOf(
                    ConnectionSummary("bt-1", ConnectionKind.BLUETOOTH, "Deck", "", LinkState.Stale, emptyList()),
                    ConnectionSummary("sat-1", ConnectionKind.SATELLITE, "Desk", "", LinkState.Saved, emptyList()),
                ),
            )
        assertEquals(setOf("bt-1", "sat-1"), before)
        assertEquals(emptyList<String>(), forgottenShortcutIds(before, afterStale))

        val afterForget =
            rememberedConnectionIdsForShortcuts(
                listOf(
                    ConnectionSummary("sat-1", ConnectionKind.SATELLITE, "Desk", "", LinkState.Saved, emptyList()),
                ),
            )
        assertEquals(listOf("pc:bt-1"), forgottenShortcutIds(afterStale, afterForget))

        val repaired =
            repairedShortcutConnectionIds(
                disabledConnectionIds = setOf("bt-1", "old-pc"),
                currentRememberedIds = setOf("sat-1", "bt-1"),
            )
        assertEquals(setOf("bt-1"), repaired)
    }
}
