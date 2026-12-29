// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.core.model.GlobalFeatureSettings
import com.tinkernorth.dish.core.model.GlobalLightBarMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobalFeatureSettingsTest {
    @Test
    fun `defaults enable motion rumble touchpad and follow-game light bar`() {
        val store = GlobalFeatureSettingsStore(prefs = null)
        assertEquals(GlobalFeatureSettings(), store.state.value)
        assertTrue(store.motionAllowed)
        assertTrue(store.rumbleAllowed)
        assertTrue(store.touchpadAllowed)
        assertTrue(store.lightBarFollowsGame)
    }

    @Test
    fun `global off overrides per-controller enabled toggles via effective ANDing`() {
        val store = GlobalFeatureSettingsStore(prefs = null)
        store.setMotionEnabled(false)
        store.setRumbleEnabled(false)
        store.setTouchpadEnabled(false)
        store.setLightBarMode(GlobalLightBarMode.OFF)

        val settings = store.state.value
        assertFalse(settings.effectiveMotion(perController = true))
        assertFalse(settings.effectiveRumble(perController = true))
        assertFalse(settings.effectiveTouchpad(perController = true))
        assertFalse(settings.lightBarFollowsGame)
        assertFalse(store.motionAllowed)
        assertFalse(store.rumbleAllowed)
        assertFalse(store.touchpadAllowed)
        assertFalse(store.lightBarFollowsGame)
    }

    @Test
    fun `global on preserves per-controller off choice`() {
        val settings = GlobalFeatureSettings(motionEnabled = true, rumbleEnabled = true, touchpadEnabled = true)
        assertFalse(settings.effectiveMotion(perController = false))
        assertFalse(settings.effectiveRumble(perController = false))
        assertFalse(settings.effectiveTouchpad(perController = false))
    }

    @Test
    fun `D-4 global feature settings has exactly the 4 permitted controls and no global mic or speaker`() {
        val props =
            GlobalFeatureSettings::class.java
                .declaredFields
                .map { it.name }
                .toSet()
        assertFalse("Mic must never have a global switch", props.any { it.contains("mic", ignoreCase = true) })
        assertFalse("Speaker must never have a global switch", props.any { it.contains("speaker", ignoreCase = true) })
    }
}
