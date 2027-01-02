// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.LeaveBehavior
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.ui.diagnostics.DiagnosticsActivity
import com.tinkernorth.dish.ui.main.BaseInputOverlayActivity
import com.tinkernorth.dish.ui.main.MainActivity
import com.tinkernorth.dish.ui.main.MouseOverlayActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The dim on a device, read off the pixels Android composes. On an OLED panel a black pixel is
 * switched off, and a pixel lit with the same thing for hours wears and keeps its ghost: so the dim
 * lights nothing but its words, the system bars included, and its words never stay in one place.
 * The diagnostics screen holds the screen on with nothing streaming, so it dims on its own.
 */
@RunWith(AndroidJUnit4::class)
class LowPowerIntegrationTest : DirectPadDeviceTest() {
    @get:Rule val fullScreenNotice = FullScreenNoticeConfirmed()

    // The bars take a moment to slide away and the dim a frame to reach the panel, so the shots
    // start once the screen has gone dark, and then it has to stay dark while the words step on.
    @Test
    fun aDimmedScreenLightsNothingButItsWords() {
        ActivityScenario.launch(DiagnosticsActivity::class.java).use { scenario ->
            assertTrue("the screen should dim", scenario.dims())
            assertTrue("the dim should take the status bar away", await { !scenario.showsTheStatusBar() })

            val goesDark = await(DARK_TIMEOUT_MS) { scenario.litOutsideTheWords().isEmpty() }
            assertTrue("pixels lit outside the dim's words: ${described(scenario.litOutsideTheWords())}", goesDark)

            val later = (1..STEADY_SHOTS).map { scenario.litOutsideTheWordsAfter(STEADY_SHOT_MS) }
            assertTrue("pixels lit outside the dim's words later: ${later.map(::described)}", later.all { it.isEmpty() })
        }
    }

    @Test
    fun theWordsMoveAStepAtATimeAndTheWindowDrawsOnlyForTheSteps() {
        ActivityScenario.launch(DiagnosticsActivity::class.java).use { scenario ->
            assertTrue("the screen should dim", scenario.dims())
            assertTrue("the hints should go dark", await(HINTS_TIMEOUT_MS) { tapToWake !in scenario.words() })

            val watched = scenario.watch { (1..WATCHES).map { scenario.wordsOnScreenAfter(WATCH_MS) } }

            val moves = watched.seen.zipWithNext().count { (earlier, later) -> earlier != later }
            assertTrue("the words moved $moves times in ${WATCHES * WATCH_MS} ms", moves >= LEAST_MOVES)
            assertTrue("the window drew ${watched.draws} times for $moves moves", watched.draws <= moves + DRAWS_BESIDE_THE_STEPS)
            assertTrue("the window sent ${watched.frames} frames for $moves moves", watched.frames <= moves + DRAWS_BESIDE_THE_STEPS)
        }
    }

    @Test
    fun theDimTakesTheStatusBarAwayAndWakingGivesItBackAsItWas() {
        ActivityScenario.launch(DiagnosticsActivity::class.java).use { scenario ->
            assertTrue("the status bar should show before the dim", await { scenario.showsTheStatusBar() })
            val behaviour = scenario.barsBehaviour()
            assertTrue("the screen should dim", scenario.dims())
            assertTrue("the dim should take the status bar away", await { !scenario.showsTheStatusBar() })

            tapTheMiddleOf(scenario)

            assertTrue("a tap should wake the screen", await { !scenario.isDimmed() })
            assertTrue("waking should give the status bar back", await { scenario.showsTheStatusBar() })
            assertEquals("waking should give the bars back the way they come and go", behaviour, scenario.barsBehaviour())
        }
    }

    @Test
    fun theWordsKeepClearOfWhereTheBarsComeBackAndOfTheCutout() {
        ActivityScenario.launch(DiagnosticsActivity::class.java).use { scenario ->
            assertTrue("the screen should dim", scenario.dims())
            assertTrue("the dim should take the status bar away", await { !scenario.showsTheStatusBar() })
            instrumentation.waitForIdleSync()

            val clear = scenario.read(::clearOfTheBarsAndTheCutout)
            val reach = scenario.read(::reachOfTheWords)

            assertTrue("the words reach $reach, past $clear", clear.contains(reach))
        }
    }

    @Test
    fun theScreenBeneathNeitherDrawsNorMovesWhileDimmedAndComesBackAsItWas() {
        ActivityScenario.launch(DiagnosticsActivity::class.java).use { scenario ->
            assertTrue("the status bar should show before the dim", await { scenario.showsTheStatusBar() })
            instrumentation.waitForIdleSync()
            val before = scenario.screenBeneath()
            assertTrue("the screen should dim", scenario.dims())
            assertTrue("the dim should take the status bar away", await { !scenario.showsTheStatusBar() })

            val dimmed = scenario.screenBeneath()
            assertEquals("the screen beneath should not draw", View.INVISIBLE, dimmed.visibility)
            assertEquals("the screen beneath should stay where it was", before.place, dimmed.place)
            assertEquals("the screen beneath should keep its room for the bars", before.padding, dimmed.padding)

            tapTheMiddleOf(scenario)
            assertTrue("a tap should wake the screen", await { !scenario.isDimmed() })
            assertTrue("waking should give the status bar back", await { scenario.showsTheStatusBar() })

            assertEquals("the screen should come back as it was", before, scenario.screenBeneath())
        }
    }

    @Test
    fun wakingAnInputScreenLeavesItsBarsHidden() {
        val satellite = aDirectPadBoundToASatellite()
        val mouse =
            Intent(context, MouseOverlayActivity::class.java)
                .putExtra(BaseInputOverlayActivity.EXTRA_CONNECTION_ID, satelliteConnectionIdFor(satellite.server()))
                .putExtra(MouseOverlayActivity.EXTRA_SLOT_ID, DIRECT_SLOT)
        ActivityScenario.launch<MouseOverlayActivity>(mouse).use { scenario ->
            val plays = await(condition = ::padPlays)
            assertTrue("the pad should play while the mouse screen is in front: ${whatPlays()}", plays)
            assertTrue("the mouse screen should hide the status bar", await { !scenario.showsTheStatusBar() })
            assertTrue("the screen should dim", scenario.dims())

            tapTheMiddleOf(scenario)

            assertTrue("a tap should wake the screen", await { !scenario.isDimmed() })
            assertFalse("waking should leave the status bar hidden", await(BARS_SETTLE_MS) { scenario.showsTheStatusBar() })
        }
    }

    @Test
    fun theDimSaysWhatStreamsAndWhere() {
        aDirectPadBoundToASatellite()
        ActivityScenario.launch(DiagnosticsActivity::class.java).use { scenario ->
            assertTrue("the pad should play", await(condition = ::padPlays))
            assertTrue("the screen should dim", scenario.dims())

            val words = scenario.words()

            assertTrue("$words should say it streams", context.getString(R.string.tile_streaming) in words)
            assertTrue("$words should say how many and where", oneStreamingToTheHost() in words)
        }
    }

    @Test
    fun theHintsShowAtFirstAndThenGoDark() {
        ActivityScenario.launch(DiagnosticsActivity::class.java).use { scenario ->
            assertTrue("the screen should dim", scenario.dims())

            assertTrue("the dim should say how to wake it", tapToWake in scenario.words())
            assertTrue("the hint should go dark", await(HINTS_TIMEOUT_MS) { tapToWake !in scenario.words() })
        }
    }

    private fun settingsIntent(): Intent =
        Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .setData(Uri.parse("dish://settings"))

    // A Direct pad plays on once someone leaves Dish, by the pill's Background button or by going
    // elsewhere; left alone on screen, it is the dim that takes over, and it says why to leave it be.
    @Test
    fun aDirectPadLeftOnScreenDimsWithBackgroundChosenAndSaysItStreamsBestLeftDimmed() {
        choose(LeaveBehavior.BACKGROUND)
        aDirectPadBoundToASatellite()
        ActivityScenario.launch<MainActivity>(settingsIntent()).use { scenario ->
            val plays = await(condition = ::padPlays)
            assertTrue("the pad should play: ${whatPlays()}", plays)
            assertTrue("the screen should dim while the pad plays on screen", scenario.dims())

            val first = scenario.words()
            assertTrue("$first should say how to wake it", tapToWake in first)
            assertTrue("$first should say Dish streams best left dimmed", bestLeftDimmed in first)
            assertFalse("$first should not ask to keep Dish open", stayOpen in first)

            val hintsGoDark = await(HINTS_TIMEOUT_MS) { tapToWake !in scenario.words() }
            assertTrue("the hint should go dark", hintsGoDark)
            val later = scenario.words()
            assertTrue("$later should still say Dish streams best left dimmed", bestLeftDimmed in later)
            val lines = scenario.linesOfTheNote()
            assertTrue("the note should leave no word alone on its last line: $lines", lines.last().contains(' '))
        }
    }

    @Test
    fun theOnScreenPadKeepsTheDimAskingToKeepDishOpen() {
        theOnScreenPadBoundToASatellite()
        ActivityScenario.launch<MainActivity>(settingsIntent()).use { scenario ->
            val plays = await(condition = ::onScreenPadPlays)
            assertTrue("the on-screen pad should play: ${whatPlays()}", plays)
            assertTrue("the screen should dim", scenario.dims())

            val first = scenario.words()
            assertTrue("$first should ask to keep Dish open", stayOpen in first)
            assertFalse("$first should not offer the background", bestLeftDimmed in first)

            val hintsGoDark = await(HINTS_TIMEOUT_MS) { tapToWake !in scenario.words() }
            assertTrue("the hint should go dark", hintsGoDark)
            val later = scenario.words()
            assertTrue("$later should still ask to keep Dish open", stayOpen in later)
            val lines = scenario.linesOfTheNote()
            assertTrue("the note should leave no word alone on its last line: $lines", lines.last().contains(' '))
        }
    }

    private val tapToWake get() = context.getString(R.string.low_power_tap_to_wake)

    private val stayOpen get() = context.getString(R.string.low_power_dim_body)

    private val bestLeftDimmed get() = context.getString(R.string.low_power_dim_best_dimmed)

    private fun whatPlays(): String {
        val play = AppSingletons.play.state.value
        val waiting = "waiting for the window ${play.waitingForTheWindow}, for the link ${play.waitingForTheLink}"
        return "playing ${play.playing}, $waiting, the service ${AppSingletons.serviceLiveness.state.value}"
    }

    private fun oneStreamingToTheHost(): String {
        val host =
            AppSingletons.hub.connections.value
                .first()
                .label
        return context.resources.getQuantityString(R.plurals.streaming_notification_body, 1, 1, host)
    }

    // The window less where the bars show once swiped in, and less the cutout.
    private fun clearOfTheBarsAndTheCutout(activity: Activity): Rect {
        val decor = activity.window.decorView
        val insets = checkNotNull(ViewCompat.getRootWindowInsets(decor)) { "the window has no insets" }
        val bars = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars())
        val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
        return insetBy(onScreen(decor), Insets.max(bars, cutout))
    }

    // Everywhere the words can step to: the dim, less its padding.
    private fun reachOfTheWords(activity: Activity): Rect {
        val dim = activity.findViewById<View>(R.id.flLowPowerOverlay)
        val padding = Insets.of(dim.paddingLeft, dim.paddingTop, dim.paddingRight, dim.paddingBottom)
        return insetBy(onScreen(dim), padding)
    }

    private fun insetBy(
        rect: Rect,
        insets: Insets,
    ): Rect = Rect(rect.left + insets.left, rect.top + insets.top, rect.right - insets.right, rect.bottom - insets.bottom)

    private fun <A : Activity> ActivityScenario<A>.barsBehaviour(): Int =
        read { WindowCompat.getInsetsController(it.window, it.window.decorView).systemBarsBehavior }

    private fun <A : Activity> ActivityScenario<A>.wordsOnScreen(): Rect = read { onScreen(it.findViewById(R.id.llLowPowerBlock)) }

    private fun <A : Activity> ActivityScenario<A>.wordsOnScreenAfter(waitMs: Long): Rect {
        Thread.sleep(waitMs)
        return wordsOnScreen()
    }

    private fun <A : Activity> ActivityScenario<A>.words(): List<String> = read { wordsShownIn(it.findViewById(R.id.llLowPowerBlock)) }

    private fun <A : Activity> ActivityScenario<A>.linesOfTheNote(): List<String> =
        read { linesOf(it.findViewById(R.id.tvLowPowerDimBody)) }

    private fun linesOf(text: TextView): List<String> {
        val layout = text.layout
        return (0 until layout.lineCount).map { text.text.substring(layout.getLineStart(it), layout.getLineEnd(it)).trim() }
    }

    private fun wordsShownIn(view: View): List<String> =
        when {
            !view.isShown -> emptyList()
            view is TextView -> listOf(view.text.toString())
            view is ViewGroup -> (0 until view.childCount).flatMap { wordsShownIn(view.getChildAt(it)) }
            else -> emptyList()
        }

    // The screen's own root, the first thing the window's content holds.
    private fun <A : Activity> ActivityScenario<A>.screenBeneath(): ScreenBeneath = read(::screenBeneathIn)

    private fun screenBeneathIn(activity: Activity): ScreenBeneath {
        val root = activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
        val padding = Rect(root.paddingLeft, root.paddingTop, root.paddingRight, root.paddingBottom)
        return ScreenBeneath(onScreen(root), padding, root.visibility)
    }

    private data class ScreenBeneath(
        val place: Rect,
        val padding: Rect,
        val visibility: Int,
    )

    private fun wordsSpanning(
        before: Rect,
        after: Rect,
    ): Rect {
        val spanned = Rect(before)
        spanned.union(after)
        spanned.inset(-EDGE_SLACK_PX, -EDGE_SLACK_PX)
        return spanned
    }

    // Android hands a screenshot over as a hardware bitmap, which has no pixels to read until copied.
    private fun everyPixelOnScreen(): Bitmap {
        val shot = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "Android took no screenshot" }
        return shot.copy(Bitmap.Config.ARGB_8888, false)
    }

    // The words may step while the shot is taken, so they are looked for on both sides of it.
    // Waiting one compositor window after [before] ensures a step that ran on the UI thread just
    // before [before] has already landed in SurfaceFlinger when the screenshot is captured.
    private fun <A : Activity> ActivityScenario<A>.litOutsideTheWords(): List<String> {
        val before = wordsOnScreen()
        Thread.sleep(FRAME_FLUSH_MS)
        val shot = everyPixelOnScreen()
        val after = wordsOnScreen()
        return litPixelsOutside(shot, wordsSpanning(before, after))
    }

    private fun <A : Activity> ActivityScenario<A>.litOutsideTheWordsAfter(waitMs: Long): List<String> {
        Thread.sleep(waitMs)
        return litOutsideTheWords()
    }

    private fun described(lit: List<String>): String = "${lit.size}, the first at ${lit.firstOrNull()}"

    private fun litPixelsOutside(
        shot: Bitmap,
        words: Rect,
    ): List<String> {
        val pixels = IntArray(shot.width * shot.height)
        shot.getPixels(pixels, 0, shot.width, 0, 0, shot.width, shot.height)
        return pixels.indices
            .asSequence()
            .filterNot { words.contains(it % shot.width, it / shot.width) }
            .filter { isLit(pixels[it]) }
            .map { "(${it % shot.width}, ${it / shot.width}) #${Integer.toHexString(pixels[it])}" }
            .toList()
    }

    private fun isLit(pixel: Int): Boolean = pixel and RGB != 0

    private companion object {
        const val HINTS_TIMEOUT_MS = 20_000L
        const val BARS_SETTLE_MS = 2_000L
        const val DARK_TIMEOUT_MS = 5_000L

        // Three shots a second apart span a step of the words, which comes every two seconds.
        const val STEADY_SHOTS = 3
        const val STEADY_SHOT_MS = 1_000L
        const val WATCHES = 10
        const val WATCH_MS = 1_000L
        const val LEAST_MOVES = 3
        const val DRAWS_BESIDE_THE_STEPS = 3
        const val EDGE_SLACK_PX = 2
        const val FRAME_FLUSH_MS = 50L
        const val RGB = 0x00FFFFFF
    }
}
