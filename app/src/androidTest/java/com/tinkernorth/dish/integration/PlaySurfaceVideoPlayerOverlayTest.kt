// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.view.View
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PLAY_OVERLAY_AUTO_HIDE_MS
import com.tinkernorth.dish.source.screen.viewerStatus
import com.tinkernorth.dish.source.system.isTelevision
import com.tinkernorth.dish.ui.main.MainActivity
import com.tinkernorth.dish.ui.main.PlaySurfaceActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * D-96 Video-Player Play Surface, Command Overlay, 2 Hz Telemetry HUD, and Leave stream vs
 * Close app + Force close end-to-end instrumented test (phone + tablet).
 */
@RunWith(AndroidJUnit4::class)
class PlaySurfaceVideoPlayerOverlayTest : DirectPadDeviceTest() {
    @get:Rule
    val fullScreenNotice = FullScreenNoticeConfirmed()

    @Test
    fun videoPlayerOverlayAutoHideTelemetryPersistenceTouchHandleLeaveAndForceClose() {
        assumeFalse("Google TV play overlay is verified in TvCriticalFlowE2eTest", context.isTelevision())
        assumeTrue("device requires a hardware video decoder", hasHardwareVideoDecoderForTest(context))
        val (satellite, session, id) = pairScreenSatelliteForTest(name = "Den PC")
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                val firstPlay = openSteamPlaySurface(id)
                verifyZeroChromeAtRest(firstPlay)
                verifyOverlaySummonAndAutoHide(firstPlay)
                verifyTelemetryHudToggleAndNonInteractivity(firstPlay)
                verifyTouchLayerSummonHandleAndBackSummon(firstPlay)
                verifyLeaveStreamKeepsAppRunning(firstPlay, session)

                val secondPlay = openSteamPlaySurface(id)
                assertTrue(
                    "Telemetry HUD preference must persist across reopening PlaySurfaceActivity",
                    await { isPlayViewVisible(instrumentation, secondPlay, R.id.playTelemetryHud) },
                )
                verifyCloseAppAndForceCloseEscalation(secondPlay, session)
            }
        } finally {
            session.close()
            satellite.close()
        }
    }

    private fun openSteamPlaySurface(id: String): PlaySurfaceActivity {
        val steamTileLabel = context.getString(R.string.dish_play_s_on_s, "Steam Big Picture", "Den PC")
        assertTrue(
            "Home should display Steam Big Picture play tile",
            await { hasUiTextForTest(instrumentation, context, steamTileLabel) },
        )
        clickUiLabelForTest(instrumentation, context, steamTileLabel)
        assertTrue(
            "PlaySurfaceActivity should open",
            await { resumedScreens().any { it is PlaySurfaceActivity } },
        )
        assertTrue(
            "Video frames should decode onto SurfaceView",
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

    private fun verifyZeroChromeAtRest(playActivity: PlaySurfaceActivity) {
        assertTrue(
            "Command overlay, banner, telemetry HUD, and handle must be hidden at rest",
            await {
                !isPlayViewVisible(instrumentation, playActivity, R.id.playCommandOverlay) &&
                    !isPlayViewVisible(instrumentation, playActivity, R.id.playStatusBanner) &&
                    !isPlayViewVisible(instrumentation, playActivity, R.id.playTelemetryHud) &&
                    !isPlayViewVisible(instrumentation, playActivity, R.id.playSummonHandle)
            },
        )
    }

    private fun verifyOverlaySummonAndAutoHide(playActivity: PlaySurfaceActivity) {
        instrumentation.runOnMainSync { playActivity.findViewById<View>(R.id.pictureFrame).performClick() }
        assertTrue(
            "Tapping picture should summon translucent Command Overlay with all D-96 actions",
            await {
                isPlayViewVisible(instrumentation, playActivity, R.id.playCommandOverlay) &&
                    isPlayViewVisible(instrumentation, playActivity, R.id.btnPlayActionResume) &&
                    isPlayViewVisible(instrumentation, playActivity, R.id.btnPlayActionLeave) &&
                    isPlayViewVisible(instrumentation, playActivity, R.id.btnPlayActionCloseApp) &&
                    isPlayViewVisible(instrumentation, playActivity, R.id.btnPlayActionTelemetry) &&
                    isPlayViewVisible(instrumentation, playActivity, R.id.btnPlayActionSound) &&
                    isPlayViewVisible(instrumentation, playActivity, R.id.btnPlayActionControls)
            },
        )
        assertTrue(
            "Command Overlay should auto-hide after ${PLAY_OVERLAY_AUTO_HIDE_MS} ms idle",
            await(timeoutMs = PLAY_OVERLAY_AUTO_HIDE_MS + 3_000L) {
                !isPlayViewVisible(instrumentation, playActivity, R.id.playCommandOverlay)
            },
        )
    }

    private fun verifyTelemetryHudToggleAndNonInteractivity(playActivity: PlaySurfaceActivity) {
        instrumentation.runOnMainSync { playActivity.findViewById<View>(R.id.pictureFrame).performClick() }
        assertTrue("Overlay should open", await { isPlayViewVisible(instrumentation, playActivity, R.id.playCommandOverlay) })
        instrumentation.runOnMainSync { playActivity.findViewById<View>(R.id.btnPlayActionTelemetry).performClick() }
        instrumentation.runOnMainSync { playActivity.findViewById<View>(R.id.btnPlayActionResume).performClick() }
        assertTrue(
            "Resume must dismiss overlay immediately",
            await { !isPlayViewVisible(instrumentation, playActivity, R.id.playCommandOverlay) },
        )
        assertTrue(
            "Telemetry HUD must stay visible after dismissing overlay",
            await { isPlayViewVisible(instrumentation, playActivity, R.id.playTelemetryHud) },
        )
        instrumentation.runOnMainSync { verifyTelemetryHudNonInteractiveOnMain(playActivity) }
        val hudText = readPlayTextView(instrumentation, playActivity, R.id.tvPlayTelemetryHud)
        assertTrue("Telemetry HUD should include resolution: $hudText", hudText.contains("320\u00D7240"))
        assertTrue("Telemetry HUD should include codec: $hudText", hudText.contains("H.264"))
        assertTrue("Telemetry HUD should include capture strategy: $hudText", hudText.contains("Virtual"))
    }

    private fun verifyTelemetryHudNonInteractiveOnMain(playActivity: PlaySurfaceActivity) {
        val hud = playActivity.findViewById<View>(R.id.playTelemetryHud)
        assertFalse("Telemetry HUD must not be clickable", hud.isClickable)
        assertFalse("Telemetry HUD must not be focusable", hud.isFocusable)
    }

    private fun verifyTouchLayerSummonHandleAndBackSummon(playActivity: PlaySurfaceActivity) {
        instrumentation.runOnMainSync { playActivity.findViewById<View>(R.id.pictureFrame).performClick() }
        assertTrue("Overlay should open", await { isPlayViewVisible(instrumentation, playActivity, R.id.playCommandOverlay) })
        instrumentation.runOnMainSync { playActivity.findViewById<View>(R.id.btnPlayActionControls).performClick() }
        clickUiLabelForTest(instrumentation, context, context.getString(R.string.play_mode_gamepad))
        assertTrue(
            "Gamepad layer should activate while legacy XML summon handle stays hidden under Compose Quick-Pill",
            await {
                isPlayViewVisible(instrumentation, playActivity, R.id.playGamepadLayer) &&
                    !isPlayViewVisible(instrumentation, playActivity, R.id.playSummonHandle)
            },
        )
        clickUiLabelForTest(instrumentation, context, context.getString(R.string.play_overlay_summon_handle))
        clickUiLabelForTest(instrumentation, context, context.getString(R.string.dish_more))
        assertTrue(
            "Quick-Pill More chip should open Command Overlay while touch pad is active",
            await { isPlayViewVisible(instrumentation, playActivity, R.id.playCommandOverlay) },
        )
        instrumentation.runOnMainSync { playActivity.onBackPressedDispatcher.onBackPressed() }
        assertTrue(
            "Back while overlay is open should dismiss overlay without closing stream",
            await {
                !isPlayViewVisible(instrumentation, playActivity, R.id.playCommandOverlay) &&
                    resumedScreens().any { it is PlaySurfaceActivity }
            },
        )
        instrumentation.runOnMainSync { playActivity.onBackPressedDispatcher.onBackPressed() }
        assertTrue(
            "Back at rest should summon overlay instead of killing stream silently",
            await { isPlayViewVisible(instrumentation, playActivity, R.id.playCommandOverlay) },
        )
    }

    private fun verifyLeaveStreamKeepsAppRunning(
        playActivity: PlaySurfaceActivity,
        session: FakeScreenSession,
    ) {
        val writesBeforeLeave = session.screenWrites.size
        instrumentation.runOnMainSync { playActivity.findViewById<View>(R.id.btnPlayActionLeave).performClick() }
        assertTrue(
            "Leave stream must send video: none",
            await { session.screenWrites.drop(writesBeforeLeave).any { it.optString("video") == "none" } },
        )
        assertTrue(
            "Leave stream must close PlaySurfaceActivity",
            await { resumedScreens().none { it is PlaySurfaceActivity } },
        )
        assertEquals("Leave stream must keep Steam running on the PC", "steam", session.runningAppId)
        assertTrue("Leave stream must not send DELETE /api/screen/apps", session.closeRequests.isEmpty())
    }

    private fun verifyCloseAppAndForceCloseEscalation(
        playActivity: PlaySurfaceActivity,
        session: FakeScreenSession,
    ) {
        session.holdCloseUntilForce = true
        instrumentation.runOnMainSync { playActivity.findViewById<View>(R.id.pictureFrame).performClick() }
        assertTrue("Overlay should open", await { isPlayViewVisible(instrumentation, playActivity, R.id.playCommandOverlay) })
        instrumentation.runOnMainSync { playActivity.findViewById<View>(R.id.btnPlayActionCloseApp).performClick() }
        assertTrue(
            "Close app confirmation dialog should appear with Cancel default",
            await {
                hasUiTextForTest(instrumentation, context, context.getString(R.string.dish_close_s, "Steam Big Picture")) &&
                    hasUiTextForTest(instrumentation, context, context.getString(R.string.dish_cancel))
            },
        )
        clickUiLabelForTest(instrumentation, context, context.getString(R.string.dish_close_app))
        assertTrue(
            "Confirming Close app should send graceful DELETE /api/screen/apps/steam",
            await { session.closeRequests.any { it.appId == "steam" && !it.force } },
        )
        val expectedStillRunning = context.getString(R.string.dish_s_is_still_running, "Steam Big Picture")
        assertTrue(
            "Hung app should escalate to persistent Still running banner with Force close",
            await {
                isPlayViewVisible(instrumentation, playActivity, R.id.playStatusBanner) &&
                    readPlayTextView(instrumentation, playActivity, R.id.tvPlayBannerText) == expectedStillRunning &&
                    isPlayViewVisible(instrumentation, playActivity, R.id.btnPlayBannerForceClose)
            },
        )
        instrumentation.runOnMainSync { playActivity.findViewById<View>(R.id.btnPlayBannerForceClose).performClick() }
        assertTrue(
            "Force close confirmation dialog should appear",
            await {
                hasUiTextForTest(instrumentation, context, context.getString(R.string.dish_force_close_s, "Steam Big Picture"))
            },
        )
        clickUiLabelForTest(instrumentation, context, context.getString(R.string.dish_force_close))
        assertTrue(
            "Confirming Force close should send DELETE /api/screen/apps/steam?force=true",
            await { session.closeRequests.any { it.appId == "steam" && it.force } },
        )
        assertTrue(
            "PlaySurfaceActivity should close once forced app exits",
            await { resumedScreens().none { it is PlaySurfaceActivity } },
        )
    }
}
