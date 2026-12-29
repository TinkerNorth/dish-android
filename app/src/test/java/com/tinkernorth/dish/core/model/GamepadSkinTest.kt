// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_DUALSENSE
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_DUALSENSE_EDGE
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_PLAYSTATION
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_SWITCHPRO
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.net.moonlight.AUTO
import com.tinkernorth.dish.core.net.moonlight.NINTENDO
import com.tinkernorth.dish.core.net.moonlight.ORDER
import com.tinkernorth.dish.core.net.moonlight.PLAYSTATION
import com.tinkernorth.dish.core.net.moonlight.XBOX
import org.junit.Assert.assertEquals
import org.junit.Test

// The two id tables overlap (catalog PLAYSTATION and Moonlight XBOX are both 1), so
// each mapper is pinned against the other's values as well as its own.
class GamepadSkinTest {
    @Test
    fun `every catalog type wears its own skin`() {
        assertEquals(GamepadSkin.Xbox360, gamepadSkinForControllerType(CONTROLLER_TYPE_XBOX))
        assertEquals(GamepadSkin.PlayStation, gamepadSkinForControllerType(CONTROLLER_TYPE_PLAYSTATION))
        assertEquals(GamepadSkin.DualSense, gamepadSkinForControllerType(CONTROLLER_TYPE_DUALSENSE))
        assertEquals(GamepadSkin.Switch, gamepadSkinForControllerType(CONTROLLER_TYPE_SWITCHPRO))
    }

    @Test
    fun `the DualSense Edge wears the DualSense skin`() {
        assertEquals(GamepadSkin.DualSense, gamepadSkinForControllerType(CONTROLLER_TYPE_DUALSENSE_EDGE))
    }

    @Test
    fun `an unknown catalog id falls back to the emulated Xbox 360 pad`() {
        assertEquals(GamepadSkin.Xbox360, gamepadSkinForControllerType(99))
    }

    @Test
    fun `a Moonlight Xbox pad wears the Xbox skin, not the catalog skin its id collides with`() {
        assertEquals(GamepadSkin.Xbox, gamepadSkinForMoonlightType(XBOX))
        assertEquals(GamepadSkin.PlayStation, gamepadSkinForMoonlightType(PLAYSTATION))
        assertEquals(GamepadSkin.Switch, gamepadSkinForMoonlightType(NINTENDO))
    }

    @Test
    fun `an unresolved Moonlight value lands on the generic Xbox skin`() {
        assertEquals(GamepadSkin.Xbox, gamepadSkinForMoonlightType(AUTO))
        assertEquals(GamepadSkin.Xbox, gamepadSkinForMoonlightType(0))
    }

    @Test
    fun `Bluetooth profiles keep their two skins`() {
        assertEquals(GamepadSkin.PlayStation, gamepadSkinForBtProfile("PlayStation"))
        assertEquals(GamepadSkin.Xbox, gamepadSkinForBtProfile("Xbox"))
        assertEquals(GamepadSkin.Xbox, gamepadSkinForBtProfile(null))
    }

    @Test
    fun `only the PlayStation-family skins carry a lightbar`() {
        assertEquals(
            setOf(GamepadSkin.PlayStation, GamepadSkin.DualSense),
            GamepadSkin.entries.filter { it.hasLightbar }.toSet(),
        )
    }

    @Test
    fun `only the DualSense carries a mic-mute button`() {
        // The DS4 v2 has no such button, and only the DualSense identity maps WBUTTON_MIC_MUTE
        // into the emulated pad's input report: offering it on any other skin would be a control
        // the host never sees.
        assertEquals(
            setOf(GamepadSkin.DualSense),
            GamepadSkin.entries.filter { it.hasMicMute }.toSet(),
        )
    }

    @Test
    fun `no Moonlight or Bluetooth destination can reach the mute button`() {
        // Neither transport carries controller audio, and neither mapper can produce DualSense.
        val reachable =
            (ORDER + listOf(0, 99)).map(::gamepadSkinForMoonlightType) +
                listOf(gamepadSkinForBtProfile("PLAYSTATION"), gamepadSkinForBtProfile(null))
        assertEquals(emptyList<GamepadSkin>(), reachable.filter { it.hasMicMute })
    }

    @Test
    fun `every skin name round-trips through the intent extra`() {
        GamepadSkin.entries.forEach { skin ->
            assertEquals(skin, gamepadSkinFromName(skin.name))
        }
        assertEquals(GamepadSkin.Xbox, gamepadSkinFromName(null))
        assertEquals(GamepadSkin.Xbox, gamepadSkinFromName("NotASkin"))
    }
}
