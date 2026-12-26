// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DishRetainedTabHostTest {
    private val mainDir: File =
        generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
            .flatMap { sequenceOf(File(it, "src/main"), File(it, "app/src/main")) }
            .first { File(it, "AndroidManifest.xml").exists() }

    @Test
    fun `resolveRetainedTabTransition eliminates 1-frame strobe before LaunchedEffect starts`() {
        val pending =
            resolveRetainedTabTransition(
                activePlace = DishPlace.SETTINGS,
                settledPlace = DishPlace.HOME,
                outgoingPlace = null,
                reduceMotion = false,
            )
        assertEquals(DishPlace.HOME, pending.effectiveOutgoing)
        assertTrue(pending.pendingStart)

        val effectiveProgress = if (pending.pendingStart) 0f else 1f
        assertEquals(0f, tabAlphaFor(DishPlace.SETTINGS, DishPlace.SETTINGS, pending.effectiveOutgoing, effectiveProgress), 1e-5f)
        assertEquals(1f, tabAlphaFor(DishPlace.HOME, DishPlace.SETTINGS, pending.effectiveOutgoing, effectiveProgress), 1e-5f)

        val inFlight =
            resolveRetainedTabTransition(
                activePlace = DishPlace.SETTINGS,
                settledPlace = DishPlace.SETTINGS,
                outgoingPlace = DishPlace.HOME,
                reduceMotion = false,
            )
        assertEquals(DishPlace.HOME, inFlight.effectiveOutgoing)
        assertFalse(inFlight.pendingStart)
        assertEquals(0.4f, tabAlphaFor(DishPlace.SETTINGS, DishPlace.SETTINGS, inFlight.effectiveOutgoing, 0.4f), 1e-5f)
        assertEquals(0.6f, tabAlphaFor(DishPlace.HOME, DishPlace.SETTINGS, inFlight.effectiveOutgoing, 0.4f), 1e-5f)
    }

    @Test
    fun `resolveRetainedTabTransition switches instantaneously when reduceMotion is enabled`() {
        val reduced =
            resolveRetainedTabTransition(
                activePlace = DishPlace.CONNECTIONS,
                settledPlace = DishPlace.HOME,
                outgoingPlace = DishPlace.CONTROLLERS,
                reduceMotion = true,
            )
        assertNull(reduced.effectiveOutgoing)
        assertFalse(reduced.pendingStart)
        assertEquals(1f, tabAlphaFor(DishPlace.CONNECTIONS, DishPlace.CONNECTIONS, reduced.effectiveOutgoing, 0f), 1e-5f)
        assertEquals(0f, tabAlphaFor(DishPlace.HOME, DishPlace.CONNECTIONS, reduced.effectiveOutgoing, 0f), 1e-5f)
    }

    @Test
    fun `nextTabLifecycleState guards illegal DESTROYED and INITIALIZED-to-DESTROYED transitions`() {
        assertNull(
            nextTabLifecycleState(
                current = Lifecycle.State.DESTROYED,
                active = true,
                parentState = Lifecycle.State.RESUMED,
            ),
        )
        assertNull(
            nextTabLifecycleState(
                current = Lifecycle.State.INITIALIZED,
                active = true,
                parentState = Lifecycle.State.DESTROYED,
            ),
        )
        assertEquals(
            Lifecycle.State.CREATED,
            nextTabLifecycleState(
                current = Lifecycle.State.INITIALIZED,
                active = false,
                parentState = Lifecycle.State.RESUMED,
            ),
        )
        assertEquals(
            Lifecycle.State.RESUMED,
            nextTabLifecycleState(
                current = Lifecycle.State.CREATED,
                active = true,
                parentState = Lifecycle.State.RESUMED,
            ),
        )
        assertEquals(
            Lifecycle.State.CREATED,
            nextTabLifecycleState(
                current = Lifecycle.State.RESUMED,
                active = false,
                parentState = Lifecycle.State.RESUMED,
            ),
        )
        assertEquals(
            Lifecycle.State.DESTROYED,
            nextTabLifecycleState(
                current = Lifecycle.State.CREATED,
                active = false,
                parentState = Lifecycle.State.DESTROYED,
            ),
        )
    }

    @Test
    fun `RetainedTabSlot keys TabLifecycleOwner on tab and parentLifecycle`() {
        val source = File(mainDir, "java/com/tinkernorth/dish/ui/screens/DishRetainedTabHost.kt").readText()
        assertTrue(source.contains("remember(tab, parentLifecycle) { TabLifecycleOwner() }"))
    }

    @Test
    fun `RetainedTabSlot isolates inactive tab focus and DishTvDrawer avoids shared focusRestorer`() {
        val tabHostSource = File(mainDir, "java/com/tinkernorth/dish/ui/screens/DishRetainedTabHost.kt").readText()
        assertTrue(
            "inactive retained tabs must block focus entry so focus never traps on an unplaced tab",
            tabHostSource.contains("onEnter = { cancelFocusChange() }"),
        )
        assertTrue(
            "each retained tab must own its own focusRestorer inside its active slot",
            tabHostSource.contains(".focusRequester(tabFocusRequester)") &&
                tabHostSource.contains(".focusRestorer()"),
        )
        assertTrue(
            "TV tab switch must actively move focus into the active tab",
            tabHostSource.contains("tabFocusRequesters.of(activePlace).requestFocusWithRetry()"),
        )
        val drawerSource = File(mainDir, "java/com/tinkernorth/dish/ui/screens/DishTvDrawer.kt").readText()
        assertFalse(
            "DishTvDrawer must not hold a single shared focusRestorer across retained tabs",
            drawerSource.contains("focusRestorer("),
        )
    }
}
