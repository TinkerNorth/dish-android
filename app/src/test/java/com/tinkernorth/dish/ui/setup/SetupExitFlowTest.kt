// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.setup

import com.tinkernorth.dish.source.store.OnboardingPreferenceStore
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.main.shouldExitOverlayOnBack
import com.tinkernorth.dish.ui.screens.DishPlace
import com.tinkernorth.dish.ui.screens.TvDrawerBackAction
import com.tinkernorth.dish.ui.screens.tvDrawerBackActionFor
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupExitFlowTest {
    @Test
    fun `skipSetupToDashboard marks welcome completed and preserves fromSettings flag`() {
        val onboarding = mockk<OnboardingPreferenceStore>(relaxed = true)
        val nav = mockk<DishNavigator>(relaxed = true)

        skipSetupToDashboard(onboarding, nav, fromSettings = false)
        verify(exactly = 1) { onboarding.markWelcomeCompleted() }
        verify(exactly = 1) { nav.finishSetupToDashboard(fromSettings = false) }

        skipSetupToDashboard(onboarding, nav, fromSettings = true)
        verify(exactly = 2) { onboarding.markWelcomeCompleted() }
        verify(exactly = 1) { nav.finishSetupToDashboard(fromSettings = true) }
    }

    @Test
    fun `shouldExitOverlayOnBack requires a second Back within 1500 ms`() {
        assertFalse(shouldExitOverlayOnBack(lastBackMs = 0L, nowMs = 1_000L))
        assertTrue(shouldExitOverlayOnBack(lastBackMs = 1_000L, nowMs = 2_200L))
        assertTrue(shouldExitOverlayOnBack(lastBackMs = 1_000L, nowMs = 2_500L))
        assertFalse(shouldExitOverlayOnBack(lastBackMs = 1_000L, nowMs = 2_501L))
    }

    @Test
    fun `tvDrawerBackActionFor closes drawer over detail, returns non-Home tab to Home, and exits from Home drawer`() {
        assertEquals(
            TvDrawerBackAction.CLOSE_DRAWER,
            tvDrawerBackActionFor(drawerExpanded = true, hasOpenDetail = true, hasOpenModal = false, activePlace = DishPlace.CONNECTIONS),
        )
        assertEquals(
            TvDrawerBackAction.RETURN_TO_HOME,
            tvDrawerBackActionFor(drawerExpanded = true, hasOpenDetail = false, hasOpenModal = false, activePlace = DishPlace.SETTINGS),
        )
        assertEquals(
            TvDrawerBackAction.PASS_THROUGH,
            tvDrawerBackActionFor(drawerExpanded = true, hasOpenDetail = false, hasOpenModal = false, activePlace = DishPlace.HOME),
        )
        assertEquals(
            TvDrawerBackAction.OPEN_DRAWER,
            tvDrawerBackActionFor(drawerExpanded = false, hasOpenDetail = false, hasOpenModal = false, activePlace = DishPlace.SETTINGS),
        )
    }
}
