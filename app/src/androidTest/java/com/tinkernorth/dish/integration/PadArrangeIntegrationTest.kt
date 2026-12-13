// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.materialswitch.MaterialSwitch
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.PadControl
import com.tinkernorth.dish.source.store.PadArrangementStore
import com.tinkernorth.dish.source.store.PadTitleBarStore
import com.tinkernorth.dish.ui.common.GamepadLayout
import com.tinkernorth.dish.ui.common.GamepadTouchView
import com.tinkernorth.dish.ui.main.GamepadOverlayActivity
import com.tinkernorth.dish.ui.main.PadArrangeActivity
import com.tinkernorth.dish.ui.main.PadArrangeViewModel
import com.tinkernorth.dish.ui.settings.SettingsActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

/**
 * The on-screen pad's arranger (#225), end to end on a device: a finger in the arranger moves and
 * hides a control and the pad then plays that way, the arranger's tools stay buttons and a drag
 * stays kept when its window changes shape, the arranger and the pad keep the whole screen through
 * a menu or a dialog, the pad's own menu hides its title bar and Settings brings it back, and
 * Settings opens the arranger on the style the pad last played as.
 */
@RunWith(AndroidJUnit4::class)
class PadArrangeIntegrationTest {
    @get:Rule val fullScreenNotice = FullScreenNoticeConfirmed()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private lateinit var arrangements: PadArrangementStore
    private lateinit var titleBar: PadTitleBarStore

    // The stores are the app's own singletons, reached through the pad's injected fields: the
    // suite runs production wiring and has no test component to ask.
    @Before
    fun setUp() {
        AppSingletons.grab()
        ActivityScenario.launch<GamepadOverlayActivity>(overlayIntent(GamepadSkin.Xbox360)).use { scenario ->
            arrangements = scenario.read { it.padArrangements }
            titleBar = scenario.read { it.padTitleBar }
        }
        putEverythingBack()
    }

    @After
    fun tearDown() {
        putEverythingBack()
    }

    private fun putEverythingBack() {
        GamepadSkin.entries.forEach(arrangements::reset)
        titleBar.setShown(true)
    }

    @Test
    fun aControlDraggedInTheArrangerSitsThereOnThePad() {
        val moved =
            ActivityScenario.launch<PadArrangeActivity>(arrangerIntent(GamepadSkin.Xbox360)).use { scenario ->
                val stick = settledLayout(scenario).leftStick
                val wantedX = stick.cx + TRAVEL_PX

                drag(scenario, fromX = stick.cx, fromY = stick.cy, toX = wantedX, toY = stick.cy)

                val followed = await { near(laidOutNow(scenario)?.leftStick?.cx, wantedX) }
                val at = laidOutNow(scenario)?.leftStick
                assertTrue("the stick should follow the finger from ${stick.cx} to $wantedX; it is at $at", followed)
                assertTrue("the move should be kept", await { keptCentreOf(PadControl.LEFT_STICK) })
                settledLayout(scenario).leftStick
            }

        ActivityScenario.launch<GamepadOverlayActivity>(overlayIntent(GamepadSkin.Xbox360)).use { scenario ->
            val placed = await { laidOutNow(scenario)?.leftStick.let { near(it?.cx, moved.cx) && near(it?.cy, moved.cy) } }
            val at = laidOutNow(scenario)?.leftStick
            assertTrue("the pad should put the stick at $moved, where the arranger left it; it is at $at", placed)
        }
    }

    @Test
    fun aControlHiddenInTheArrangerIsLeftOffThePad() {
        ActivityScenario.launch<PadArrangeActivity>(arrangerIntent(GamepadSkin.Xbox360)).use { scenario ->
            val dpad = settledLayout(scenario).dpadRect

            tap(scenario, dpad.centerX, dpad.centerY)
            val offered = await { scenario.readNow { actionShown(it, R.id.action_toggle_hidden) } }
            assertTrue("picking the d-pad should offer to hide it; the arranger says \"${arrangerSubtitle()}\"", offered)
            scenario.onActivity { it.findViewById<View>(R.id.action_toggle_hidden).performClick() }

            assertTrue("the hide should be kept", await { PadControl.DPAD in arrangements.arrangementFor(GamepadSkin.Xbox360).hidden })
        }

        ActivityScenario.launch<GamepadOverlayActivity>(overlayIntent(GamepadSkin.Xbox360)).use { scenario ->
            assertTrue("the pad should leave the d-pad off", await { laidOutNow(scenario)?.shows(PadControl.DPAD) == false })
        }
    }

    // A toolbar settles how many of its actions are buttons when its menu first forms. The arranger
    // opens from portrait screens and turns to landscape, and a phone can unfold or a split widen
    // under it, so its tools must still be buttons once its window has grown.
    @Test
    fun theArrangersToolsAreButtonsOnceItsWindowHasGrown() {
        try {
            shell("wm size $NARROW_DISPLAY")
            ActivityScenario.launch<PadArrangeActivity>(arrangerIntent(GamepadSkin.Xbox360)).use { scenario ->
                settledLayout(scenario)
                val narrowWidth = scenario.read { pad(it).width }
                assertTrue("the arranger's menu should form", await { scenario.readNow { arrangerToolbar(it).menu.size() > 0 } })

                shell("wm size reset")
                assertTrue("the arranger should grow with the display", await { scenario.readNow { pad(it).width > narrowWidth } })
                val dpad = settledLayout(scenario).dpadRect
                tap(scenario, dpad.centerX, dpad.centerY)

                val allButtons = await { scenario.readNow(::toolsShownAsButtons).size == TOOLS.size }
                val buttons = scenario.readNow(::toolsShownAsButtons)
                val says = arrangerSubtitle()
                assertTrue("picking the d-pad should make every tool a button, not only $buttons; the arranger says \"$says\"", allButtons)
            }
        } finally {
            shell("wm size reset")
        }
    }

    // The arranger is made again when its window changes shape. A control being dragged just then
    // stays where the finger had taken it, as if the finger had lifted there.
    @Test
    fun aDragCutShortByTheWindowChangingShapeIsKept() {
        try {
            ActivityScenario.launch<PadArrangeActivity>(arrangerIntent(GamepadSkin.Xbox360)).use { scenario ->
                val stick = settledLayout(scenario).leftStick
                val origin = scenario.read { onScreen(pad(it)) }
                val x = origin.left + stick.cx
                val y = origin.top + stick.cy
                val downAt = SystemClock.uptimeMillis()
                send(MotionEvent.ACTION_DOWN, downAt, x, y)
                repeat(RESTING_SAMPLES) { send(MotionEvent.ACTION_MOVE, downAt, x + TRAVEL_PX, y) }

                shell("wm size $NARROW_DISPLAY")

                assertTrue("the move should be kept though the finger never lifted", await { keptCentreOf(PadControl.LEFT_STICK) })
            }
        } finally {
            shell("wm size reset")
        }
    }

    // Below Android 11 the window that has the focus decides the system bars, and when it shows
    // them the system takes the full-screen flags off every window, the arranger's among them. A
    // menu's popup takes the focus, so once the menu closes the arranger must give the pad its whole
    // frame back, or a control dragged then lands where the pad does not put it.
    @Test
    fun theArrangerKeepsThePadsFrameThroughItsMenu() {
        ActivityScenario.launch<PadArrangeActivity>(arrangerIntent(GamepadSkin.Xbox360)).use { scenario ->
            val framed = settledLayout(scenario)

            scenario.onActivity { arrangerToolbar(it).showOverflowMenu() }
            awayAndBack(scenario) { scenario.onActivity { arrangerToolbar(it).hideOverflowMenu() } }

            assertEquals("the arranger should lay the pad out as before its menu opened", framed, settledLayout(scenario))
        }
    }

    // The same for the pad and a dialog, as its connection details open in.
    @Test
    fun thePadKeepsItsFrameThroughADialog() {
        ActivityScenario.launch<GamepadOverlayActivity>(overlayIntent(GamepadSkin.Xbox360)).use { scenario ->
            val framed = settledLayout(scenario)

            scenario.onActivity { toolbar(it).menu.performIdentifierAction(R.id.action_connection_info, 0) }
            awayAndBack(scenario) { instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK) }

            assertEquals("the pad should lay itself out as before the dialog opened", framed, settledLayout(scenario))
        }
    }

    @Test
    fun thePadsMenuHidesItsTitleBarAndSettingsBringsItBack() {
        ActivityScenario.launch<GamepadOverlayActivity>(overlayIntent(GamepadSkin.Xbox360)).use { scenario ->
            val offers = await { scenario.readNow { menuOffers(it, R.id.action_hide_title_bar) } }
            assertTrue("the pad's menu should offer to hide its title bar", offers)

            scenario.onActivity { toolbar(it).menu.performIdentifierAction(R.id.action_hide_title_bar, 0) }

            assertTrue("the title bar should go", await { scenario.readNow { !toolbar(it).isShown } })
            assertFalse("hiding the bar should be kept", titleBar.state.value)
        }

        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            assertFalse("Settings should show the bar as hidden", scenario.read { titleBarSwitch(it).isChecked })

            scenario.onActivity { titleBarSwitch(it).performClick() }

            assertTrue("the switch should bring the bar back", await { titleBar.state.value })
        }

        ActivityScenario.launch<GamepadOverlayActivity>(overlayIntent(GamepadSkin.Xbox360)).use { scenario ->
            assertTrue("the pad should show its title bar again", await { scenario.readNow { toolbar(it).isShown } })
        }
    }

    @Test
    fun settingsOpensTheArrangerOnTheStyleThePadLastPlayedAs() {
        ActivityScenario.launch<GamepadOverlayActivity>(overlayIntent(GamepadSkin.PlayStation)).use { }
        val expected = context.getString(R.string.pad_arrange_subtitle_pick, context.getString(R.string.pad_skin_playstation))

        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { it.findViewById<View>(R.id.cardPadArrange).performClick() }

            assertTrue("the arranger should open on PlayStation, not ${arrangerSubtitle()}", await { arrangerSubtitle() == expected })
            instrumentation.runOnMainSync { resumedArranger()?.finish() }
        }
    }

    private fun overlayIntent(skin: GamepadSkin): Intent =
        Intent(context, GamepadOverlayActivity::class.java).putExtra(GamepadOverlayActivity.EXTRA_GAMEPAD_SKIN, skin.name)

    private fun arrangerIntent(skin: GamepadSkin): Intent =
        Intent(context, PadArrangeActivity::class.java).putExtra(PadArrangeViewModel.EXTRA_GAMEPAD_SKIN, skin.name)

    private fun pad(activity: Activity): GamepadTouchView = activity.findViewById(R.id.gamepadTouchView)

    private fun toolbar(activity: Activity): MaterialToolbar = activity.findViewById(R.id.overlayToolbar)

    private fun arrangerToolbar(activity: Activity): MaterialToolbar = activity.findViewById(R.id.arrangeToolbar)

    private fun titleBarSwitch(activity: Activity): MaterialSwitch = activity.findViewById(R.id.switchPadTitleBar)

    private fun actionShown(
        activity: Activity,
        id: Int,
    ): Boolean = activity.findViewById<View>(id)?.isShown == true

    private fun toolsShownAsButtons(activity: Activity): List<String> =
        TOOLS.filter { actionShown(activity, it) }.map(activity.resources::getResourceEntryName)

    private fun menuOffers(
        activity: Activity,
        id: Int,
    ): Boolean = toolbar(activity).menu.findItem(id) != null

    // Waits for another window to take the focus from the scenario's, then for the screen to go
    // still under it, the system's bars come with it; [close] shuts that window, and the focus must
    // come back.
    private fun <A : Activity> awayAndBack(
        scenario: ActivityScenario<A>,
        close: () -> Unit,
    ) {
        assertTrue("another window should take the focus", await { !scenario.readNow(::hasFocus) })
        instrumentation.uiAutomation.waitForIdle(QUIET_MS, QUIET_TIMEOUT_MS)
        close()
        assertTrue("the focus should come back once that window closes", await { scenario.readNow(::hasFocus) })
    }

    private fun hasFocus(activity: Activity): Boolean = activity.window.decorView.hasWindowFocus()

    private fun keptCentreOf(control: PadControl): Boolean =
        arrangements
            .arrangementFor(GamepadSkin.Xbox360)
            .placementOf(control)
            .centre != null

    private fun <A : Activity> laidOutNow(scenario: ActivityScenario<A>): GamepadLayout? {
        val seen = AtomicReference<GamepadLayout?>()
        scenario.onActivity { seen.set(pad(it).laidOut) }
        return seen.get()
    }

    // The pad as it rests once the screen has turned to landscape: the same layout twice running.
    private fun <A : Activity> settledLayout(scenario: ActivityScenario<A>): GamepadLayout {
        var last: GamepadLayout? = null
        val settled =
            await {
                val now = landscapeLayout(scenario)
                val isSettled = now != null && now == last
                last = now
                Thread.sleep(SETTLE_MS)
                isSettled
            }
        assertTrue("the pad should lay itself out in landscape", settled)
        return checkNotNull(last)
    }

    private fun <A : Activity> landscapeLayout(scenario: ActivityScenario<A>): GamepadLayout? {
        val seen = AtomicReference<GamepadLayout?>()
        scenario.onActivity { seen.set(readLandscapeLayout(it)) }
        return seen.get()
    }

    private fun readLandscapeLayout(activity: Activity): GamepadLayout? {
        val view = pad(activity)
        val isLandscape = activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return if (isLandscape && view.width > view.height) view.laidOut else null
    }

    private fun near(
        actual: Float?,
        expected: Float,
    ): Boolean = actual != null && abs(actual - expected) <= PX_TOLERANCE

    private fun <A : Activity> tap(
        scenario: ActivityScenario<A>,
        x: Float,
        y: Float,
    ) {
        val origin = scenario.read { onScreen(pad(it)) }
        val downAt = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, downAt, origin.left + x, origin.top + y)
        send(MotionEvent.ACTION_UP, downAt, origin.left + x, origin.top + y)
    }

    // One finger, down on the control, moved in steps and rested where it stops before it lifts,
    // as a finger does. Android resamples a moving finger to the frame from its last two samples;
    // resting leaves both on the end point, so the control is drawn where the finger stopped.
    private fun <A : Activity> drag(
        scenario: ActivityScenario<A>,
        fromX: Float,
        fromY: Float,
        toX: Float,
        toY: Float,
    ) {
        val origin = scenario.read { onScreen(pad(it)) }
        val downAt = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, downAt, origin.left + fromX, origin.top + fromY)
        for (step in 1..DRAG_STEPS) {
            val share = step / DRAG_STEPS.toFloat()
            val x = origin.left + fromX + (toX - fromX) * share
            val y = origin.top + fromY + (toY - fromY) * share
            send(MotionEvent.ACTION_MOVE, downAt, x, y)
        }
        repeat(RESTING_SAMPLES) { send(MotionEvent.ACTION_MOVE, downAt, origin.left + toX, origin.top + toY) }
        send(MotionEvent.ACTION_UP, downAt, origin.left + toX, origin.top + toY)
    }

    private fun send(
        action: Int,
        downAt: Long,
        x: Float,
        y: Float,
    ) {
        Thread.sleep(STEP_MS)
        val event = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, x, y, 0)
        instrumentation.sendPointerSync(event)
        event.recycle()
    }

    private fun resumedArranger(): PadArrangeActivity? =
        ActivityLifecycleMonitorRegistry
            .getInstance()
            .getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<PadArrangeActivity>()
            .firstOrNull()

    private fun arrangerSubtitle(): String? {
        val seen = AtomicReference<String?>()
        instrumentation.runOnMainSync { seen.set(readArrangerSubtitle()) }
        return seen.get()
    }

    private fun readArrangerSubtitle(): String? = resumedArranger()?.let(::arrangerToolbar)?.subtitle?.toString()

    private companion object {
        const val TRAVEL_PX = 150f
        const val PX_TOLERANCE = 1f
        const val DRAG_STEPS = 10
        const val RESTING_SAMPLES = 2

        // A display this size is under 500 dp wide in landscape, where a toolbar keeps fewer slots.
        const val NARROW_DISPLAY = "600x1250"
        val TOOLS = listOf(R.id.action_smaller, R.id.action_larger, R.id.action_toggle_hidden)
        const val STEP_MS = 16L
        const val SETTLE_MS = 200L

        // How long the screen stays still once another window's bars have come with it, and how long
        // a test gives it to.
        const val QUIET_MS = 500L
        const val QUIET_TIMEOUT_MS = 5_000L
    }
}
