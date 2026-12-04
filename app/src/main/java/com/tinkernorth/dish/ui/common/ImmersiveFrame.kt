// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.app.Activity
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

// Sticky immersive on every API level: the platform insets controller from R, the
// SYSTEM_UI_FLAG_IMMERSIVE_STICKY | FULLSCREEN | HIDE_NAVIGATION set below it.
internal fun Activity.hideSystemBarsImmersively() {
    WindowCompat.getInsetsController(window, window.decorView).apply {
        hide(WindowInsetsCompat.Type.systemBars())
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }
}

// The left and right insets are mirrored so a cutout on one edge does not shift the surface
// off-centre.
internal fun installMirroredInsets(root: View) {
    ViewCompat.setOnApplyWindowInsetsListener(root, ::applyMirroredInsets)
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
    return windowInsets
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
