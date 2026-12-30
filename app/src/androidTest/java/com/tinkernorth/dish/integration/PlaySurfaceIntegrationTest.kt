// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.integration

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.media.session.MediaController
import android.media.session.MediaSession
import android.os.Build
import android.view.Surface
import android.view.SurfaceView
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.os.BundleCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ServiceLife
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.LeaveBehavior
import com.tinkernorth.dish.runtime.StreamingService
import com.tinkernorth.dish.source.connection.SatelliteSessionState
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.notification.SOUND_NOTIFICATION_ID
import com.tinkernorth.dish.source.notification.STREAMING_NOTIFICATION_ID
import com.tinkernorth.dish.source.notification.dishAsItWasLeft
import com.tinkernorth.dish.source.screen.ViewerDeviceSource
import com.tinkernorth.dish.source.screen.refresh
import com.tinkernorth.dish.source.screen.viewerStatus
import com.tinkernorth.dish.source.system.DishPresence
import com.tinkernorth.dish.source.system.isTelevision
import com.tinkernorth.dish.ui.main.MainActivity
import com.tinkernorth.dish.ui.main.PlaySurfaceActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicReference

/**
 * End-to-end instrumented tests for Phase 2 Round B (D-91):
 * - Home Play card tile tap -> PlaySurfaceActivity opens -> live H.264 picture on SurfaceView
 *   -> live touch-layer switching without recreating SurfaceView -> server ending closes surface
 *   cleanly and shows the ending on the card.
 * - Leaving rules: leaving Dish stops the picture with `video: "none"` and closes the surface.
 * - Background PC sound taken alone: separate `SOUND_NOTIFICATION_ID` (`Dish · Playing sound` /
 *   `Sound from <PC>`, public version omits PC name), zero controller notification when 0
 *   controllers are active, plays on despite `LeaveBehavior.PAUSE`, Pause writes `audio: "none"`,
 *   Play writes `audio: "self"`, and coexists independently alongside a streaming controller.
 */
@RunWith(AndroidJUnit4::class)
class PlaySurfaceIntegrationTest : DirectPadDeviceTest() {
    @get:Rule
    val fullScreenNotice = FullScreenNoticeConfirmed()

    private fun notifications(): NotificationManager = context.getSystemService(NotificationManager::class.java)

    private fun activeNotification(id: Int): Notification? = notifications().activeNotifications.firstOrNull { it.id == id }?.notification

    // The service's own and the one Dish posts itself are two to Android, under one id.
    private fun assertOneSoundNotification() {
        val settled = await { notifications().activeNotifications.count { it.id == SOUND_NOTIFICATION_ID } == 1 }
        val keys = notifications().activeNotifications.map { it.key }
        assertTrue("the sound should have one notification, of $keys", settled)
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

    private fun hasHardwareVideoDecoder(): Boolean {
        val device = ViewerDeviceSource(context)
        return device.decoders(device.panel()).isNotEmpty()
    }

    @Test
    fun tileTapOpensPlaySurfaceDecodesPictureSwitchesLayersAndEndingReturnsToHomeCard() {
        assumeFalse("Google TV play surface is verified in TvPlayAndNavigationIntegrationTest", context.isTelevision())
        assumeTrue("this device has no hardware video decoder for picture streaming", hasHardwareVideoDecoder())
        val (satellite, session, id) = pairScreenSatellite()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                openSteamPlaySurface(id)
                val playActivity = resumedScreens().filterIsInstance<PlaySurfaceActivity>().first()
                val surfaceBefore = assertPlaySurfaceChromeAndCaptureSurface(playActivity)
                verifyLiveLayerSwitchingPreservesSurface(playActivity, surfaceBefore)

                session.endPictureWithAppExited()
                runBlocking { AppSingletons.screenController.refresh(id) }

                assertTrue(
                    "PlaySurfaceActivity should close on terminal ending",
                    await { resumedScreens().none { it is PlaySurfaceActivity } },
                )
                assertTrue(
                    "Home Play card should show App closed after returning",
                    await { hasUiText(context.getString(R.string.dish_app_closed)) },
                )
            }
        } finally {
            session.close()
            satellite.close()
        }
    }

    @Test
    fun leavingPlaySurfaceStopsPictureWithVideoNone() {
        assumeFalse("Google TV play surface is verified in TvPlayAndNavigationIntegrationTest", context.isTelevision())
        assumeTrue("this device has no hardware video decoder for picture streaming", hasHardwareVideoDecoder())
        val (satellite, session, id) = pairScreenSatellite()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                openSteamPlaySurface(id)
                goHome()
                assertTrue(
                    "leaving Dish should stop the picture with video: none",
                    await { session.screenWrites.any { it.optString("video") == "none" } },
                )
                assertTrue(
                    "PlaySurfaceActivity should close on leaving Dish",
                    await { resumedScreens().none { it is PlaySurfaceActivity } },
                )
            }
        } finally {
            session.close()
            satellite.close()
        }
    }

    @Test
    fun tileTapWithoutHardwareDecoderShowsCouldntShowInsteadOfOpeningSurface() {
        assumeFalse("Google TV play surface is verified in TvPlayAndNavigationIntegrationTest", context.isTelevision())
        assumeFalse("this device has a hardware video decoder", hasHardwareVideoDecoder())
        val (satellite, session, _) = pairScreenSatellite()
        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                val steamTileLabel = context.getString(R.string.dish_play_s_on_s, "Steam Big Picture", "Den PC")
                assertTrue(
                    "Home should show Play card for Den PC",
                    await { hasUiText("Den PC") && hasUiText(steamTileLabel) },
                )
                clickUiLabel(steamTileLabel)
                assertTrue(
                    "Home Play card should show Couldn't show the screen when no hardware decoder is available",
                    await { hasUiText(context.getString(R.string.dish_couldn_t_show_the_screen)) },
                )
                assertTrue("no screen write should be sent without a hardware decoder", session.screenWrites.isEmpty())
                assertTrue(
                    "PlaySurfaceActivity must not open without a hardware decoder",
                    resumedScreens().none { it is PlaySurfaceActivity },
                )
            }
        } finally {
            session.close()
            satellite.close()
        }
    }

    @Test
    fun soundTakenAlonePostsSeparateNotificationIgnoresLeavePauseAndCoexistsWithControllers() {
        assumeFalse("Google TV never runs background sound notifications", context.isTelevision())
        val (satellite, session, id) = pairScreenSatellite()
        try {
            choose(LeaveBehavior.PAUSE)
            ActivityScenario.launch(MainActivity::class.java).use {
                verifySoundAloneAndLeavePause(id)
                verifyPauseResumeAndControllerCoexistence(session, id)
            }
        } finally {
            session.close()
            satellite.close()
        }
    }

    private fun openSteamPlaySurface(id: String) {
        val steamTileLabel = context.getString(R.string.dish_play_s_on_s, "Steam Big Picture", "Den PC")
        assertTrue(
            "Home should show Play card for Den PC",
            await { hasUiText("Den PC") && hasUiText(steamTileLabel) },
        )
        clickUiLabel(steamTileLabel)
        assertTrue(
            "PlaySurfaceActivity should open on top",
            await { resumedScreens().any { it is PlaySurfaceActivity } },
        )
        assertTrue(
            "picture should decode frames onto SurfaceView",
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

    private fun assertPlaySurfaceChromeAndCaptureSurface(playActivity: PlaySurfaceActivity): Surface {
        val surfaceRef = AtomicReference<Surface?>()
        instrumentation.runOnMainSync { surfaceRef.set(readPlaySurfaceChrome(playActivity)) }
        return checkNotNull(surfaceRef.get()) { "SurfaceView should hold a Surface" }
    }

    private fun readPlaySurfaceChrome(playActivity: PlaySurfaceActivity): Surface {
        val surfaceView = playActivity.findViewById<SurfaceView>(R.id.pictureSurfaceView)
        assertEquals(View.VISIBLE, surfaceView.visibility)
        assertEquals(View.GONE, playActivity.findViewById<View>(R.id.playCommandOverlay).visibility)
        assertEquals(View.GONE, playActivity.findViewById<View>(R.id.playTelemetryHud).visibility)
        assertEquals(View.GONE, playActivity.findViewById<View>(R.id.playStatusBanner).visibility)
        assertNotEquals(View.VISIBLE, playActivity.findViewById<View?>(R.id.tvLowPowerDimBody)?.visibility)
        return surfaceView.holder.surface
    }

    private fun verifyLiveLayerSwitchingPreservesSurface(
        playActivity: PlaySurfaceActivity,
        surfaceBefore: Surface,
    ) {
        selectControlsMode(playActivity, R.string.play_mode_gamepad)
        assertLayerVisibility(playActivity, gamepad = true, mouseCanvas = false, surfaceBefore)

        selectControlsMode(playActivity, R.string.play_mode_trackpad)
        assertLayerVisibility(playActivity, gamepad = false, mouseCanvas = true, surfaceBefore)

        selectControlsMode(playActivity, R.string.play_mode_direct)
        assertLayerVisibility(playActivity, gamepad = false, mouseCanvas = true, surfaceBefore)

        selectControlsMode(playActivity, R.string.play_mode_hybrid)
        assertLayerVisibility(playActivity, gamepad = true, mouseCanvas = true, surfaceBefore)

        selectControlsMode(playActivity, R.string.play_mode_none)
        assertLayerVisibility(playActivity, gamepad = false, mouseCanvas = false, surfaceBefore)
    }

    private fun selectControlsMode(
        playActivity: PlaySurfaceActivity,
        optionRes: Int,
    ) {
        val optionLabel = context.getString(optionRes)
        val handleLabel = context.getString(R.string.play_overlay_summon_handle)
        if (!hasUiText(optionLabel)) {
            if (!tryClickLabel(handleLabel)) {
                instrumentation.runOnMainSync { summonAndOpenControlsOnMain(playActivity) }
                instrumentation.waitForIdleSync()
            }
        }
        clickUiLabel(optionLabel)
        // Selecting a mode collapses PlayQuickPillDock asynchronously on the next Compose frame;
        // NONE hides the collapsed handle too so zero persistent chrome sits over clean video.
        if (optionRes == R.string.play_mode_none) {
            assertTrue(
                "controls pill and handle should hide after selecting '$optionLabel' (visible=${dumpVisibleText(context.packageName)})",
                await { !hasUiText(optionLabel) && !hasUiText(handleLabel) },
            )
        } else {
            assertTrue(
                "controls pill should collapse after selecting '$optionLabel' (visible=${dumpVisibleText(context.packageName)})",
                await { hasUiText(handleLabel) },
            )
        }
    }

    private fun summonAndOpenControlsOnMain(playActivity: PlaySurfaceActivity) {
        val overlay = playActivity.findViewById<View>(R.id.playCommandOverlay)
        if (overlay.visibility != View.VISIBLE) {
            playActivity.findViewById<View>(R.id.pictureFrame).performClick()
        }
        if (overlay.visibility == View.VISIBLE) {
            playActivity.findViewById<View>(R.id.btnPlayActionControls).performClick()
        }
    }

    private fun assertLayerVisibility(
        playActivity: PlaySurfaceActivity,
        gamepad: Boolean,
        mouseCanvas: Boolean,
        surfaceBefore: Surface,
    ) {
        assertTrue(
            "layer visibility should match gamepad=$gamepad mouseCanvas=$mouseCanvas",
            await { layerMatchesOnMain(playActivity, gamepad, mouseCanvas, surfaceBefore) },
        )
    }

    private fun layerMatchesOnMain(
        playActivity: PlaySurfaceActivity,
        gamepad: Boolean,
        mouseCanvas: Boolean,
        surfaceBefore: Surface,
    ): Boolean {
        val matched = AtomicReference(false)
        instrumentation.runOnMainSync {
            matched.set(checkLayerOnMain(playActivity, gamepad, mouseCanvas, surfaceBefore))
        }
        return matched.get()
    }

    private fun checkLayerOnMain(
        playActivity: PlaySurfaceActivity,
        gamepad: Boolean,
        mouseCanvas: Boolean,
        surfaceBefore: Surface,
    ): Boolean {
        val gp = playActivity.findViewById<View>(R.id.playGamepadLayer).visibility == View.VISIBLE
        val mc = playActivity.findViewById<View>(R.id.playMouseTouchCanvas).visibility == View.VISIBLE
        val legacyTp = playActivity.findViewById<View>(R.id.playTouchpadLayer).visibility == View.GONE
        val legacyMs = playActivity.findViewById<View>(R.id.playMouseLayer).visibility == View.GONE
        val current = playActivity.findViewById<SurfaceView>(R.id.pictureSurfaceView).holder.surface
        assertSame("SurfaceView must not be recreated when switching layers", surfaceBefore, current)
        return gp == gamepad && mc == mouseCanvas && legacyTp && legacyMs
    }

    private fun verifySoundAloneAndLeavePause(id: String) {
        runBlocking { AppSingletons.screenController.takeTheSoundHere(id) }
        assertTrue(
            "sound notification should post with mediaPlayback service live",
            await {
                activeNotification(SOUND_NOTIFICATION_ID) != null &&
                    AppSingletons.serviceLiveness.state.value == ServiceLife.LIVE
            },
        )
        val soundNotif = checkNotNull(activeNotification(SOUND_NOTIFICATION_ID))
        assertEquals(
            context.getString(R.string.dish_dish_playing_sound),
            soundNotif.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
        )
        assertEquals(
            context.getString(R.string.dish_sound_from_s, "Den PC"),
            soundNotif.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )
        assertFalse(
            "public lock-screen notification must omit PC name",
            soundNotif.publicVersion
                ?.extras
                ?.getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                ?.contains("Den PC") == true,
        )
        assertNull("controller notification must not appear when 0 controllers are active", activeNotification(STREAMING_NOTIFICATION_ID))

        goHome()
        assertTrue("Dish should read off screen", await { presence() == DishPresence.OFF_SCREEN })
        Thread.sleep(500)
        assertNotNull("sound notification should stay active off screen", activeNotification(SOUND_NOTIFICATION_ID))
        assertTrue(
            "sound viewing should stay active off screen",
            AppSingletons.screenController.screens
                .screenOf(id)
                ?.viewing
                ?.sound == true,
        )
    }

    private fun verifyPauseResumeAndControllerCoexistence(
        session: FakeScreenSession,
        id: String,
    ) {
        val token = soundSessionToken()
        assertNotNull("sound notification should carry a MediaSession token", token)
        val media = MediaController(context, checkNotNull(token))
        assertEquals(
            context.getString(R.string.dish_pc_sound),
            media.metadata
                ?.description
                ?.title
                ?.toString(),
        )
        assertEquals(
            context.getString(R.string.app_name),
            media.metadata
                ?.description
                ?.subtitle
                ?.toString(),
        )

        triggerSoundPause(media)
        assertTrue("Pause should write audio: none", await { session.screenWrites.any { it.optString("audio") == "none" } })
        assertTrue(
            "paused sound notification should stay posted and non-ongoing",
            await {
                val n = activeNotification(SOUND_NOTIFICATION_ID)
                n != null && (n.flags and Notification.FLAG_ONGOING_EVENT) == 0
            },
        )
        assertOneSoundNotification()

        val writesBeforePlay = session.screenWrites.size
        triggerSoundPlay(media)
        assertTrue(
            "Play should write audio: self",
            await { session.screenWrites.drop(writesBeforePlay).any { it.optString("audio") == "self" } },
        )
        assertTrue(
            "resumed sound should restore foreground service and ongoing sound notification",
            await {
                val n = activeNotification(SOUND_NOTIFICATION_ID)
                n != null &&
                    (n.flags and Notification.FLAG_ONGOING_EVENT) != 0 &&
                    AppSingletons.serviceLiveness.state.value == ServiceLife.LIVE
            },
        )
        assertOneSoundNotification()

        // Bring Dish back on screen to bind a Direct controller, then verify both notifications coexist.
        verifyControllerCoexistence(id)
    }

    private fun verifyControllerCoexistence(id: String) {
        context.startActivity(dishAsItWasLeft(context))
        assertTrue("Dish should return on screen", await { presence() == DishPresence.ON_SCREEN })
        choose(LeaveBehavior.BACKGROUND)
        AppSingletons.registry.addUsbSynthetic(
            deviceId = DIRECT_PAD,
            name = "Direct pad",
            hasGyro = false,
            pollRateHz = 0,
            vendorId = 0x045E,
            productId = 0x028E,
        )
        assertTrue("hub should bind Direct pad", AppSingletons.hub.bind(DIRECT_SLOT, id, CONTROLLER_TYPE_XBOX))
        assertTrue("bound Direct pad should start playing", await(condition = ::isPlaying))
        assertTrue(
            "both controller and sound notifications should be posted simultaneously " +
                "(streaming=${activeNotification(STREAMING_NOTIFICATION_ID) != null}, " +
                "sound=${activeNotification(SOUND_NOTIFICATION_ID) != null})",
            await { activeNotification(STREAMING_NOTIFICATION_ID) != null && activeNotification(SOUND_NOTIFICATION_ID) != null },
        )
        assertOneSoundNotification()

        sendSoundAction(StreamingService.ACTION_STOP_SOUND)
        assertTrue(
            "Stop sound should remove only the sound notification",
            await { activeNotification(SOUND_NOTIFICATION_ID) == null && activeNotification(STREAMING_NOTIFICATION_ID) != null },
        )
    }

    private fun soundSessionToken(): MediaSession.Token? {
        val extras = activeNotification(SOUND_NOTIFICATION_ID)?.extras ?: return null
        return BundleCompat.getParcelable(extras, Notification.EXTRA_MEDIA_SESSION, MediaSession.Token::class.java)
    }

    private fun triggerSoundPause(media: MediaController) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            media.transportControls.pause()
        } else {
            activeNotification(SOUND_NOTIFICATION_ID)
                ?.actions
                ?.firstOrNull()
                ?.actionIntent
                ?.send()
        }
    }

    private fun triggerSoundPlay(media: MediaController) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            media.transportControls.play()
        } else {
            activeNotification(SOUND_NOTIFICATION_ID)
                ?.actions
                ?.firstOrNull()
                ?.actionIntent
                ?.send()
        }
    }

    private fun sendSoundAction(action: String) {
        context.sendBroadcast(Intent(action).setPackage(context.packageName))
    }

    private fun hasUiText(text: String): Boolean = appWindowRoots().any { root -> hasVisibleText(root, text) }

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
            val bounds = visibleBounds(textNode)
            if (!bounds.isEmpty) {
                shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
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
}
