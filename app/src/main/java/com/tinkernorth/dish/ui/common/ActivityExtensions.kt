// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.common

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.provider.Settings
import android.view.View
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.ViewGroupCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.MicIndicatorCoordinator
import com.tinkernorth.dish.composer.PhysicalReachabilityComposer
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.overlay.GamepadActivityHost
import com.tinkernorth.dish.source.inputrate.FrameworkInputTimingStore
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.system.isTelevision

fun AppCompatActivity.setupDishToolbar(toolbar: Toolbar) {
    setSupportActionBar(toolbar)
    if (isTelevision()) {
        toolbar.navigationIcon = null
    } else {
        toolbar.setNavigationOnClickListener { finish() }
    }
}

// micIndicator null means the screen suppresses the app-wide mic chip; every screen but the
// gamepad overlay passes it (that one already carries the mute pill on the pad itself, and a
// floating tap target over a full-screen control surface would steal pad touches).
fun AppCompatActivity.attachGamepadHost(
    rootView: View,
    play: PlayComposer,
    gamepadRegistry: PhysicalGamepadRegistry,
    notifications: DishNotifications,
    lowPowerDims: LowPowerDims,
    micIndicator: MicIndicatorCoordinator?,
    inputTiming: FrameworkInputTimingStore,
    reachability: PhysicalReachabilityComposer,
    capabilities: CapabilityComposer,
): GamepadActivityHost {
    val isTv = isTelevision()
    return GamepadActivityHost(this, rootView, play, gamepadRegistry, inputTiming, reachability, capabilities, isTelevision = isTv).also {
        it.install(notifications)
        if (!isTv) {
            lowPowerDims.attach(this, rootView, it.lowPowerChrome)
            if (micIndicator != null) MicChipController(this, rootView, micIndicator).install()
        }
    }
}

// SystemBarStyle.auto flips icon colour with the resolved uiMode; chosen over the theme-level
// windowLightStatusBar / windowLightNavigationBar attrs (API 23 / 27 gated) so the bars track
// AppCompatDelegate.setDefaultNightMode across the full minSdk range.
fun AppCompatActivity.enableDishEdgeToEdge() {
    val barStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT)
    enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
}

fun AppCompatActivity.applyDishSystemBars(root: View) {
    enableDishEdgeToEdge()
    (root.parent as? View)?.let(ViewGroupCompat::installCompatInsetsDispatch)
    ViewCompat.setOnApplyWindowInsetsListener(root, ::padRootForSystemBars)
}

// The room the bars, display cutouts and IME take, applied once at the root and consumed so
// child views (including hosted ComposeViews) never double-pad. Ignoring system-bar visibility
// keeps a screen stationary while the OLED dim hides the bars.
private fun padRootForSystemBars(
    v: View,
    insets: WindowInsetsCompat,
): WindowInsetsCompat {
    val bars = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars())
    val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
    val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
    val edges = Insets.max(Insets.max(bars, cutout), ime)
    v.updatePadding(edges.left, edges.top, edges.right, edges.bottom)
    return WindowInsetsCompat.CONSUMED
}

// Pre-34 has no CLOSE override; the OPEN-only fallback is fine since the platform close cut is
// fast. Input overlays opt out: every ms of latency matters there.
fun AppCompatActivity.applyDishActivityTransitions() {
    if (animationsDisabled()) return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        overrideActivityTransition(
            Activity.OVERRIDE_TRANSITION_OPEN,
            R.anim.fade_through_enter,
            R.anim.fade_through_exit,
        )
        overrideActivityTransition(
            Activity.OVERRIDE_TRANSITION_CLOSE,
            R.anim.fade_through_enter,
            R.anim.fade_through_exit,
        )
    } else {
        overridePendingTransitionLegacy(R.anim.fade_through_enter, R.anim.fade_through_exit)
    }
}

// Marker: Activity.overridePendingTransition is deprecated from 34, where overrideActivityTransition
// (the branch above) replaces it. Below 34 it is the only per-activity transition override, and
// the theme-level alternative (windowAnimationStyle) would also change the close animation
// and the accessibility gate this path honours. The right fix is a minSdk of 34; until then the
// deprecated call lives here and nowhere else.
@Suppress("DEPRECATION")
private fun Activity.overridePendingTransitionLegacy(
    enterAnim: Int,
    exitAnim: Int,
) {
    overridePendingTransition(enterAnim, exitAnim)
}

/**
 * True when the system-wide animator duration scale is 0: the "remove
 * animations" toggle in Settings → Accessibility (and Developer Options).
 * Material widgets check this internally; the activity-transition path
 * uses fixed-duration anim resources, so we have to gate it ourselves.
 *
 * Defaults to "animations enabled" on any error or unexpected float
 * format (Settings.Global.getFloat throws SettingNotFoundException on a
 * missing key; older OS images sometimes do).
 */
internal fun Context.animationsDisabled(): Boolean =
    try {
        Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE) == 0f
    } catch (_: Settings.SettingNotFoundException) {
        false
    }
