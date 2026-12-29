// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.app.Activity
import android.os.Build
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.LifecycleOwner
import com.tinkernorth.dish.R
import kotlin.math.max

// The full-screen frame the input surfaces and the pad's arranger share, so a control sits in the
// arranger exactly where it sits on the pad.

// The system bars hidden until a swipe shows them for a moment, and kept hidden, and the room they
// and a cutout take padded onto [root], the left and right insets mirrored so a cutout on one edge
// does not shift the surface off-centre.
//
// Below Android 11 the window that has the focus decides the bars. When it shows them, as a menu's
// popup or a dialog does, or a screen whose word reaches the system after this one has opened, the
// system takes the full-screen flags off every window, and this frame would keep the bars' room once
// the focus came back. A window that loses them is given new insets, so below 11 the frame hides the
// bars again whenever its insets change: after the insets' own pass, since the flags set during it
// would wait for the next.
internal fun Activity.installImmersiveFrame(
    root: View,
    onInsets: ((View, WindowInsetsCompat) -> WindowInsetsCompat)? = null,
) {
    hideSystemBarsImmersively()
    if (onInsets != null) {
        ViewCompat.setOnApplyWindowInsetsListener(root, ChainedImmersiveInsetsListener(this, onInsets))
    } else {
        ViewCompat.setOnApplyWindowInsetsListener(root, ::applyImmersiveInsets)
    }
}

private class ChainedImmersiveInsetsListener(
    private val activity: Activity,
    private val onInsets: (View, WindowInsetsCompat) -> WindowInsetsCompat,
) : androidx.core.view.OnApplyWindowInsetsListener {
    override fun onApplyWindowInsets(
        view: View,
        insets: WindowInsetsCompat,
    ): WindowInsetsCompat {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            view.post(HideBarsRunnable(activity))
        }
        return onInsets(view, insets)
    }
}

private class HideBarsRunnable(
    private val activity: Activity,
) : Runnable {
    override fun run() = activity.hideSystemBarsImmersively()
}

private fun Activity.applyImmersiveInsets(
    view: View,
    insets: WindowInsetsCompat,
): WindowInsetsCompat {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) view.post(HideBarsRunnable(this))
    return applyMirroredInsets(view, insets)
}

// Sticky immersive on every API level: the platform insets controller from R, the
// SYSTEM_UI_FLAG_IMMERSIVE_STICKY | FULLSCREEN | HIDE_NAVIGATION set below it.
private fun Activity.hideSystemBarsImmersively() {
    WindowCompat.getInsetsController(window, window.decorView).apply {
        hide(WindowInsetsCompat.Type.systemBars())
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }
}

private fun applyMirroredInsets(
    view: View,
    windowInsets: WindowInsetsCompat,
): WindowInsetsCompat {
    val insets =
        windowInsets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
        )
    val mirror = max(insets.left, insets.right)
    view.updatePadding(left = mirror, top = insets.top, right = mirror, bottom = insets.bottom)
    return WindowInsetsCompat.CONSUMED
}

// The surface's content frame keeps clear of a half-folded phone's hinge.
internal fun <T> T.installFoldAwareContent(root: View) where T : Activity, T : LifecycleOwner {
    val content = root.findViewById<View>(R.id.overlayContentFrame) ?: return
    val origTop = content.paddingTop
    val session = FoldAwareSession(this, this)
    observeWhileStarted(session.posture) { posture ->
        applyPostureToContent(content, posture, origTop)
    }
}

private fun applyPostureToContent(
    content: View,
    posture: Posture,
    origTop: Int,
) {
    if (!content.isLaidOut) {
        content.post { applyPostureToContent(content, posture, origTop) }
        return
    }
    val insets = posture.hingeInsetsFor(content)
    content.updatePadding(top = origTop + insets.top)
}
