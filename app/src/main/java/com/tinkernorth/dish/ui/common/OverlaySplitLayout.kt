// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.view.View
import android.widget.LinearLayout
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import com.tinkernorth.dish.R

internal fun isUprightSurface(
    widthPx: Int,
    heightPx: Int,
    uprightMaxWidthPx: Int,
): Boolean = widthPx < heightPx || widthPx < uprightMaxWidthPx

// Switches a 2-pane play surface (controls + touchpad) between 1:2 side-by-side (landscape) and
// 2:1 stacked (upright portrait or narrow split-screen) whenever the container resizes.
internal fun installAdaptiveOverlaySplit(
    surfaceRoot: ConstraintLayout,
    controlsId: Int,
    padId: Int,
    onModeChanged: (Boolean) -> Unit = {},
) {
    val gapPx = surfaceRoot.resources.getDimensionPixelSize(R.dimen.spacing_md)
    val uprightMaxWidthPx = surfaceRoot.resources.getDimensionPixelSize(R.dimen.dish_sheet_max_width)
    val controller = OverlaySplitController(surfaceRoot, controlsId, padId, gapPx, uprightMaxWidthPx, onModeChanged)
    surfaceRoot.addOnLayoutChangeListener(controller)
}

internal fun updateExtendedMouseButtonsLayout(
    buttons: LinearLayout,
    left: View,
    strip: View,
    right: View,
    upright: Boolean,
) {
    val gapPx = buttons.resources.getDimensionPixelSize(R.dimen.spacing_md)
    buttons.orientation = if (upright) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
    applyEqualWeightChild(left, upright, startMargin = 0, topMargin = 0, endMargin = 0, bottomMargin = 0)
    applyEqualWeightChild(
        view = strip,
        horizontalRow = upright,
        startMargin = if (upright) gapPx else 0,
        topMargin = if (upright) 0 else gapPx,
        endMargin = if (upright) gapPx else 0,
        bottomMargin = if (upright) 0 else gapPx,
    )
    applyEqualWeightChild(right, upright, startMargin = 0, topMargin = 0, endMargin = 0, bottomMargin = 0)
}

private fun applyEqualWeightChild(
    view: View,
    horizontalRow: Boolean,
    startMargin: Int,
    topMargin: Int,
    endMargin: Int,
    bottomMargin: Int,
) {
    val lp = view.layoutParams as? LinearLayout.LayoutParams ?: return
    lp.width = if (horizontalRow) 0 else LinearLayout.LayoutParams.MATCH_PARENT
    lp.height = if (horizontalRow) LinearLayout.LayoutParams.MATCH_PARENT else 0
    lp.weight = 1f
    lp.marginStart = startMargin
    lp.topMargin = topMargin
    lp.marginEnd = endMargin
    lp.bottomMargin = bottomMargin
    view.layoutParams = lp
}

private class OverlaySplitController(
    private val root: ConstraintLayout,
    private val controlsId: Int,
    private val padId: Int,
    private val gapPx: Int,
    private val uprightMaxWidthPx: Int,
    private val onModeChanged: (Boolean) -> Unit,
) : View.OnLayoutChangeListener {
    private var appliedUpright: Boolean? = null
    private var pendingUpright: Boolean? = null

    override fun onLayoutChange(
        v: View,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        oldLeft: Int,
        oldTop: Int,
        oldRight: Int,
        oldBottom: Int,
    ) {
        val width = right - left
        val height = bottom - top
        if (width <= 0 || height <= 0) return
        val upright = isUprightSurface(width, height, uprightMaxWidthPx)
        if (appliedUpright == upright || pendingUpright == upright) return
        pendingUpright = upright
        root.post(::applyPendingMode)
    }

    private fun applyPendingMode() {
        val upright = pendingUpright ?: return
        pendingUpright = null
        if (appliedUpright == upright) return
        appliedUpright = upright
        applySplitConstraints(upright)
        onModeChanged(upright)
    }

    private fun applySplitConstraints(upright: Boolean) {
        val set = ConstraintSet()
        set.clone(root)
        set.clear(controlsId)
        set.clear(padId)
        set.constrainWidth(controlsId, 0)
        set.constrainHeight(controlsId, 0)
        set.constrainWidth(padId, 0)
        set.constrainHeight(padId, 0)
        if (upright) {
            constrainStacked(set)
        } else {
            constrainSideBySide(set)
        }
        set.applyTo(root)
    }

    private fun constrainSideBySide(set: ConstraintSet) {
        set.connect(controlsId, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
        set.connect(controlsId, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
        set.connect(controlsId, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
        set.connect(controlsId, ConstraintSet.END, padId, ConstraintSet.START, gapPx)
        set.setHorizontalWeight(controlsId, CONTROLS_WEIGHT)

        set.connect(padId, ConstraintSet.START, controlsId, ConstraintSet.END, gapPx)
        set.connect(padId, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
        set.connect(padId, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
        set.connect(padId, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
        set.setHorizontalWeight(padId, PAD_WEIGHT)
    }

    private fun constrainStacked(set: ConstraintSet) {
        set.connect(padId, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
        set.connect(padId, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
        set.connect(padId, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP)
        set.connect(padId, ConstraintSet.BOTTOM, controlsId, ConstraintSet.TOP, gapPx)
        set.setVerticalWeight(padId, PAD_WEIGHT)

        set.connect(controlsId, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START)
        set.connect(controlsId, ConstraintSet.END, ConstraintSet.PARENT_ID, ConstraintSet.END)
        set.connect(controlsId, ConstraintSet.TOP, padId, ConstraintSet.BOTTOM, gapPx)
        set.connect(controlsId, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM)
        set.setVerticalWeight(controlsId, CONTROLS_WEIGHT)
    }

    private companion object {
        const val CONTROLS_WEIGHT = 1f
        const val PAD_WEIGHT = 2f
    }
}
