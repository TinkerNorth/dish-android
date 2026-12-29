// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_DUALSENSE
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_DUALSENSE_EDGE
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_PLAYSTATION
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_SWITCHPRO
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.Feature
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BundledCatalogTest {
    @Test
    fun `xbox360 lacks motion and touchpad`() {
        val caps = bundledTypeCapabilities(SLUG_XBOX360)!!
        assertTrue(Feature.GAMEPAD in caps)
        assertTrue(Feature.ANALOG_TRIGGERS in caps)
        assertTrue(Feature.RUMBLE in caps)
        // MOUSE/KEYBOARD are host-injected, so every type passes them through.
        assertTrue(Feature.MOUSE in caps)
        assertTrue(Feature.KEYBOARD in caps)
        assertFalse(Feature.MOTION in caps)
        assertFalse(Feature.TOUCHPAD in caps)
    }

    @Test
    fun `ds4 carries motion touchpad and lightbar`() {
        val caps = bundledTypeCapabilities(SLUG_DS4)!!
        assertTrue(Feature.MOTION in caps)
        assertTrue(Feature.TOUCHPAD in caps)
        assertTrue(Feature.LIGHTBAR in caps)
        assertTrue(Feature.RUMBLE in caps)
        assertTrue(Feature.MOUSE in caps)
        assertTrue(Feature.KEYBOARD in caps)
    }

    @Test
    fun `dualsense carries motion touchpad and lightbar`() {
        val caps = bundledTypeCapabilities(SLUG_DUALSENSE)!!
        assertTrue(Feature.MOTION in caps)
        assertTrue(Feature.TOUCHPAD in caps)
        assertTrue(Feature.LIGHTBAR in caps)
        assertTrue(Feature.RUMBLE in caps)
    }

    @Test
    fun `switchpro carries motion and rumble but no touchpad or lightbar`() {
        val caps = bundledTypeCapabilities(SLUG_SWITCHPRO)!!
        assertTrue(Feature.MOTION in caps)
        assertTrue(Feature.RUMBLE in caps)
        assertFalse(Feature.TOUCHPAD in caps)
        assertFalse(Feature.LIGHTBAR in caps)
    }

    @Test
    fun `the DualSense Edge is a DualSense that renders the four paddles`() {
        val edge = bundledTypeCapabilities(SLUG_DUALSENSE_EDGE)!!
        assertEquals(
            bundledTypeCapabilities(SLUG_DUALSENSE)!!.features + Feature.EXTENDED_BUTTONS,
            edge.features,
        )
        assertFalse(Feature.EXTENDED_BUTTONS in bundledTypeCapabilities(SLUG_DUALSENSE)!!)
    }

    @Test
    fun `typeCapabilitiesById resolves the Edge's id 4 to the Edge, not the Xbox fallback`() {
        assertEquals(bundledTypeCapabilities(SLUG_DUALSENSE_EDGE), typeCapabilitiesById(CONTROLLER_TYPE_DUALSENSE_EDGE))
    }

    @Test
    fun `an unknown slug falls through to the server catalog`() {
        assertNull(bundledTypeCapabilities("gamecube"))
    }

    @Test
    fun `only the Sony types carry audio endpoints`() {
        // The composite personas that give an emulated pad real speaker and microphone
        // endpoints exist for DualSense, DualSense Edge and DualShock 4 v2 only.
        for (slug in listOf(SLUG_DS4, SLUG_DUALSENSE, SLUG_DUALSENSE_EDGE)) {
            val caps = bundledTypeCapabilities(slug)!!
            assertTrue(slug, Feature.MIC in caps)
            assertTrue(slug, Feature.SPEAKER in caps)
        }
        for (slug in listOf(SLUG_XBOX360, SLUG_SWITCHPRO)) {
            val caps = bundledTypeCapabilities(slug)!!
            assertFalse(slug, Feature.MIC in caps)
            assertFalse(slug, Feature.SPEAKER in caps)
        }
    }

    @Test
    fun `typeCapabilitiesById carries audio for the Sony ids only`() {
        assertTrue(Feature.MIC in typeCapabilitiesById(CONTROLLER_TYPE_PLAYSTATION))
        assertTrue(Feature.SPEAKER in typeCapabilitiesById(CONTROLLER_TYPE_PLAYSTATION))
        assertTrue(Feature.MIC in typeCapabilitiesById(CONTROLLER_TYPE_DUALSENSE))
        assertTrue(Feature.SPEAKER in typeCapabilitiesById(CONTROLLER_TYPE_DUALSENSE))
        assertFalse(Feature.MIC in typeCapabilitiesById(CONTROLLER_TYPE_SWITCHPRO))
        assertFalse(Feature.SPEAKER in typeCapabilitiesById(CONTROLLER_TYPE_XBOX))
    }

    @Test
    fun `typeCapabilitiesById lights motion for every pad but Xbox`() {
        assertTrue(Feature.MOTION in typeCapabilitiesById(CONTROLLER_TYPE_PLAYSTATION))
        assertTrue(Feature.MOTION in typeCapabilitiesById(CONTROLLER_TYPE_DUALSENSE))
        assertTrue(Feature.MOTION in typeCapabilitiesById(CONTROLLER_TYPE_SWITCHPRO))
        assertTrue(Feature.MOTION in typeCapabilitiesById(CONTROLLER_TYPE_DUALSENSE_EDGE))
        assertFalse(Feature.MOTION in typeCapabilitiesById(CONTROLLER_TYPE_XBOX))
        // Switch Pro is the only motion pad without a touchpad.
        assertTrue(Feature.TOUCHPAD in typeCapabilitiesById(CONTROLLER_TYPE_DUALSENSE))
        assertFalse(Feature.TOUCHPAD in typeCapabilitiesById(CONTROLLER_TYPE_SWITCHPRO))
    }

    @Test
    fun `typeCapabilitiesById falls back to xbox360 for an unknown id`() {
        assertEquals(typeCapabilitiesById(CONTROLLER_TYPE_XBOX), typeCapabilitiesById(UNKNOWN_TYPE_ID))
        assertTrue(Feature.MIC !in typeCapabilitiesById(UNKNOWN_TYPE_ID))
    }

    private companion object {
        const val UNKNOWN_TYPE_ID = 99
    }
}
