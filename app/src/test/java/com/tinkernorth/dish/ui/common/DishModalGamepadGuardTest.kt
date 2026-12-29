// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Window
import com.tinkernorth.dish.hotpath.overlay.GamepadActivityHost
import com.tinkernorth.dish.ui.kit.ShellModalRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DishModalGamepadGuardTest {
    @Test
    fun `ShellModalRegistry tracks nested modals without dropping below zero`() {
        val registry = ShellModalRegistry()
        assertFalse(registry.hasActiveModal())
        assertEquals(0, registry.activeCount.value)

        registry.enter()
        registry.enter()
        assertTrue(registry.hasActiveModal())
        assertEquals(2, registry.activeCount.value)

        registry.exit()
        assertTrue(registry.hasActiveModal())
        assertEquals(1, registry.activeCount.value)

        registry.exit()
        registry.exit()
        assertFalse(registry.hasActiveModal())
        assertEquals(0, registry.activeCount.value)
    }

    @Test
    fun `shouldPreserveWindowFedPadsOnFocusLoss only preserves when focus moved to an active own modal while resumed`() {
        assertTrue(shouldPreserveWindowFedPadsOnFocusLoss(hasFocus = false, hasActiveOwnModal = true, isActivityResumed = true))
        assertFalse(shouldPreserveWindowFedPadsOnFocusLoss(hasFocus = true, hasActiveOwnModal = true, isActivityResumed = true))
        assertFalse(shouldPreserveWindowFedPadsOnFocusLoss(hasFocus = false, hasActiveOwnModal = false, isActivityResumed = true))
        assertFalse(shouldPreserveWindowFedPadsOnFocusLoss(hasFocus = false, hasActiveOwnModal = true, isActivityResumed = false))
    }

    @Test
    fun `installGamepadGuardOnWindow intercepts known gamepad key and motion events and restores delegate on detach`() {
        val original = mockk<Window.Callback>(relaxed = true)
        var installedCallback: Window.Callback? = original
        val window = mockk<Window>()
        every { window.callback } answers { installedCallback }
        every { window.callback = any() } answers { installedCallback = firstArg() }

        val gamepadHost = mockk<GamepadActivityHost>()
        val padKey = mockk<KeyEvent>()
        val uiBackKey = mockk<KeyEvent>()
        val padMotion = mockk<MotionEvent>()
        val touchHover = mockk<MotionEvent>()
        every { gamepadHost.dispatchKeyEvent(padKey) } returns true
        every { gamepadHost.dispatchKeyEvent(uiBackKey) } returns false
        every { gamepadHost.dispatchGenericMotionEvent(padMotion) } returns true
        every { gamepadHost.dispatchGenericMotionEvent(touchHover) } returns false
        every { original.dispatchKeyEvent(uiBackKey) } returns true
        every { original.dispatchGenericMotionEvent(touchHover) } returns false

        val handle = installGamepadGuardOnWindow(window, gamepadHost)
        assertNotNull(handle)

        assertTrue(installedCallback!!.dispatchKeyEvent(padKey))
        verify(exactly = 0) { original.dispatchKeyEvent(padKey) }

        assertTrue(installedCallback!!.dispatchKeyEvent(uiBackKey))
        verify(exactly = 1) { original.dispatchKeyEvent(uiBackKey) }

        assertTrue(installedCallback!!.dispatchGenericMotionEvent(padMotion))
        verify(exactly = 0) { original.dispatchGenericMotionEvent(padMotion) }

        assertFalse(installedCallback!!.dispatchGenericMotionEvent(touchHover))
        verify(exactly = 1) { original.dispatchGenericMotionEvent(touchHover) }

        handle!!.detach()
        assertSame(original, installedCallback)
    }
}
