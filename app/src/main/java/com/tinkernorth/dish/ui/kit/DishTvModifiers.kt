// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusEnterExitScope
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishMotion
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishTheme

/** Callback provided by the TV drawer shell to open the leading drawer from a row's left edge. */
val LocalTvOpenDrawer = compositionLocalOf<(() -> Unit)?> { null }

/**
 * Wraps a full-width TV row or card in a `focusGroup` whose left exit opens the leading TV drawer
 * instead of jumping diagonally to an unindented control on another row.
 */
@Composable
fun Modifier.tvLeftEdgeOpensDrawer(): Modifier {
    val openDrawer = LocalTvOpenDrawer.current ?: return this
    return this
        .focusProperties {
            onExit = { handleTvLeftEdgeExit(openDrawer) }
        }.focusGroup()
}

private fun FocusEnterExitScope.handleTvLeftEdgeExit(openDrawer: () -> Unit) {
    if (requestedFocusDirection == FocusDirection.Left) {
        cancelFocusChange()
        openDrawer()
    }
}

/** Android TV overscan-safe margins (D-92): 48 dp horizontal, 27 dp vertical on 960 × 540 dp. */
val TV_SAFE_HORIZONTAL: Dp = DishLayout.tvSafeXAndroid
val TV_SAFE_VERTICAL: Dp = DishLayout.tvSafeYAndroid
val TV_HALO_GUTTER: Dp = DishLayout.tvHaloGutterAndroid

/** Focused tile/button growth factor unified across Android TV and tvOS (`1.07x`). */
const val TV_FOCUS_SCALE: Float = DishMotion.TV_FOCUS_SCALE
const val TV_PRESS_SCALE: Float = DishMotion.PRESS_SCALE

val TV_FOCUS_RING_WIDTH: Dp = DishSize.tvFocusRing
val TV_FOCUS_RING_OUTSET: Dp = 2.dp

/**
 * TV focus, press, and pointer-hover visual modifier (D-92):
 * - Focused: draws a 2 dp `primary` ring `2 dp` outside the control bounds (`cornerRadius + outset`).
 * - When [scaleOnFocus] is true (app tiles and buttons only — never cards, headers, rows, or
 *   drawer rows), grows to [TV_FOCUS_SCALE] (`1.1x`) on focus and raises `zIndex` above siblings.
 * - Pressed: paints `pressWash` and scales to [TV_PRESS_SCALE] (`0.97x`).
 * - Hovered (pointing remote / mouse): paints `hoverWash`.
 */
@Composable
fun Modifier.dishTvFocusVisual(
    interactionSource: MutableInteractionSource,
    cornerRadius: Dp,
    scaleOnFocus: Boolean = false,
    outsetX: Dp = TV_FOCUS_RING_OUTSET,
    outsetY: Dp = TV_FOCUS_RING_OUTSET,
    ringCornerRadius: Dp? = null,
    ringColor: Color = DishTheme.colors.primary,
    forceFocused: Boolean? = null,
): Modifier {
    val isFocusedState by interactionSource.collectIsFocusedAsState()
    val isPressed by interactionSource.collectIsPressedAsState()
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused = forceFocused ?: isFocusedState
    val colors = DishTheme.colors
    val reduceMotion = LocalDishReduceMotion.current

    val targetScale =
        when {
            isPressed -> TV_PRESS_SCALE
            scaleOnFocus && isFocused -> TV_FOCUS_SCALE
            else -> 1f
        }
    val scale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = tween(durationMillis = if (reduceMotion) 0 else DishMotion.FAST_MILLIS),
        label = "tv_focus_scale",
    )

    val washColor =
        when {
            isPressed -> colors.pressWash
            isHovered -> colors.hoverWash
            else -> Color.Transparent
        }

    return this
        .zIndex(if (isFocused) 1f else 0f)
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }.drawWithCache {
            val strokePx = TV_FOCUS_RING_WIDTH.toPx()
            val halfStroke = strokePx / 2f
            val ox = outsetX.toPx() + halfStroke
            val oy = outsetY.toPx() + halfStroke
            val fillRadiusPx = cornerRadius.toPx()
            val ringRadPx = (ringCornerRadius ?: (cornerRadius + maxOf(outsetX, outsetY) + TV_FOCUS_RING_WIDTH / 2)).toPx()
            val ringStroke = Stroke(width = strokePx)
            onDrawWithContent {
                drawContent()
                if (washColor.alpha > 0f) {
                    drawRoundRect(
                        color = washColor,
                        topLeft = Offset.Zero,
                        size = size,
                        cornerRadius = CornerRadius(fillRadiusPx, fillRadiusPx),
                    )
                }
                if (isFocused) {
                    drawRoundRect(
                        color = ringColor,
                        topLeft = Offset(-ox, -oy),
                        size = Size(size.width + ox * 2f, size.height + oy * 2f),
                        cornerRadius = CornerRadius(ringRadPx, ringRadPx),
                        style = ringStroke,
                    )
                }
            }
        }
}

/** Applies non-scaling TV card focus ring when [interactionSource] is non-null. */
@Composable
internal fun Modifier.tvCardFocusVisual(
    interactionSource: MutableInteractionSource?,
    cornerRadius: Dp = 12.dp,
): Modifier =
    if (interactionSource != null) {
        dishTvFocusVisual(
            interactionSource = interactionSource,
            cornerRadius = cornerRadius,
            scaleOnFocus = false,
        )
    } else {
        this
    }

/** Shared leading vertical selection bar with explicit [thickness] and [length] (`4 × 40 dp` on TV). */
fun Modifier.drawSelectedLeadingBar(
    color: Color,
    thickness: Dp,
    length: Dp,
): Modifier =
    drawBehind {
        val barW = thickness.toPx()
        val barH = length.toPx()
        val inset = SELECTED_BAR_INSET.toPx()
        val radius = barW / 2f
        drawRoundRect(
            color = color,
            topLeft = Offset(x = inset, y = (size.height - barH) / 2f),
            size = Size(width = barW, height = barH),
            cornerRadius = CornerRadius(radius, radius),
        )
    }

/** Requests focus without crashing if the target node is not yet attached or was detached. */
fun FocusRequester.requestFocusQuietly(): Boolean =
    try {
        requestFocus(FocusDirection.Enter)
    } catch (_: IllegalStateException) {
        false
    }

/**
 * Requests focus immediately and retries across up to [maxFrames] vsync frames when a newly
 * composed `LazyColumn` or `AnimatedContent` child has not completed its first layout pass yet.
 */
suspend fun FocusRequester.requestFocusWithRetry(maxFrames: Int = TV_FOCUS_RETRY_FRAMES): Boolean {
    if (requestFocusQuietly()) return true
    repeat(maxFrames) {
        withFrameNanos {}
        if (requestFocusQuietly()) return true
    }
    return false
}

private const val TV_FOCUS_RETRY_FRAMES = 3
private val SELECTED_BAR_INSET = 3.dp
