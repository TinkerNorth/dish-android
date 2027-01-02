// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.view.InputDevice
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.screen.viewerStatus
import com.tinkernorth.dish.source.system.isTelevision
import com.tinkernorth.dish.ui.main.MainActivity
import com.tinkernorth.dish.ui.main.PlaySurfaceActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean

/**
 * End-to-end Google TV / Android TV critical-flow suite:
 * - Left-drawer -> right-pane D-pad focus traversal across Home, Connections, and Settings.
 * - Discovered Satellite pairing continuity inside TvPairingCardDialog without card jump or lost
 *   4-digit Path B code.
 * - D-96 TV Play surface: zero chrome at rest, Back summons overlay focused on Leave stream
 *   (never Close app), Back again dismisses overlay without stopping video, Telemetry toggle
 *   mounts HUD inside 48x27 dp safe area, Leave stream preserves running app, Close app escalates
 *   to Force close (`?force=true`) when the app stays running.
 */
@RunWith(AndroidJUnit4::class)
class TvCriticalFlowE2eTest : DirectPadDeviceTest() {
    @get:Rule
    val fullScreenNotice = FullScreenNoticeConfirmed()

    @Test
    fun tvDrawerFocusPairingContinuityAndPlayOverlayLeaveVsForceClose() {
        assumeTrue("runs on Google TV / Android TV devices only", context.isTelevision())
        assumeTrue("this TV emulator needs a hardware video decoder", hasHardwareVideoDecoderForTest(context))
        val satellite = FakeSatellite(operatorPin = "4321")
        val session = FakeScreenSession(satellite)
        val server = satellite.announce("Living Room PC")
        val id = satelliteConnectionIdFor(server)
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                verifyDrawerNavigationAndPairingContinuity(satellite, server.name, id)
                verifyTvPlayOverlayTelemetryLeaveAndForceClose(session, server.name, id)
            }
        } finally {
            session.close()
            satellite.close()
        }
    }

    private fun verifyDrawerNavigationAndPairingContinuity(
        satellite: FakeSatellite,
        pcName: String,
        id: String,
    ) {
        openTvConnectionsViaDrawer(pcName)
        clickUiLabelForTest(instrumentation, context, context.getString(R.string.pc_action_pair), allowTapFallback = false)
        assertTrue(
            "TvPairingCardDialog should show Path B 4-digit code beside Path A PIN picker",
            await {
                val pin = satellite.lastClientPin
                pin != null &&
                    pin.length == 4 &&
                    hasUiTextForTest(instrumentation, context, context.getString(R.string.pair_dialog_title)) &&
                    hasUiTextForTest(instrumentation, context, pin)
            },
        )
        satellite.approveClientPin()
        assertTrue(
            "TV session should reach Live with granted screen apps",
            await {
                AppSingletons.satellite
                    .get(id)
                    ?.state
                    ?.value == SatelliteSessionState.Live &&
                    AppSingletons.screenController.screens
                        .screenOf(id)
                        ?.state
                        ?.apps
                        ?.isNotEmpty() == true
            },
        )
        assertTrue(
            "TvPairingCardDialog should auto-dismiss once paired",
            await { !hasUiTextForTest(instrumentation, context, context.getString(R.string.pair_dialog_title)) },
        )
        returnToTvHomeViaDrawer()
    }

    private fun openTvConnectionsViaDrawer(pcName: String) {
        assertTrue(
            "TV Home should resume and draw empty Home content",
            await {
                resumedScreens().any { it is MainActivity } &&
                    hasUiTextForTest(instrumentation, context, context.getString(R.string.dish_nothing_to_play_yet))
            },
        )
        // 4-place TV drawer order (D-97): Home -> Controllers -> Connections -> Settings.
        shell("input keyevent KEYCODE_DPAD_LEFT")
        assertTrue(
            "TV drawer should expand to show Controllers and Connections",
            await {
                hasUiTextForTest(instrumentation, context, context.getString(R.string.nav_controllers)) &&
                    hasUiTextForTest(instrumentation, context, context.getString(R.string.nav_connections))
            },
        )
        shell("input keyevent KEYCODE_DPAD_DOWN")
        shell("input keyevent KEYCODE_DPAD_DOWN")
        shell("input keyevent KEYCODE_DPAD_CENTER")
        val connectionsReady =
            await {
                hasUiTextForTest(instrumentation, context, pcName) &&
                    hasFocusedNodeInsideTvContentForTest(instrumentation, context)
            }
        assertTrue(
            "Connections should open with D-pad focus inside right-hand content " +
                "(focused=${describeFocusedNodesForTest(instrumentation, context)}, " +
                "visible=${dumpVisibleText(context.packageName)})",
            connectionsReady,
        )
    }

    private fun returnToTvHomeViaDrawer() {
        val reclaimedFocus = await { hasFocusedNodeInsideTvContentForTest(instrumentation, context) }
        assertTrue(
            "Connections should reclaim D-pad focus after TvPairingCardDialog dismisses " +
                "(focused=${describeFocusedNodesForTest(instrumentation, context)})",
            reclaimedFocus,
        )
        shell("input keyevent KEYCODE_DPAD_LEFT")
        assertTrue(
            "TV drawer should re-expand to show Home",
            await { hasUiTextForTest(instrumentation, context, context.getString(R.string.nav_home)) },
        )
        shell("input keyevent KEYCODE_DPAD_UP")
        shell("input keyevent KEYCODE_DPAD_UP")
        shell("input keyevent KEYCODE_DPAD_CENTER")
        val homeReady =
            await {
                hasUiTextForTest(instrumentation, context, "Steam Big Picture") &&
                    hasFocusedNodeInsideTvContentForTest(instrumentation, context)
            }
        assertTrue(
            "Returning to TV Home should keep focus inside Home content " +
                "(focused=${describeFocusedNodesForTest(instrumentation, context)}, " +
                "visible=${dumpVisibleText(context.packageName)})",
            homeReady,
        )
    }

    private fun verifyTvPlayOverlayTelemetryLeaveAndForceClose(
        session: FakeScreenSession,
        pcName: String,
        id: String,
    ) {
        val play = openTvSteamPlaySurface(pcName, id)
        verifyZeroChromeAndBackFocusSafety(play, session)
        verifyTelemetryHudInsideTvSafeAreaAndLeave(play, session)

        val secondPlay = openTvSteamPlaySurface(pcName, id)
        verifyTvCloseAppAndForceCloseEscalation(secondPlay, session)
    }

    private fun openTvSteamPlaySurface(
        pcName: String,
        id: String,
    ): PlaySurfaceActivity {
        val steamLabel = context.getString(R.string.dish_play_s_on_s, "Steam Big Picture", pcName)
        clickUiLabelForTest(instrumentation, context, steamLabel, allowTapFallback = false)
        assertTrue("PlaySurfaceActivity should open", await { resumedScreens().any { it is PlaySurfaceActivity } })
        assertTrue(
            "TV surface should decode frames",
            await {
                (
                    AppSingletons.screenController
                        .viewerStatus(id)
                        ?.numbers
                        ?.framesShown ?: 0L
                ) > 0L
            },
        )
        return resumedScreens().filterIsInstance<PlaySurfaceActivity>().first()
    }

    private fun verifyZeroChromeAndBackFocusSafety(
        play: PlaySurfaceActivity,
        session: FakeScreenSession,
    ) {
        assertTrue(
            "TV play surface must have zero chrome at rest",
            await {
                !isPlayViewVisible(instrumentation, play, R.id.playCommandOverlay) &&
                    !isPlayViewVisible(instrumentation, play, R.id.playTelemetryHud) &&
                    !isPlayViewVisible(instrumentation, play, R.id.playSummonHandle)
            },
        )
        val writesBeforeBack = session.screenWrites.size
        dispatchKeyOnPlayActivity(instrumentation, play, KeyEvent.KEYCODE_BACK, InputDevice.SOURCE_DPAD)
        assertTrue(
            "Back at rest must summon overlay focused on Leave stream (never Close app)",
            await {
                isPlayViewVisible(instrumentation, play, R.id.playCommandOverlay) &&
                    isPlayViewFocused(instrumentation, play, R.id.btnPlayActionLeave)
            },
        )
        assertFalse("TV overlay must not show Controls", isPlayViewVisible(instrumentation, play, R.id.btnPlayActionControls))
        dispatchKeyOnPlayActivity(instrumentation, play, KeyEvent.KEYCODE_BACK, InputDevice.SOURCE_DPAD)
        assertTrue(
            "Back while open must dismiss overlay cleanly without leaving stream",
            await {
                !isPlayViewVisible(instrumentation, play, R.id.playCommandOverlay) &&
                    session.screenWrites.drop(writesBeforeBack).none { it.optString("video") == "none" }
            },
        )
    }

    private fun verifyTelemetryHudInsideTvSafeAreaAndLeave(
        play: PlaySurfaceActivity,
        session: FakeScreenSession,
    ) {
        dispatchKeyOnPlayActivity(instrumentation, play, KeyEvent.KEYCODE_MENU, InputDevice.SOURCE_DPAD)
        assertTrue(
            "Menu key should summon overlay focused on Leave stream",
            await { isPlayViewFocused(instrumentation, play, R.id.btnPlayActionLeave) },
        )
        // Leave stream -> Close app -> Move screen -> Telemetry
        dispatchKeyOnPlayActivity(instrumentation, play, KeyEvent.KEYCODE_DPAD_RIGHT, InputDevice.SOURCE_DPAD)
        assertTrue(
            "DPAD_RIGHT should move focus to Close app",
            await { isPlayViewFocused(instrumentation, play, R.id.btnPlayActionCloseApp) },
        )
        dispatchKeyOnPlayActivity(instrumentation, play, KeyEvent.KEYCODE_DPAD_RIGHT, InputDevice.SOURCE_DPAD)
        assertTrue(
            "DPAD_RIGHT should move focus to Move screen",
            await { isPlayViewFocused(instrumentation, play, R.id.btnPlayActionMoveScreen) },
        )
        dispatchKeyOnPlayActivity(instrumentation, play, KeyEvent.KEYCODE_DPAD_RIGHT, InputDevice.SOURCE_DPAD)
        assertTrue(
            "DPAD_RIGHT should move focus to Telemetry",
            await { isPlayViewFocused(instrumentation, play, R.id.btnPlayActionTelemetry) },
        )
        dispatchKeyOnPlayActivity(instrumentation, play, KeyEvent.KEYCODE_DPAD_CENTER, InputDevice.SOURCE_DPAD)
        assertTrue("Telemetry HUD should mount when toggled on", await { isPlayViewVisible(instrumentation, play, R.id.playTelemetryHud) })
        assertTrue("Telemetry HUD must sit inside the 48x27 dp TV safe area", isTelemetryHudInsideTvSafeArea(play))

        // Telemetry -> Move screen -> Close app -> Leave stream -> Select
        dispatchKeyOnPlayActivity(instrumentation, play, KeyEvent.KEYCODE_DPAD_LEFT, InputDevice.SOURCE_DPAD)
        dispatchKeyOnPlayActivity(instrumentation, play, KeyEvent.KEYCODE_DPAD_LEFT, InputDevice.SOURCE_DPAD)
        dispatchKeyOnPlayActivity(instrumentation, play, KeyEvent.KEYCODE_DPAD_LEFT, InputDevice.SOURCE_DPAD)
        assertTrue(
            "DPAD_LEFT should return focus to Leave stream",
            await { isPlayViewFocused(instrumentation, play, R.id.btnPlayActionLeave) },
        )
        val writesBeforeLeave = session.screenWrites.size
        dispatchKeyOnPlayActivity(instrumentation, play, KeyEvent.KEYCODE_DPAD_CENTER, InputDevice.SOURCE_DPAD)
        assertTrue(
            "Leave stream on TV should send video: none and close PlaySurfaceActivity",
            await {
                session.screenWrites.drop(writesBeforeLeave).any { it.optString("video") == "none" } &&
                    resumedScreens().none { it is PlaySurfaceActivity }
            },
        )
        assertEquals("Leave stream must keep Steam running on the PC", "steam", session.runningAppId)
    }

    private fun isTelemetryHudInsideTvSafeArea(play: PlaySurfaceActivity): Boolean {
        val ok = AtomicBoolean(false)
        instrumentation.runOnMainSync { ok.set(checkTvSafeAreaMarginsOnMain(play)) }
        return ok.get()
    }

    private fun checkTvSafeAreaMarginsOnMain(play: PlaySurfaceActivity): Boolean {
        val hud = play.findViewById<View>(R.id.playTelemetryHud)
        val lp = hud.layoutParams as? ViewGroup.MarginLayoutParams ?: return false
        val safeH = play.resources.getDimensionPixelSize(R.dimen.tv_safe_horizontal)
        val safeV = play.resources.getDimensionPixelSize(R.dimen.tv_safe_vertical)
        return lp.marginStart >= safeH && lp.topMargin >= safeV
    }

    private fun verifyTvCloseAppAndForceCloseEscalation(
        play: PlaySurfaceActivity,
        session: FakeScreenSession,
    ) {
        session.holdCloseUntilForce = true
        dispatchKeyOnPlayActivity(instrumentation, play, KeyEvent.KEYCODE_BACK, InputDevice.SOURCE_DPAD)
        assertTrue(
            "Overlay should open focused on Leave stream",
            await { isPlayViewFocused(instrumentation, play, R.id.btnPlayActionLeave) },
        )
        dispatchKeyOnPlayActivity(instrumentation, play, KeyEvent.KEYCODE_DPAD_RIGHT, InputDevice.SOURCE_DPAD)
        assertTrue("Focus should move to Close app", await { isPlayViewFocused(instrumentation, play, R.id.btnPlayActionCloseApp) })
        dispatchKeyOnPlayActivity(instrumentation, play, KeyEvent.KEYCODE_DPAD_CENTER, InputDevice.SOURCE_DPAD)
        assertTrue(
            "Close app confirmation dialog should appear on TV",
            await { hasUiTextForTest(instrumentation, context, context.getString(R.string.dish_close_s, "Steam Big Picture")) },
        )
        clickUiLabelForTest(instrumentation, context, context.getString(R.string.dish_close_app), allowTapFallback = false)
        assertTrue(
            "Graceful DELETE /api/screen/apps/steam should be sent",
            await { session.closeRequests.any { it.appId == "steam" && !it.force } },
        )
        assertTrue(
            "Still running banner with Force close should appear",
            await { isPlayViewVisible(instrumentation, play, R.id.btnPlayBannerForceClose) },
        )
        instrumentation.runOnMainSync { play.findViewById<View>(R.id.btnPlayBannerForceClose).performClick() }
        assertTrue(
            "Force close confirmation dialog should appear on TV",
            await { hasUiTextForTest(instrumentation, context, context.getString(R.string.dish_force_close_s, "Steam Big Picture")) },
        )
        clickUiLabelForTest(instrumentation, context, context.getString(R.string.dish_force_close), allowTapFallback = false)
        assertTrue(
            "Force close DELETE /api/screen/apps/steam?force=true should close app and PlaySurfaceActivity",
            await {
                session.closeRequests.any { it.appId == "steam" && it.force } &&
                    resumedScreens().none { it is PlaySurfaceActivity }
            },
        )
    }
}
