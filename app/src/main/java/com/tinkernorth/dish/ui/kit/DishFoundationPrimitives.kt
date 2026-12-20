// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.paint
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishColorRipple
import com.tinkernorth.dish.ui.theme.DishMotion
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Zero-allocation [BasicText] wrapper backed by a structural [ColorProducer] so text renders with
 * zero `TextStyle.merge` allocations and zero Material 3 `LocalTextStyle` / `LocalContentColor`
 * overhead.
 */
@Composable
fun DishText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = DishType.detail,
    color: Color = DishTheme.colors.onSurface,
    maxLines: Int = Int.MAX_VALUE,
    minLines: Int = 1,
    softWrap: Boolean = true,
    overflow: TextOverflow = TextOverflow.Clip,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
) {
    val colorProducer = remember(color) { DishStaticColorProducer(color) }
    BasicText(
        text = text,
        modifier = modifier,
        style = style,
        onTextLayout = onTextLayout,
        overflow = overflow,
        softWrap = softWrap,
        maxLines = maxLines,
        minLines = minLines,
        color = colorProducer,
    )
}

/**
 * Material 3 slot text wrapper backed by [BasicText] that reads [LocalTextStyle] and
 * [LocalContentColor] so floating labels, error tints, disabled ink, and selected chip labels
 * update dynamically with Material 3 slot state.
 */
@Composable
fun DishSlotText(
    text: String,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    val style = LocalTextStyle.current
    val color = LocalContentColor.current
    val colorProducer = remember(color) { DishStaticColorProducer(color) }
    BasicText(
        text = text,
        modifier = modifier,
        style = style,
        overflow = overflow,
        maxLines = maxLines,
        color = colorProducer,
    )
}

/**
 * Lean tinted vector icon rendered without Material 3 `Icon` or `LocalContentColor` lookups.
 */
@Composable
fun DishIcon(
    @DrawableRes iconRes: Int,
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = DishSize.glyphMd,
    contentDescription: String? = null,
) {
    val colorFilter = remember(tint) { ColorFilter.tint(tint) }
    val semanticsModifier =
        if (contentDescription != null) {
            Modifier.semantics {
                this.contentDescription = contentDescription
                this.role = Role.Image
            }
        } else {
            Modifier
        }
    Box(
        modifier =
            modifier
                .then(semanticsModifier)
                .size(size)
                .paint(
                    painter = painterResource(id = iconRes),
                    contentScale = ContentScale.Fit,
                    colorFilter = colorFilter,
                ),
    )
}

/**
 * Zero-coroutine foundation icon button with `>= 48 dp` accessible touch target, circular press
 * ripple matching [tint], and keyboard/D-pad focus ring.
 */
@Composable
fun DishIconButton(
    @DrawableRes iconRes: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = DishTheme.colors.onSurface,
    iconSize: Dp = DishSize.glyphMd,
    enabled: Boolean = true,
) {
    val resolvedTint = if (enabled) tint else DishTheme.colors.disabled
    val ripple = remember(resolvedTint) { DishColorRipple(color = resolvedTint) }
    val focusColor = DishTheme.colors.primary
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier
                .dishMinTouchTarget()
                .size(ICON_BUTTON_VISUAL_SIZE)
                .dishFocusRing(shape = CircleShape, color = focusColor)
                .clip(CircleShape)
                .semantics(mergeDescendants = true) {
                    this.contentDescription = contentDescription
                }.clickable(
                    interactionSource = null,
                    indication = ripple,
                    enabled = enabled,
                    role = Role.Button,
                    onClick = onClick,
                ),
    ) {
        DishIcon(
            iconRes = iconRes,
            tint = resolvedTint,
            size = iconSize,
            contentDescription = null,
        )
    }
}

/**
 * Single-node `1 dp` horizontal hairline divider drawn directly in `drawBehind`.
 */
@Composable
fun DishDivider(
    modifier: Modifier = Modifier,
    color: Color = DishTheme.colors.outlineSubtle,
    thickness: Dp = 1.dp,
) {
    Spacer(
        modifier =
            modifier
                .fillMaxWidth()
                .height(thickness)
                .drawBehind { drawRect(color = color) },
    )
}

/**
 * Single-node `1 dp` vertical hairline divider drawn directly in `drawBehind`.
 */
@Composable
fun DishVerticalDivider(
    modifier: Modifier = Modifier,
    color: Color = DishTheme.colors.outlineSubtle,
    thickness: Dp = 1.dp,
) {
    Spacer(
        modifier =
            modifier
                .fillMaxHeight()
                .width(thickness)
                .drawBehind { drawRect(color = color) },
    )
}

/**
 * Canvas-native RTL-mirrored chevron rendered in `drawWithCache` (zero `painterResource` or
 * `VectorPainter` cache cost on hot list cards).
 */
@Composable
fun DishChevronRight(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = DishSize.glyphSm,
) {
    Spacer(
        modifier =
            modifier
                .size(size)
                .drawWithCache {
                    val w = this.size.width
                    val h = this.size.height
                    val rtl = layoutDirection == LayoutDirection.Rtl
                    val startX = if (rtl) w * CHEVRON_END_FRACTION else w * CHEVRON_START_FRACTION
                    val tipX = if (rtl) w * CHEVRON_START_FRACTION else w * CHEVRON_END_FRACTION
                    val path =
                        Path().apply {
                            moveTo(startX, h * CHEVRON_TOP_FRACTION)
                            lineTo(tipX, h * 0.5f)
                            lineTo(startX, h * CHEVRON_BOTTOM_FRACTION)
                        }
                    val stroke =
                        Stroke(
                            width = (w * CHEVRON_STROKE_FRACTION).coerceAtLeast(1f),
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        )
                    onDrawBehind {
                        drawPath(path = path, color = color, style = stroke)
                    }
                },
    )
}

/**
 * Hardware-layer-isolated indeterminate spinner. Rotating strictly inside [Modifier.graphicsLayer]
 * isolates 60–120 Hz invalidations to a small `RenderNode` so parent cards never redraw.
 */
@Composable
fun DishSpinner(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = DishSize.glyphSm,
    strokeWidth: Dp = 2.dp,
) {
    val angleState = rememberLoopProgressState(targetValue = FULL_ROTATION_DEGREES, label = "dish_spinner")
    val layerModifier =
        if (angleState != null) {
            Modifier.graphicsLayer { rotationZ = angleState.value }
        } else {
            Modifier
        }
    Spacer(
        modifier =
            modifier
                .size(size)
                .then(layerModifier)
                .drawWithCache {
                    val strokePx = strokeWidth.toPx()
                    val half = strokePx / 2f
                    val arcSize =
                        Size(
                            width = (this.size.width - strokePx).coerceAtLeast(0f),
                            height = (this.size.height - strokePx).coerceAtLeast(0f),
                        )
                    val stroke = Stroke(width = strokePx, cap = StrokeCap.Round)
                    val trackColor = color.copy(alpha = SPINNER_TRACK_ALPHA)
                    val topLeft = Offset(half, half)
                    onDrawBehind {
                        drawArc(trackColor, 0f, FULL_ROTATION_DEGREES, useCenter = false, topLeft, arcSize, style = stroke)
                        drawArc(color, SPINNER_START_ANGLE, SPINNER_SWEEP_DEGREES, useCenter = false, topLeft, arcSize, style = stroke)
                    }
                },
    )
}

/**
 * Hardware-layer-isolated indeterminate linear progress bar for LAN discovery banners.
 * Wraps its animated draw inside a dedicated [Modifier.graphicsLayer] so 60–120 Hz scan ticks
 * never invalidate the parent `LazyColumn`.
 */
@Composable
fun DishLinearIndeterminateBar(
    modifier: Modifier = Modifier,
    color: Color = DishTheme.colors.primary,
    trackColor: Color = DishTheme.colors.primaryFill,
    height: Dp = LINEAR_BAR_HEIGHT,
) {
    val progressState = rememberLoopProgressState(targetValue = 1f, label = "dish_linear_bar")
    Spacer(
        modifier =
            modifier
                .fillMaxWidth()
                .height(height)
                .graphicsLayer {}
                .drawWithCache {
                    val radius = CornerRadius(this.size.height / 2f, this.size.height / 2f)
                    val painter = DishLinearBarPainter()
                    onDrawBehind {
                        drawRoundRect(color = trackColor, cornerRadius = radius)
                        painter.drawSegment(
                            scope = this,
                            progress = progressState?.value,
                            color = color,
                            radius = radius,
                        )
                    }
                },
    )
}

@Composable
private fun rememberLoopProgressState(
    targetValue: Float,
    label: String,
): State<Float>? {
    if (LocalDishReduceMotion.current) return null
    val transition = rememberInfiniteTransition(label = label)
    return transition.animateFloat(
        initialValue = 0f,
        targetValue = targetValue,
        animationSpec =
            infiniteRepeatable(
                animation = tween(durationMillis = DishMotion.BUSY_MILLIS, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
        label = "${label}_value",
    )
}

private class DishLinearBarPainter {
    fun drawSegment(
        scope: DrawScope,
        progress: Float?,
        color: Color,
        radius: CornerRadius,
    ) {
        val startFrac: Float
        val endFrac: Float
        if (progress == null) {
            startFrac = REDUCED_BAR_START
            endFrac = REDUCED_BAR_END
        } else {
            endFrac = DishMotion.decelerate.transform((progress * LINEAR_HEAD_SCALE).coerceAtMost(1f))
            startFrac =
                DishMotion.accelerate.transform(
                    ((progress - LINEAR_TAIL_DELAY) / (1f - LINEAR_TAIL_DELAY)).coerceIn(0f, 1f),
                )
        }
        val barWidth = (endFrac - startFrac).coerceAtLeast(0f) * scope.size.width
        if (barWidth <= 0f) return
        val left =
            if (scope.layoutDirection == LayoutDirection.Rtl) {
                scope.size.width - endFrac * scope.size.width
            } else {
                startFrac * scope.size.width
            }
        scope.drawRoundRect(
            color = color,
            topLeft = Offset(left, 0f),
            size = Size(barWidth, scope.size.height),
            cornerRadius = radius,
        )
    }
}

@Immutable
private data class DishStaticColorProducer(
    val color: Color,
) : ColorProducer {
    override fun invoke(): Color = color
}

private val ICON_BUTTON_VISUAL_SIZE = 40.dp
private val LINEAR_BAR_HEIGHT = 4.dp
private const val CHEVRON_START_FRACTION = 24f / 64f
private const val CHEVRON_END_FRACTION = 42f / 64f
private const val CHEVRON_TOP_FRACTION = 12f / 64f
private const val CHEVRON_BOTTOM_FRACTION = 52f / 64f
private const val CHEVRON_STROKE_FRACTION = 4f / 64f
private const val FULL_ROTATION_DEGREES = 360f
private const val SPINNER_START_ANGLE = -90f
private const val SPINNER_SWEEP_DEGREES = 270f
private const val SPINNER_TRACK_ALPHA = 0.22f
private const val REDUCED_BAR_START = 0.30f
private const val REDUCED_BAR_END = 0.70f
private const val LINEAR_HEAD_SCALE = 1.4f
private const val LINEAR_TAIL_DELAY = 0.30f
