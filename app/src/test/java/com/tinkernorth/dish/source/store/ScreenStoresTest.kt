// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.ScreenGrant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenStoresTest {
    @Test
    fun `a notice keeps the newest epoch of each session and ignores a dead handle`() {
        val store = ScreenNoticeStore()
        store.note(3, 41L)
        store.note(3, 0xFFFF_FFFFL)
        store.note(4, 1L)
        store.note(0, 9L)
        assertEquals(mapOf(3 to ScreenNotice(0xFFFF_FFFFL), 4 to ScreenNotice(1L)), store.state.value)
        store.clearSession(3)
        store.clearSession(8)
        assertEquals(mapOf(4 to ScreenNotice(1L)), store.state.value)
    }

    @Test
    fun `an epoch said again is news again`() {
        val store = ScreenNoticeStore()
        store.note(3, 41L)
        store.note(3, 41L)
        assertEquals(ScreenNotice(41L, times = 2), store.state.value[3])
        store.note(3, 42L)
        store.note(3, 41L)
        assertEquals(ScreenNotice(41L), store.state.value[3])
    }

    @Test
    fun `an access lives until its connection goes`() {
        val store = ScreenGrantStore()
        val access = ScreenAccess(handle = 2, grant = ScreenGrant(asked = true, granted = true))
        store.setAccess("a", access)
        assertEquals(access, store.accessFor("a"))
        store.clearConnection("b")
        store.clearConnection("a")
        assertNull(store.accessFor("a"))
    }

    @Test
    fun `the capabilities' word on the screen stands over a catalog read already there`() {
        val store = SatelliteHostFeaturesStore()
        store.setFeatures("a", HostFeatureSet.SATELLITE_DEFAULT.copy(hasCatalog = true, screen = true, sound = true))
        store.noteScreen("a", screen = false, sound = true)
        val moved = store.featuresFor("a")
        assertEquals(false, moved?.screen)
        assertEquals(true, moved?.sound)
        val before = store.state.value
        store.noteScreen("a", screen = false, sound = true)
        store.noteScreen("unknown", screen = false, sound = false)
        assertSame(before, store.state.value)
        assertTrue(before.containsKey("a"))
    }
}
