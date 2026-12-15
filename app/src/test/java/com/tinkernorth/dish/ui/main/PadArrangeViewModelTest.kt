// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import androidx.lifecycle.SavedStateHandle
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.MIN_SIZE_PERCENT
import com.tinkernorth.dish.core.model.PadArrangement
import com.tinkernorth.dish.core.model.PadControl
import com.tinkernorth.dish.core.model.PadOrientation
import com.tinkernorth.dish.core.model.PadPoint
import com.tinkernorth.dish.di.AppModule
import com.tinkernorth.dish.repository.PadArrangementRepository
import com.tinkernorth.dish.repository.mapBackedPrefs
import com.tinkernorth.dish.source.store.LastPadSkinStore
import com.tinkernorth.dish.source.store.PadArrangementStore
import com.tinkernorth.dish.ui.common.ArrangeTouch
import com.tinkernorth.dish.ui.common.GamepadLayout
import com.tinkernorth.dish.ui.common.NO_INSETS
import com.tinkernorth.dish.ui.common.PadFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

// The arranger (#225): a finger picks and moves a control, the title bar's actions size it, hide it
// and show it again, and what a person settles on is kept for the on-screen pad to use.
@OptIn(ExperimentalCoroutinesApi::class)
class PadArrangeViewModelTest {
    private val backing = mutableMapOf<String, Any?>()
    private lateinit var arrangements: PadArrangementStore
    private lateinit var lastSkin: LastPadSkinStore
    private val frame = PadFrame(width = WIDTH, height = HEIGHT, density = DENSITY, insets = NO_INSETS)
    private val own: GamepadLayout = arrangedLayout(frame, GamepadSkin.Xbox360, PadArrangement())

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val (context, _) = mapBackedPrefs(backing)
        arrangements = PadArrangementStore(PadArrangementRepository(context, AppModule.provideJson()))
        lastSkin = LastPadSkinStore(context)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun arranger(skin: GamepadSkin? = GamepadSkin.Xbox360): PadArrangeViewModel {
        val extras = skin?.let { mapOf(PadArrangeViewModel.EXTRA_GAMEPAD_SKIN to it.name) }.orEmpty()
        return PadArrangeViewModel(arrangements, lastSkin, SavedStateHandle(extras)).also { it.onPadFrame(frame) }
    }

    private fun PadArrangeViewModel.press(
        x: Float,
        y: Float,
    ) = onArrangeTouch(ArrangeTouch.Press(x, y))

    private fun PadArrangeViewModel.drag(
        x: Float,
        y: Float,
    ) = onArrangeTouch(ArrangeTouch.Drag(x, y))

    private fun PadArrangeViewModel.release() = onArrangeTouch(ArrangeTouch.Release)

    private fun PadArrangeViewModel.picked(): PadSelection? = uiState.value.selection

    private fun PadArrangeViewModel.drawn(): GamepadLayout = arrangedLayout(frame, uiState.value.skin, uiState.value.arrangement)

    private fun PadArrangeViewModel.pickDpad() = press(own.dpadRect.centerX, own.dpadRect.centerY).also { release() }

    @Test
    fun `the arranger opens on the skin it was asked for, as that skin is arranged`() {
        val kept = PadArrangement().withSize(PadControl.HOME, 150)
        arrangements.save(GamepadSkin.DualSense, kept)

        val state = arranger(GamepadSkin.DualSense).uiState.value

        assertEquals(GamepadSkin.DualSense, state.skin)
        assertEquals(kept, state.arrangement)
        assertNull(state.selection)
    }

    @Test
    fun `asked for no style, the arranger opens on the one the pad last played as`() {
        val kept = PadArrangement().withHidden(PadControl.LB, hidden = true)
        arrangements.save(GamepadSkin.PlayStation, kept)
        lastSkin.played(GamepadSkin.PlayStation)

        val state = arranger(skin = null).uiState.value

        assertEquals(GamepadSkin.PlayStation, state.skin)
        assertEquals(kept, state.arrangement)
    }

    @Test
    fun `a finger on a control picks it`() {
        val vm = arranger()

        vm.press(own.leftStick.cx, own.leftStick.cy)

        val selection = vm.picked() ?: error("nothing picked")
        assertEquals(PadControl.LEFT_STICK, selection.control)
        assertEquals(100, selection.sizePercent)
        assertFalse(selection.hidden)
    }

    @Test
    fun `a finger on bare pad lets go of the picked control`() {
        val vm = arranger()
        vm.press(own.leftStick.cx, own.leftStick.cy)
        vm.release()
        val picked = vm.picked()

        vm.press(WIDTH / 2f, HEIGHT * 0.7f)

        assertEquals(PadControl.LEFT_STICK, picked?.control)
        assertNull(vm.picked())
    }

    @Test
    fun `dragging a control moves it as far as the finger went`() {
        val vm = arranger()

        vm.press(own.leftStick.cx + GRIP, own.leftStick.cy)
        vm.drag(own.leftStick.cx + GRIP + TRAVEL, own.leftStick.cy + TRAVEL)
        vm.release()

        val moved = vm.drawn().leftStick
        assertEquals(own.leftStick.cx + TRAVEL, moved.cx, EPSILON)
        assertEquals(own.leftStick.cy + TRAVEL, moved.cy, EPSILON)
        assertEquals(own.leftStick.radius, moved.radius, EPSILON)
    }

    @Test
    fun `a control dragged past an edge waits there and comes back with the finger`() {
        val vm = arranger()
        vm.press(own.leftStick.cx, own.leftStick.cy)

        vm.drag(-WIDTH.toFloat(), own.leftStick.cy)
        val atTheEdge = vm.drawn().leftStick
        vm.drag(own.leftStick.cx + TRAVEL, own.leftStick.cy)
        vm.release()

        assertEquals(frame.safeArea.left, atTheEdge.bounds.left, EPSILON)
        assertEquals(own.leftStick.cx + TRAVEL, vm.drawn().leftStick.cx, EPSILON)
    }

    @Test
    fun `a moved control is kept only once the finger lifts`() {
        val vm = arranger()
        vm.press(own.leftStick.cx, own.leftStick.cy)
        vm.drag(own.leftStick.cx + TRAVEL, own.leftStick.cy)

        val whileDragging = arrangements.arrangementFor(GamepadSkin.Xbox360)
        vm.release()

        assertEquals(PadArrangement(), whileDragging)
        assertEquals(vm.uiState.value.arrangement, arrangements.arrangementFor(GamepadSkin.Xbox360))
        assertTrue(arrangements.arrangementFor(GamepadSkin.Xbox360).placementOf(PadControl.LEFT_STICK).centre != null)
    }

    @Test
    fun `a tap picks a control and keeps nothing`() {
        val vm = arranger()

        vm.press(own.leftStick.cx, own.leftStick.cy)
        vm.release()

        assertEquals(PadControl.LEFT_STICK, vm.picked()?.control)
        assertEquals(emptyMap<String, Any?>(), backing)
    }

    @Test
    fun `growing a control steps it up ten percent and keeps it`() {
        val vm = arranger()
        vm.pickDpad()

        vm.grow()

        assertEquals(110, vm.picked()?.sizePercent)
        assertEquals(110, arrangements.arrangementFor(GamepadSkin.Xbox360).placementOf(PadControl.DPAD).sizePercent)
        assertEquals(own.dpadRect.width * 1.1f, vm.drawn().dpadRect.width, EPSILON)
    }

    // The trigger rail already spans most of the pad's height, so it fills it within two steps.
    @Test
    fun `a control that fills the pad stops growing and says how big it is drawn`() {
        val vm = arranger()
        vm.press(own.ltRect.centerX, own.ltRect.centerY)
        vm.release()

        vm.grow()
        vm.grow()
        val filled = vm.uiState.value
        vm.grow()

        assertEquals(frame.safeArea.height, vm.drawn().ltRect.height, EPSILON)
        assertFalse(filled.selection?.canGrow ?: true)
        assertEquals(115, filled.selection?.sizePercent)
        assertEquals(filled.arrangement, vm.uiState.value.arrangement)
    }

    @Test
    fun `shrinking a control held to the pad shrinks what is drawn`() {
        val vm = arranger()
        vm.press(own.ltRect.centerX, own.ltRect.centerY)
        vm.release()
        vm.grow()
        vm.grow()

        vm.shrink()

        assertEquals(110, vm.picked()?.sizePercent)
        assertEquals(own.ltRect.height * 1.1f, vm.drawn().ltRect.height, EPSILON)
    }

    @Test
    fun `a control at the smallest size cannot shrink`() {
        val vm = arranger()
        vm.pickDpad()

        repeat(SHRINKS_TO_THE_SMALLEST) { vm.shrink() }
        val smallest = vm.uiState.value
        vm.shrink()

        assertEquals(MIN_SIZE_PERCENT, smallest.selection?.sizePercent)
        assertFalse(smallest.selection?.canShrink ?: true)
        assertEquals(smallest.arrangement, vm.uiState.value.arrangement)
    }

    @Test
    fun `a hidden control is kept hidden until it is shown again`() {
        val vm = arranger()
        vm.pickDpad()

        vm.toggleHidden()
        val hidden = arrangements.arrangementFor(GamepadSkin.Xbox360).hidden
        vm.toggleHidden()

        assertEquals(setOf(PadControl.DPAD), hidden)
        assertEquals(emptySet<PadControl>(), arrangements.arrangementFor(GamepadSkin.Xbox360).hidden)
        assertFalse(vm.picked()?.hidden ?: true)
    }

    @Test
    fun `a hidden control can still be picked`() {
        val vm = arranger()
        vm.pickDpad()
        vm.toggleHidden()
        vm.press(WIDTH / 2f, HEIGHT * 0.7f)
        vm.release()

        vm.pickDpad()

        assertEquals(PadControl.DPAD, vm.picked()?.control)
        assertTrue(vm.picked()?.hidden ?: false)
    }

    @Test
    fun `the actions do nothing while nothing is picked`() {
        val vm = arranger()

        vm.grow()
        vm.shrink()
        vm.toggleHidden()

        assertEquals(PadArrangement(), vm.uiState.value.arrangement)
        assertEquals(emptyMap<String, Any?>(), backing)
    }

    @Test
    fun `choosing another skin shows that skin's arrangement and drops the pick`() {
        val kept = PadArrangement().withCentre(PadControl.HOME, PadPoint(0.5f, 0.9f))
        arrangements.save(GamepadSkin.Switch, kept)
        val vm = arranger()
        vm.pickDpad()

        vm.chooseSkin(GamepadSkin.Switch)

        assertEquals(GamepadSkin.Switch, vm.uiState.value.skin)
        assertEquals(kept, vm.uiState.value.arrangement)
        assertNull(vm.picked())
    }

    // Android can end the app's process in the background and make the arranger again from what
    // it saved; the style a person chose must be the one it opens on.
    @Test
    fun `a chosen style is the one the arranger shows when it is made again`() {
        val saved = SavedStateHandle(mapOf(PadArrangeViewModel.EXTRA_GAMEPAD_SKIN to GamepadSkin.Xbox360.name))
        PadArrangeViewModel(arrangements, lastSkin, saved).chooseSkin(GamepadSkin.Switch)

        val madeAgain = PadArrangeViewModel(arrangements, lastSkin, saved)

        assertEquals(GamepadSkin.Switch, madeAgain.uiState.value.skin)
    }

    @Test
    fun `a reset puts the skin back as it has it and drops the pick`() {
        arrangements.save(GamepadSkin.Xbox360, PadArrangement().withSize(PadControl.DPAD, 120))
        val vm = arranger()
        vm.pickDpad()

        vm.reset()

        assertEquals(PadArrangement(), vm.uiState.value.arrangement)
        assertNull(vm.picked())
        assertEquals(PadArrangement(), arrangements.arrangementFor(GamepadSkin.Xbox360))
    }

    @Test
    fun `rotating to upright loads and saves the upright bucket without overwriting landscape`() {
        val landscapeSaved = PadArrangement().withSize(PadControl.DPAD, 120)
        val uprightSaved = PadArrangement().withSize(PadControl.FACE_BUTTONS, 140)
        arrangements.save(GamepadSkin.Xbox360, landscapeSaved, PadOrientation.LANDSCAPE)
        arrangements.save(GamepadSkin.Xbox360, uprightSaved, PadOrientation.UPRIGHT)

        val vm = arranger()
        assertEquals(landscapeSaved, vm.uiState.value.arrangement)

        val uprightFrame = PadFrame(width = 720, height = 1600, density = DENSITY, insets = NO_INSETS)
        vm.onPadFrame(uprightFrame)
        assertEquals(uprightSaved, vm.uiState.value.arrangement)

        vm.reset()
        assertEquals(PadArrangement(), arrangements.arrangementFor(GamepadSkin.Xbox360, PadOrientation.UPRIGHT))
        assertEquals(landscapeSaved, arrangements.arrangementFor(GamepadSkin.Xbox360, PadOrientation.LANDSCAPE))
    }

    private companion object {
        const val WIDTH = 2000
        const val HEIGHT = 1000
        const val DENSITY = 2f
        const val GRIP = 30f
        const val TRAVEL = 120f
        const val SHRINKS_TO_THE_SMALLEST = 5
        const val EPSILON = 0.01f
    }
}
