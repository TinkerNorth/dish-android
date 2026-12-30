// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.app.Activity
import android.app.UiAutomation
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.SystemClock
import android.view.Display
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.google.android.material.appbar.MaterialToolbar
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.PadControl
import com.tinkernorth.dish.core.model.PadOrientation
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.store.PadArrangementStore
import com.tinkernorth.dish.source.store.PadTitleBarStore
import com.tinkernorth.dish.ui.common.GamepadLayout
import com.tinkernorth.dish.ui.common.GamepadTouchView
import com.tinkernorth.dish.ui.main.GamepadOverlayActivity
import com.tinkernorth.dish.ui.main.MainActivity
import com.tinkernorth.dish.ui.main.PadArrangeActivity
import com.tinkernorth.dish.ui.main.PadArrangeViewModel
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
import kotlin.math.max

/**
 * The on-screen pad's arranger (#225), end to end on a device: a finger in the arranger moves and
 * hides a control and the pad then plays that way, the arranger's tools stay buttons and a drag
 * stays kept when its window changes shape, the arranger and the pad keep the whole screen through
 * a menu or a dialog, both turn with the phone, the pad's own menu hides its title bar and Settings
 * brings it back, and Settings opens the arranger on the style the pad last played as.
 */
@RunWith(AndroidJUnit4::class)
class PadArrangeIntegrationTest {
    @get:Rule val fullScreenNotice = FullScreenNoticeConfirmed()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private lateinit var arrangements: PadArrangementStore
    private lateinit var titleBar: PadTitleBarStore
    private var satellite: FakeSatellite? = null
    private lateinit var connectionId: String

    // The stores are the app's own singletons, reached through the pad's injected fields: the
    // suite runs production wiring and has no test component to ask.
    @Before
    fun setUp() {
        setRotation(UiAutomation.ROTATION_FREEZE_0)
        AppSingletons.grab()
        val liveSatellite = FakeSatellite()
        satellite = liveSatellite
        val server = liveSatellite.server()
        connectionId = satelliteConnectionIdFor(server)
        AppSingletons.satellite.pairWithPin(server, "1234")
        assertTrue(
            "session should reach Live",
            await {
                AppSingletons.satellite
                    .get(connectionId)
                    ?.state
                    ?.value == SatelliteSessionState.Live
            },
        )
        assertTrue(
            "hub should bind the virtual pad",
            AppSingletons.hub.bind(VIRTUAL_SLOT_ID, connectionId, CONTROLLER_TYPE_XBOX),
        )
        ActivityScenario.launch<GamepadOverlayActivity>(overlayIntent(GamepadSkin.Xbox360)).use { scenario ->
            arrangements = scenario.read { it.padArrangements }
            titleBar = scenario.read { it.padTitleBar }
        }
        putEverythingBack()
    }

    @After
    fun tearDown() {
        try {
            putEverythingBack()
        } finally {
            AppSingletons.resetConnections()
            satellite?.close()
            satellite = null
            shell("wm size reset")
            setRotation(UiAutomation.ROTATION_UNFREEZE)
        }
    }

    private fun putEverythingBack() {
        if (::arrangements.isInitialized) GamepadSkin.entries.forEach(arrangements::reset)
        if (::titleBar.isInitialized) titleBar.setShown(true)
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
            awaitShape(scenario, landscapeDisplay(), ::readLandscapeLayout)
            val placed =
                await {
                    orientedLayout(scenario, ::readLandscapeLayout)?.leftStick.let {
                        near(it?.cx, moved.cx) && near(it?.cy, moved.cy)
                    }
                }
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
            awaitShape(scenario, landscapeDisplay(), ::readLandscapeLayout)
            assertTrue(
                "the pad should leave the d-pad off",
                await { orientedLayout(scenario, ::readLandscapeLayout)?.shows(PadControl.DPAD) == false },
            )
        }
    }

    // A toolbar settles how many of its actions are buttons when its menu first forms. The arranger
    // opens from portrait screens and turns to landscape, and a phone can unfold or a split widen
    // under it, so its tools must still be buttons once its window has grown.
    @Test
    fun theArrangersToolsAreButtonsOnceItsWindowHasGrown() {
        shell("wm size $NARROW_DISPLAY")
        ActivityScenario.launch<PadArrangeActivity>(arrangerIntent(GamepadSkin.Xbox360)).use { scenario ->
            settledLayout(scenario, NARROW_DISPLAY)
            val narrowWidth = scenario.read { pad(it).width }
            assertTrue("the arranger's menu should form", await { scenario.readNow { arrangerToolbar(it).menu.size() > 0 } })

            shell("wm size ${landscapeDisplay()}")
            assertTrue("the arranger should grow with the display", await { scenario.read { pad(it).width > narrowWidth } })
            val dpad = settledLayout(scenario).dpadRect
            tap(scenario, dpad.centerX, dpad.centerY)

            val allButtons = await { scenario.readNow(::toolsShownAsButtons).size == TOOLS.size }
            val buttons = scenario.readNow(::toolsShownAsButtons)
            val says = arrangerSubtitle()
            assertTrue("picking the d-pad should make every tool a button, not only $buttons; the arranger says \"$says\"", allButtons)
        }
    }

    // The arranger is made again when its window changes shape. A control being dragged just then
    // stays where the finger had taken it, as if the finger had lifted there.
    @Test
    fun aDragCutShortByTheWindowChangingShapeIsKept() {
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
    fun anUprightDragDoesNotMoveTheLandscapePad() {
        val untouchedLandscape =
            ActivityScenario.launch<GamepadOverlayActivity>(overlayIntent(GamepadSkin.Xbox360)).use { scenario ->
                settledLayout(scenario).leftStick
            }

        val movedUpright =
            ActivityScenario.launch<PadArrangeActivity>(arrangerIntent(GamepadSkin.Xbox360)).use { scenario ->
                val stick = settledUprightLayout(scenario).leftStick
                val wantedX = stick.cx + TRAVEL_PX

                drag(scenario, fromX = stick.cx, fromY = stick.cy, toX = wantedX, toY = stick.cy)

                assertTrue("upright drag should follow finger", await { near(laidOutNow(scenario)?.leftStick?.cx, wantedX) })
                assertTrue(
                    "upright move should be kept in the UPRIGHT bucket",
                    await { keptCentreOf(PadControl.LEFT_STICK, PadOrientation.UPRIGHT) },
                )
                assertFalse(
                    "upright move must leave LANDSCAPE untouched",
                    keptCentreOf(PadControl.LEFT_STICK, PadOrientation.LANDSCAPE),
                )
                settledUprightLayout(scenario).leftStick
            }

        ActivityScenario.launch<GamepadOverlayActivity>(overlayIntent(GamepadSkin.Xbox360)).use { scenario ->
            awaitShape(scenario, uprightDisplay(), ::readUprightLayout)
            val placed =
                await {
                    orientedLayout(scenario, ::readUprightLayout)?.leftStick.let {
                        near(it?.cx, movedUpright.cx) && near(it?.cy, movedUpright.cy)
                    }
                }
            assertTrue("upright pad should apply the upright arrangement", placed)
        }

        ActivityScenario.launch<GamepadOverlayActivity>(overlayIntent(GamepadSkin.Xbox360)).use { scenario ->
            val placed = settledLayout(scenario).leftStick
            assertEquals("landscape pad should keep its untouched layout", untouchedLandscape, placed)
        }
    }

    // The other tests shape the display without turning it, so what has these two screens turn with
    // the phone is checked on its own.
    @Test
    fun thePadAndItsArrangerTurnWithThePhone() {
        ActivityScenario.launch<GamepadOverlayActivity>(overlayIntent(GamepadSkin.Xbox360)).use(::assertTurnsWithThePhone)
        ActivityScenario.launch<PadArrangeActivity>(arrangerIntent(GamepadSkin.Xbox360)).use(::assertTurnsWithThePhone)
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

        val settingsIntent =
            Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setData(Uri.parse("dish://settings"))
        ActivityScenario.launch<MainActivity>(settingsIntent).use {
            assertFalse("Settings should record the bar as hidden", titleBar.state.value)

            titleBar.setShown(true)

            assertTrue("turning the preference on should bring the bar back", await { titleBar.state.value })
        }

        ActivityScenario.launch<GamepadOverlayActivity>(overlayIntent(GamepadSkin.Xbox360)).use { scenario ->
            assertTrue("the pad should show its title bar again", await { scenario.readNow { toolbar(it).isShown } })
        }
    }

    @Test
    fun settingsOpensTheArrangerOnTheStyleThePadLastPlayedAs() {
        ActivityScenario.launch<GamepadOverlayActivity>(overlayIntent(GamepadSkin.PlayStation)).use { }
        val expected = context.getString(R.string.pad_arrange_subtitle_pick, context.getString(R.string.pad_skin_playstation))

        val settingsIntent =
            Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_VIEW)
                .setData(Uri.parse("dish://settings"))
        ActivityScenario.launch<MainActivity>(settingsIntent).use { scenario ->
            scenario.onActivity { it.startActivity(Intent(it, PadArrangeActivity::class.java)) }

            assertTrue("the arranger should open on PlayStation, not ${arrangerSubtitle()}", await { arrangerSubtitle() == expected })
            instrumentation.runOnMainSync { resumedArranger()?.finish() }
        }
    }

    private fun overlayIntent(
        skin: GamepadSkin,
        connectionId: String = this.connectionId,
    ): Intent =
        Intent(context, GamepadOverlayActivity::class.java)
            .putExtra(GamepadOverlayActivity.EXTRA_GAMEPAD_SKIN, skin.name)
            .putExtra(GamepadOverlayActivity.EXTRA_CONNECTION_ID, connectionId)

    private fun arrangerIntent(skin: GamepadSkin): Intent =
        Intent(context, PadArrangeActivity::class.java).putExtra(PadArrangeViewModel.EXTRA_GAMEPAD_SKIN, skin.name)

    private fun pad(activity: Activity): GamepadTouchView = activity.findViewById(R.id.gamepadTouchView)

    private fun toolbar(activity: Activity): MaterialToolbar = activity.findViewById(R.id.overlayToolbar)

    private fun arrangerToolbar(activity: Activity): MaterialToolbar = activity.findViewById(R.id.arrangeToolbar)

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

    private fun <A : Activity> assertTurnsWithThePhone(scenario: ActivityScenario<A>) {
        val asked = scenario.read { it.requestedOrientation }
        assertEquals("the screen should turn as the person has the phone turn", ActivityInfo.SCREEN_ORIENTATION_FULL_USER, asked)
    }

    private fun keptCentreOf(
        control: PadControl,
        orientation: PadOrientation = PadOrientation.LANDSCAPE,
    ): Boolean =
        arrangements
            .arrangementFor(GamepadSkin.Xbox360, orientation)
            .placementOf(control)
            .centre != null

    // The tests shape the display by its size and never turn it. Between two screens the home app
    // takes a turned display back to its natural rotation, and since Android 9 the navigation bar
    // then locks it there, however late it gets to it: a pad the test had turned by then turned
    // back. At the natural rotation the same lock changes nothing.
    private fun landscapeDisplay(): String = panelSides().let { (short, long) -> "${long}x$short" }

    private fun uprightDisplay(): String = panelSides().let { (short, long) -> "${short}x$long" }

    private fun panelSides(): List<Int> {
        val display = context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        return listOf(display.mode.physicalWidth, display.mode.physicalHeight).sorted()
    }

    private fun setRotation(rotation: Int) {
        val applied = instrumentation.uiAutomation.setRotation(rotation)
        assertTrue("uiAutomation should apply rotation $rotation", applied)
    }

    private fun <A : Activity> laidOutNow(scenario: ActivityScenario<A>): GamepadLayout? {
        val seen = AtomicReference<GamepadLayout?>()
        scenario.onActivity { seen.set(pad(it).laidOut) }
        return seen.get()
    }

    // The pad as it rests once the screen has taken a landscape shape: the same layout twice running.
    private fun <A : Activity> settledLayout(
        scenario: ActivityScenario<A>,
        display: String = landscapeDisplay(),
    ): GamepadLayout =
        settledOrientedLayout(
            scenario = scenario,
            display = display,
            message = "the pad should lay itself out in landscape",
            reader = ::readLandscapeLayout,
        )

    private fun <A : Activity> settledUprightLayout(scenario: ActivityScenario<A>): GamepadLayout =
        settledOrientedLayout(
            scenario = scenario,
            display = uprightDisplay(),
            message = "the pad should lay itself out in upright",
            reader = ::readUprightLayout,
        )

    private fun <A : Activity> settledOrientedLayout(
        scenario: ActivityScenario<A>,
        display: String,
        message: String,
        reader: (Activity) -> GamepadLayout?,
    ): GamepadLayout {
        awaitShape(scenario, display, reader)
        var last: GamepadLayout? = null
        val settled =
            await {
                val now = orientedLayout(scenario, reader)
                val isSettled = now != null && now == last
                last = now
                Thread.sleep(SETTLE_MS)
                isSettled
            }
        assertTrue(message, settled)
        return checkNotNull(last)
    }

    private fun <A : Activity> awaitShape(
        scenario: ActivityScenario<A>,
        display: String,
        reader: (Activity) -> GamepadLayout?,
    ) {
        shell("wm size $display")
        // Android gives a change of screens that is stuck 5 s of its own before it lets it go on, so
        // a limit of 5 s here would end just before the focus comes.
        val reached = await { scenario.read { hasFocus(it) && reader(it) != null } }
        val standing = scenario.read(::standing)
        assertTrue("the pad should have the focus and the whole of a $display display; $standing", reached)
    }

    private fun standing(activity: Activity): String {
        val view = pad(activity)
        val whole = hasTheWholeScreen(activity)
        return "it is ${view.width}x${view.height}, has the focus: ${hasFocus(activity)}, has the whole screen: $whole"
    }

    private fun <A : Activity> orientedLayout(
        scenario: ActivityScenario<A>,
        reader: (Activity) -> GamepadLayout?,
    ): GamepadLayout? {
        val seen = AtomicReference<GamepadLayout?>()
        scenario.onActivity { seen.set(reader(it)) }
        return seen.get()
    }

    private fun readLandscapeLayout(activity: Activity): GamepadLayout? {
        val view = pad(activity)
        val isLandscape = activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        return if (isLandscape && view.width > view.height && hasTheWholeScreen(activity)) view.laidOut else null
    }

    private fun readUprightLayout(activity: Activity): GamepadLayout? {
        val view = pad(activity)
        val isPortrait = activity.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        return if (isPortrait && view.height > view.width && hasTheWholeScreen(activity)) view.laidOut else null
    }

    // Android takes the system bars away some time after a screen has asked. Until then the screen
    // keeps their room free and the pad is smaller: it has the whole screen once the toolbar and
    // the pad under it reach from edge to edge, but for a cutout.
    private fun hasTheWholeScreen(activity: Activity): Boolean {
        val held = activity.findViewById<View>(R.id.overlayContentFrame).parent as View
        val insets = held.rootWindowInsets ?: return false
        val cutout = WindowInsetsCompat.toWindowInsetsCompat(insets, held).getInsets(WindowInsetsCompat.Type.displayCutout())
        val side = max(cutout.left, cutout.right)
        val edges = onScreen(activity.window.decorView)
        val whole = Rect(edges.left + side, edges.top + cutout.top, edges.right - side, edges.bottom - cutout.bottom)
        return onScreen(held) == whole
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

        // A display this size is under 500 dp wide, where a toolbar keeps fewer slots.
        const val NARROW_DISPLAY = "1250x600"
        val TOOLS = listOf(R.id.action_smaller, R.id.action_larger, R.id.action_toggle_hidden)
        const val STEP_MS = 16L
        const val SETTLE_MS = 200L

        // How long the screen stays still once another window's bars have come with it, and how long
        // a test gives it to.
        const val QUIET_MS = 500L
        const val QUIET_TIMEOUT_MS = 5_000L
    }
}
