// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.SurfaceView
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ServiceLife
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.notification.SOUND_NOTIFICATION_ID
import com.tinkernorth.dish.source.notification.STREAMING_NOTIFICATION_ID
import com.tinkernorth.dish.source.screen.ViewerDeviceSource
import com.tinkernorth.dish.source.screen.viewerStatus
import com.tinkernorth.dish.source.system.isTelevision
import com.tinkernorth.dish.ui.common.openExternalLink
import com.tinkernorth.dish.ui.main.MainActivity
import com.tinkernorth.dish.ui.main.PlaySurfaceActivity
import com.tinkernorth.dish.ui.setup.SetupInputActivity
import com.tinkernorth.dish.ui.web.WebAddressActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * End-to-end Google TV / Android TV / Fire TV instrumented tests (D-97 / D-108):
 * - First launch skips Setup and lands on empty Home (`A0`); drawer exposes all 4 places
 *   (`Home`, `Controllers`, `Connections`, `Settings`).
 * - External links open the in-app QR and web address screen without launching a browser.
 * - Home Play lane launches `PlaySurfaceActivity` on black with live H.264 decode, forwards
 *   gamepad buttons natively (without closing the surface or showing the retired phone-only note),
 *   opens a focusable TV pill menu without Controls, closes menu on Back, and stops picture on
 *   confirming Leave stream.
 * - Leaving Dish on TV stops both picture and sound and never starts background sound or
 *   posts streaming/sound notifications.
 */
@RunWith(AndroidJUnit4::class)
class TvPlayAndNavigationIntegrationTest : DirectPadDeviceTest() {
    @get:Rule
    val fullScreenNotice = FullScreenNoticeConfirmed()

    private fun notifications(): NotificationManager = context.getSystemService(NotificationManager::class.java)

    private fun activeNotification(id: Int): Notification? = notifications().activeNotifications.firstOrNull { it.id == id }?.notification

    private fun hasHardwareVideoDecoder(): Boolean {
        val device = ViewerDeviceSource(context)
        return device.decoders(device.panel()).isNotEmpty()
    }

    private fun pairScreenSatellite(): Triple<FakeSatellite, FakeScreenSession, String> {
        val satellite = FakeSatellite()
        val session = FakeScreenSession(satellite)
        val server = satellite.server(name = "Den PC")
        val id = satelliteConnectionIdFor(server)
        AppSingletons.satellite.pairWithPin(server, "1234")
        assertTrue(
            "session should reach Live",
            await {
                AppSingletons.satellite
                    .get(id)
                    ?.state
                    ?.value == SatelliteSessionState.Live
            },
        )
        assertTrue(
            "screen grant and apps should load",
            await {
                val screen = AppSingletons.screenController.screens.screenOf(id)
                screen?.grant?.granted == true && screen.state?.apps?.isNotEmpty() == true
            },
        )
        return Triple(satellite, session, id)
    }

    @Test
    fun firstLaunchSkipsSetupLandsOnEmptyHomeAndDrawerHasFourPlaces() {
        assumeTrue("runs on Google TV / Android TV devices only", context.isTelevision())
        val prefs = context.getSharedPreferences("user_preferences", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("onboarding_welcome_completed", false).commit()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                assertTrue(
                    "TV first launch should stay on MainActivity and show empty Home",
                    await {
                        resumedScreens().any { it is MainActivity } &&
                            resumedScreens().none { it is SetupInputActivity } &&
                            hasUiText(context.getString(R.string.dish_nothing_to_play_yet)) &&
                            hasUiText(context.getString(R.string.dish_add_a_connection))
                    },
                )
                openTvSettingsViaDrawer()
                assertTrue(
                    "Settings on TV should show This TV",
                    await { hasUiText(context.getString(R.string.dish_this_tv), ignoreCase = true) },
                )
                assertFalse("Leaving Dish must be omitted on TV", hasUiText(context.getString(R.string.settings_leave_title)))
                assertTrue(
                    "entering Settings on TV must move D-pad focus into Settings content " +
                        "(focused=${describeFocusedNodesForTest(instrumentation, context)})",
                    await { hasFocusedNodeInsideContent() },
                )
                assertTvSettingsShowsForwardedFeaturesWithoutLeavingDish()
                openTvDrawerFromContent()
                shell("input keyevent KEYCODE_DPAD_UP")
                shell("input keyevent KEYCODE_DPAD_CENTER")
                val connectionsFocused =
                    await {
                        hasUiText(context.getString(R.string.dish_custom_connection)) &&
                            hasFocusedNodeInsideContent()
                    }
                assertTrue(
                    "entering Connections on TV must move D-pad focus into Connections content " +
                        "(focused=${describeFocusedNodesForTest(instrumentation, context)}, " +
                        "visible=${dumpVisibleText(context.packageName)})",
                    connectionsFocused,
                )
                shell("input keyevent KEYCODE_DPAD_RIGHT")
                assertTrue(
                    "DPAD_RIGHT on TV Connections must navigate across header actions " +
                        "(focused=${describeFocusedNodesForTest(instrumentation, context)})",
                    await { hasFocusedNodeInsideContent() },
                )
            }
        } finally {
            prefs.edit().putBoolean("onboarding_welcome_completed", true).commit()
        }
    }

    private fun assertTvSettingsShowsForwardedFeaturesWithoutLeavingDish() {
        val forwardedLabel = context.getString(R.string.settings_section_forwarded_features)
        val leaveLabel = context.getString(R.string.settings_leave_title)
        // DishEyebrow renders section headings in locale uppercase (e.g. "FORWARDED FEATURES").
        var foundForwarded = hasUiText(forwardedLabel, ignoreCase = true)
        var steps = 0
        while (!foundForwarded && steps < MAX_TV_SETTINGS_SCROLL_STEPS) {
            shell("input keyevent KEYCODE_DPAD_DOWN")
            assertTrue(
                "DPAD_DOWN step ${steps + 1} on TV Settings must keep focus inside Settings content",
                await { hasFocusedNodeInsideContent() },
            )
            assertFalse("Leaving Dish must remain omitted on TV while scrolling Settings", hasUiText(leaveLabel))
            foundForwarded = hasUiText(forwardedLabel, ignoreCase = true)
            steps += 1
        }
        val visible = if (foundForwarded) "" else dumpVisibleText(context.packageName)
        assertTrue(
            "Forwarded features must be shown on TV (D-97) after scrolling Settings (steps=$steps, visible=$visible)",
            foundForwarded,
        )
    }

    private fun openTvDrawerFromContent() {
        val connectionsLabel = context.getString(R.string.nav_connections)
        val controllersLabel = context.getString(R.string.nav_controllers)
        var steps = 0
        while (steps < MAX_TV_DRAWER_OPEN_LEFT_STEPS) {
            shell("input keyevent KEYCODE_DPAD_LEFT")
            if (hasUiText(controllersLabel) && hasUiText(connectionsLabel)) return
            steps += 1
        }
        assertTrue(
            "DPAD_LEFT from TV content should expand drawer showing Controllers and Connections",
            await { hasUiText(controllersLabel) && hasUiText(connectionsLabel) },
        )
    }

    @Test
    fun externalLinksOpenInAppQrWebAddressScreenWithoutBrowser() {
        assumeTrue("runs on Google TV / Android TV devices only", context.isTelevision())
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertTrue("MainActivity should resume", await { resumedScreens().any { it is MainActivity } })
            val privacyUrl = context.getString(R.string.url_privacy_policy)
            scenario.onActivity { activity ->
                activity.openExternalLink(
                    url = privacyUrl,
                    notifications = activity.eventDeps.notifications,
                    title = activity.getString(R.string.menu_privacy_policy),
                )
            }
            assertTrue(
                "WebAddressActivity should open in-app instead of launching a browser",
                await { resumedScreens().any { it is WebAddressActivity } },
            )
            assertTrue(
                "WebAddressActivity should render QR code and scheme-stripped address",
                await {
                    hasUiText(context.getString(R.string.dish_qr_code_of_the_address)) &&
                        hasUiText("dish.tinkernorth.com")
                },
            )
        }
    }

    @Test
    fun tvPlaySurfaceDecodesPictureForwardsGamepadOpensFocusableMenuAndStopsBothOnBack() {
        assumeTrue("runs on Google TV / Android TV devices only", context.isTelevision())
        assumeTrue("this TV emulator needs a hardware video decoder", hasHardwareVideoDecoder())
        val (satellite, session, id) = pairScreenSatellite()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                assertTvHomeLaneShown()
                openSteamPlaySurfaceOnTv(id)
                val playActivity = resumedScreens().filterIsInstance<PlaySurfaceActivity>().first()
                assertTvPlaySurfaceChrome(playActivity)
                verifyGamepadDoesNotCloseSurfaceOrShowRetiredNotice(playActivity)
                verifyTvPillMenuAndBackRouting(playActivity, session)
            }
        } finally {
            session.close()
            satellite.close()
        }
    }

    @Test
    fun tvLeavingDishStopsPictureAndNeverStartsBackgroundSoundOrNotifications() {
        assumeTrue("runs on Google TV / Android TV devices only", context.isTelevision())
        assumeTrue("this TV emulator needs a hardware video decoder", hasHardwareVideoDecoder())
        val (satellite, session, id) = pairScreenSatellite()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                assertTvHomeLaneShown()
                openSteamPlaySurfaceOnTv(id)
                goHome()
                assertTrue(
                    "leaving Dish on TV should stop picture with video: none",
                    await { session.screenWrites.any { it.optString("video") == "none" } },
                )
                assertTrue(
                    "PlaySurfaceActivity should close on leaving Dish",
                    await { resumedScreens().none { it is PlaySurfaceActivity } },
                )
                assertNull("TV must never post sound notification", activeNotification(SOUND_NOTIFICATION_ID))
                assertNull("TV must never post controller streaming notification", activeNotification(STREAMING_NOTIFICATION_ID))
                assertNotEquals(ServiceLife.LIVE, AppSingletons.serviceLiveness.state.value)
            }
            runBlocking { AppSingletons.screenController.takeTheSoundHere(id) }
            Thread.sleep(500)
            assertNull("TV must never start sound notification even on direct sound write", activeNotification(SOUND_NOTIFICATION_ID))
            assertNotEquals(ServiceLife.LIVE, AppSingletons.serviceLiveness.state.value)
        } finally {
            session.close()
            satellite.close()
        }
    }

    private fun openTvSettingsViaDrawer() {
        shell("input keyevent KEYCODE_DPAD_LEFT")
        assertTrue(
            "drawer should show Controllers, Connections, and Settings",
            await {
                hasUiText(context.getString(R.string.nav_controllers)) &&
                    hasUiText(context.getString(R.string.nav_connections)) &&
                    hasUiText(context.getString(R.string.nav_settings))
            },
        )
        // 4-place TV drawer order (D-97): Home -> Controllers -> Connections -> Settings.
        shell("input keyevent KEYCODE_DPAD_DOWN")
        shell("input keyevent KEYCODE_DPAD_DOWN")
        shell("input keyevent KEYCODE_DPAD_DOWN")
        shell("input keyevent KEYCODE_DPAD_CENTER")
    }

    private fun assertTvHomeLaneShown() {
        assertTrue(
            "TV Home should display Den PC lane and Steam tile",
            await {
                hasUiText("Den PC") &&
                    hasUiText("Steam Big Picture")
            },
        )
        assertFalse("TV Home must not show Sound here button", hasUiText(context.getString(R.string.dish_sound_here)))
    }

    private fun openSteamPlaySurfaceOnTv(id: String) {
        val steamLabel = context.getString(R.string.dish_play_s_on_s, "Steam Big Picture", "Den PC")
        clickUiLabel(steamLabel)
        assertTrue(
            "PlaySurfaceActivity should open on top",
            await { resumedScreens().any { it is PlaySurfaceActivity } },
        )
        assertTrue(
            "TV play surface should decode frames onto SurfaceView",
            await {
                (
                    AppSingletons.screenController
                        .viewerStatus(id)
                        ?.numbers
                        ?.framesShown ?: 0L
                ) > 0L
            },
        )
    }

    private fun assertTvPlaySurfaceChrome(playActivity: PlaySurfaceActivity) {
        instrumentation.runOnMainSync { verifyTvPlaySurfaceChromeOnMain(playActivity) }
    }

    private fun verifyTvPlaySurfaceChromeOnMain(playActivity: PlaySurfaceActivity) {
        assertEquals(View.VISIBLE, playActivity.findViewById<SurfaceView>(R.id.pictureSurfaceView).visibility)
        assertEquals(View.GONE, playActivity.findViewById<View>(R.id.playCommandOverlay).visibility)
        assertEquals(View.GONE, playActivity.findViewById<View>(R.id.playTelemetryHud).visibility)
        assertEquals(View.GONE, playActivity.findViewById<View>(R.id.playSummonHandle).visibility)
        assertEquals(View.GONE, playActivity.findViewById<View>(R.id.playGamepadLayer).visibility)
        assertEquals(View.GONE, playActivity.findViewById<View>(R.id.playTouchpadLayer).visibility)
        assertEquals(View.GONE, playActivity.findViewById<View>(R.id.playMouseLayer).visibility)
    }

    private fun verifyGamepadDoesNotCloseSurfaceOrShowRetiredNotice(playActivity: PlaySurfaceActivity) {
        dispatchKeyOnMain(playActivity, KeyEvent.KEYCODE_BUTTON_B, InputDevice.SOURCE_GAMEPAD)
        assertTrue("KEYCODE_BUTTON_B must not close PlaySurfaceActivity", resumedScreens().any { it is PlaySurfaceActivity })
        assertFalse(
            "D-97 TV PlaySurface must not show retired phone-only controller banner",
            bannerMessageText(playActivity) == context.getString(R.string.dish_controllers_connect_through_dish_on_your_phone),
        )
    }

    private fun verifyTvPillMenuAndBackRouting(
        playActivity: PlaySurfaceActivity,
        session: FakeScreenSession,
    ) {
        val writesBeforeBackSummon = session.screenWrites.size
        dispatchKeyOnMain(playActivity, KeyEvent.KEYCODE_BACK, InputDevice.SOURCE_DPAD)
        assertTrue(
            "Back at rest should summon the D-96 Command Overlay",
            await { isViewVisibleOnMain(playActivity, R.id.playCommandOverlay) },
        )
        assertTrue(
            "TV overlay initial focus must land safely on Leave stream",
            await { isViewFocusedOnMain(playActivity, R.id.btnPlayActionLeave) },
        )
        assertTrue(
            "Leave stream action should be visible and focusable",
            isViewVisibleAndFocusableOnMain(playActivity, R.id.btnPlayActionLeave),
        )
        assertFalse("TV overlay must omit Controls", isViewVisibleOnMain(playActivity, R.id.btnPlayActionControls))
        assertFalse(
            "Back summoning overlay must not stop the picture",
            session.screenWrites.drop(writesBeforeBackSummon).any { it.optString("video") == "none" },
        )

        dispatchKeyOnMain(playActivity, KeyEvent.KEYCODE_BACK, InputDevice.SOURCE_DPAD)
        assertTrue(
            "Back while overlay is open should dismiss back to clean video",
            await { !isViewVisibleOnMain(playActivity, R.id.playCommandOverlay) },
        )
        assertTrue("dismissing overlay must keep PlaySurfaceActivity open", resumedScreens().any { it is PlaySurfaceActivity })
        assertFalse(
            "dismissing overlay must not stop picture",
            session.screenWrites.drop(writesBeforeBackSummon).any { it.optString("video") == "none" },
        )

        dispatchKeyOnMain(playActivity, KeyEvent.KEYCODE_DPAD_CENTER, InputDevice.SOURCE_DPAD)
        assertTrue(
            "DPAD_CENTER at rest should summon the D-96 Command Overlay",
            await {
                isViewVisibleOnMain(playActivity, R.id.playCommandOverlay) &&
                    isViewFocusedOnMain(playActivity, R.id.btnPlayActionLeave)
            },
        )
        dispatchKeyOnMain(playActivity, KeyEvent.KEYCODE_DPAD_CENTER, InputDevice.SOURCE_DPAD)
        assertTrue(
            "Confirming Leave stream must stop picture with video: none",
            await { session.screenWrites.any { it.optString("video") == "none" } },
        )
        assertTrue(
            "Confirming Leave stream must close PlaySurfaceActivity",
            await { resumedScreens().none { it is PlaySurfaceActivity } },
        )
    }

    private fun dispatchKeyOnMain(
        activity: PlaySurfaceActivity,
        keyCode: Int,
        source: Int,
    ) {
        instrumentation.runOnMainSync { dispatchKeyPairOnMain(activity, keyCode, source) }
    }

    private fun dispatchKeyPairOnMain(
        activity: PlaySurfaceActivity,
        keyCode: Int,
        source: Int,
    ) {
        val now = SystemClock.uptimeMillis()
        val down = KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0, -1, 0, 0, source)
        val up = KeyEvent(now, now + 10, KeyEvent.ACTION_UP, keyCode, 0, 0, -1, 0, 0, source)
        activity.dispatchKeyEvent(down)
        activity.dispatchKeyEvent(up)
    }

    private fun bannerMessageText(playActivity: PlaySurfaceActivity): String {
        val out = AtomicReference("")
        instrumentation.runOnMainSync { out.set(readBannerTextOnMain(playActivity)) }
        return out.get()
    }

    private fun readBannerTextOnMain(playActivity: PlaySurfaceActivity): String {
        val view = playActivity.findViewById<TextView>(R.id.tvPlayBannerText)
        return if (view.visibility == View.VISIBLE) view.text?.toString().orEmpty() else ""
    }

    private fun isViewFocusedOnMain(
        playActivity: PlaySurfaceActivity,
        viewId: Int,
    ): Boolean {
        val focused = AtomicBoolean(false)
        instrumentation.runOnMainSync { focused.set(playActivity.findViewById<View>(viewId).isFocused) }
        return focused.get()
    }

    private fun isViewVisibleOnMain(
        playActivity: PlaySurfaceActivity,
        viewId: Int,
    ): Boolean {
        val visible = AtomicBoolean(false)
        instrumentation.runOnMainSync { visible.set(playActivity.findViewById<View>(viewId).visibility == View.VISIBLE) }
        return visible.get()
    }

    private fun isViewVisibleAndFocusableOnMain(
        playActivity: PlaySurfaceActivity,
        viewId: Int,
    ): Boolean {
        val ok = AtomicBoolean(false)
        instrumentation.runOnMainSync { ok.set(checkVisibleFocusableOnMain(playActivity, viewId)) }
        return ok.get()
    }

    private fun checkVisibleFocusableOnMain(
        playActivity: PlaySurfaceActivity,
        viewId: Int,
    ): Boolean {
        val view = playActivity.findViewById<View>(viewId)
        return view.visibility == View.VISIBLE && view.isFocusable
    }

    private fun hasUiText(
        text: String,
        ignoreCase: Boolean = false,
    ): Boolean = appWindowRoots().any { root -> hasVisibleText(root, text, ignoreCase = ignoreCase) }

    private fun hasFocusedNodeInsideContent(): Boolean = hasFocusedNodeInsideTvContentForTest(instrumentation, context)

    private fun clickUiLabel(label: String) {
        assertTrue(
            "expected clickable label '$label' (visible=${dumpVisibleText(context.packageName)})",
            await { tryClickLabel(label) },
        )
    }

    private fun tryClickLabel(label: String): Boolean {
        for (root in appWindowRoots()) {
            val button = findClickableButton(root, label)
            if (button != null && button.isEnabled && button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            val textNode = findVisibleNodeWithExactText(root, label) ?: continue
            val clickable = nearestClickableAncestor(textNode)
            if (clickable != null && clickable.isEnabled && clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
        }
        return false
    }

    private fun nearestClickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = node
        while (cur != null) {
            if (cur.isClickable) return cur
            cur = cur.parent
        }
        return null
    }

    private fun appWindowRoots(): List<AccessibilityNodeInfo> {
        val uiAutomation = instrumentation.uiAutomation
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            uiAutomation.clearCache()
        } else {
            uiAutomation.serviceInfo?.let { uiAutomation.serviceInfo = it }
        }
        val allowedPackages = setOf(context.packageName, "android")
        val active = uiAutomation.rootInActiveWindow?.takeIf { it.packageName?.toString() in allowedPackages }
        val fromWindows =
            uiAutomation.windows
                .sortedByDescending { it.layer }
                .mapNotNull { it.root }
                .filter { it.packageName?.toString() in allowedPackages }
        return listOfNotNull(active) + fromWindows
    }

    private companion object {
        const val MAX_TV_SETTINGS_SCROLL_STEPS = 16
        const val MAX_TV_DRAWER_OPEN_LEFT_STEPS = 6
    }
}
