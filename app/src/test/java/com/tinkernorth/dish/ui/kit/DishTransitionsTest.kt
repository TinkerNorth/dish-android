// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DishTransitionsTest {
    private val mainDir: File =
        generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, "src/main"), File(it, "app/src/main")) }
            .first { File(it, "AndroidManifest.xml").exists() }

    private val sourceRoot = File(mainDir, "java/com/tinkernorth/dish")

    @Test
    fun `list to detail transitions classify forward, backward, and peer directions`() {
        assertEquals(DishTransitionDirection.FORWARD, classifyListDetailTransition(fromId = null, toId = "slot-1"))
        assertEquals(DishTransitionDirection.BACKWARD, classifyListDetailTransition(fromId = "slot-1", toId = null))
        assertEquals(DishTransitionDirection.PEER, classifyListDetailTransition(fromId = "slot-1", toId = "slot-2"))
        assertEquals(DishTransitionDirection.PEER, classifyListDetailTransition(fromId = null, toId = null))
    }

    @Test
    fun `shell place transitions drill forward when leaving Home for detail and peer otherwise`() {
        assertEquals(
            DishTransitionDirection.FORWARD,
            classifyShellPlaceTransition(leavingHome = true, enteringDetail = true),
        )
        assertEquals(
            DishTransitionDirection.PEER,
            classifyShellPlaceTransition(leavingHome = true, enteringDetail = false),
        )
        assertEquals(
            DishTransitionDirection.PEER,
            classifyShellPlaceTransition(leavingHome = false, enteringDetail = true),
        )
    }

    @Test
    fun `dishContentTransform builds valid transforms for every direction and motion mode`() {
        for (direction in DishTransitionDirection.entries) {
            assertNotNull(dishContentTransform(direction = direction, reduceMotion = false))
            assertNotNull(dishContentTransform(direction = direction, reduceMotion = true))
        }
    }

    @Test
    fun `DishTheme wires LocalIndication and LocalRippleConfiguration to Dish press-wash and opacity tokens`() {
        val theme = File(sourceRoot, "ui/theme/DishTheme.kt").readText()
        assertTrue(theme.contains("LocalIndication provides DishSurfaceRipple"))
        assertTrue(theme.contains("LocalRippleConfiguration provides DishRippleConfig"))
        assertTrue(theme.contains("RippleConfiguration(color = Color.Unspecified, rippleAlpha = DishRippleAlpha)"))
        assertTrue(theme.contains("class DishRippleNodeFactory"))
        assertTrue(theme.contains("pressedAlpha = DishOpacity.PRESSED"))
        assertTrue(theme.contains("hoveredAlpha = DishOpacity.HOVER"))
        assertTrue(theme.contains("draggedAlpha = DishOpacity.DRAGGED"))
    }

    @Test
    fun `shell and list-detail screens animate transitions so card press ripples render visibly`() {
        val places = File(sourceRoot, "ui/screens/MainShellPlaces.kt").readText()
        val tabHost = File(sourceRoot, "ui/screens/DishRetainedTabHost.kt").readText()
        val controllers = File(sourceRoot, "ui/screens/ControllersScreen.kt").readText()
        val connections = File(sourceRoot, "ui/screens/ConnectionsScreen.kt").readText()
        assertTrue(places.contains("DishRetainedTabHost("))
        assertTrue(tabHost.contains("graphicsLayer"))
        assertTrue(tabHost.contains("DishMotion.FAST_MILLIS"))
        assertTrue(controllers.contains("AnimatedContent("))
        assertTrue(controllers.contains("dishContentTransform("))
        assertTrue(connections.contains("AnimatedContent("))
        assertTrue(connections.contains("dishContentTransform("))
    }
}
