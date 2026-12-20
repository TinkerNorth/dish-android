// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishSize

@Composable
fun DishStatusDot(
    tone: DishTone,
    modifier: Modifier = Modifier,
) {
    val color = tone.foreground()
    Spacer(
        modifier =
            modifier
                .size(DishSize.statusDot)
                .drawBehind { drawCircle(color = color) },
    )
}

@Composable
fun DishStatusMark(
    mark: DishMarkKind,
    tone: DishTone,
    modifier: Modifier = Modifier,
) {
    val color = tone.foreground()
    when (mark) {
        DishMarkKind.SPINNER -> DishSpinner(color = color, modifier = modifier, size = DishSize.glyphSm)
        DishMarkKind.DOT -> DishStatusDot(tone = tone, modifier = modifier)
        DishMarkKind.RING -> DishRingMark(color = color, modifier = modifier)
        DishMarkKind.TRIANGLE -> DishTriangleMark(color = color, modifier = modifier)
        DishMarkKind.CROSS -> DishCrossMark(color = color, modifier = modifier)
        DishMarkKind.DASH -> DishDashMark(color = color, modifier = modifier)
    }
}

/**
 * Zero-coroutine Canvas radio indicator matching Material 3 radio geometry (`20 dp` outer ring,
 * `10 dp` inner dot when [selected]).
 */
@Composable
fun DishRadioIndicator(
    selected: Boolean,
    activeColor: Color,
    inactiveColor: Color,
    modifier: Modifier = Modifier,
) {
    val ringColor = if (selected) activeColor else inactiveColor
    Spacer(
        modifier =
            modifier
                .size(RADIO_INDICATOR_SIZE)
                .drawWithCache {
                    val strokePx = RADIO_STROKE_WIDTH.toPx()
                    val outerRadius = (size.minDimension - strokePx) / 2f
                    val innerRadius = RADIO_DOT_RADIUS.toPx()
                    val stroke = Stroke(width = strokePx)
                    onDrawBehind {
                        drawCircle(color = ringColor, radius = outerRadius, style = stroke)
                        if (selected) {
                            drawCircle(color = activeColor, radius = innerRadius)
                        }
                    }
                },
    )
}

@Composable
private fun DishRingMark(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Spacer(
        modifier =
            modifier
                .size(DishSize.glyphSm)
                .drawWithCache {
                    val radius = size.minDimension * RING_RADIUS_FRACTION
                    val stroke = Stroke(width = size.minDimension * RING_STROKE_FRACTION)
                    onDrawBehind {
                        drawCircle(color = color, radius = radius, style = stroke)
                    }
                },
    )
}

@Composable
private fun DishTriangleMark(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Spacer(
        modifier =
            modifier
                .size(DishSize.glyphSm)
                .drawWithCache {
                    val path = buildTriangleMarkPath(size)
                    onDrawBehind {
                        drawPath(path = path, color = color)
                    }
                },
    )
}

@Composable
private fun DishCrossMark(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Spacer(
        modifier =
            modifier
                .size(DishSize.glyphSm)
                .drawWithCache {
                    val path = buildCrossMarkPath(size)
                    onDrawBehind {
                        drawPath(path = path, color = color)
                    }
                },
    )
}

@Composable
private fun DishDashMark(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Spacer(
        modifier =
            modifier
                .size(DishSize.glyphSm)
                .drawWithCache {
                    val y = size.height * 0.5f
                    val start = Offset(size.width * DASH_START_FRACTION, y)
                    val end = Offset(size.width * DASH_END_FRACTION, y)
                    val strokePx = size.minDimension * DASH_STROKE_FRACTION
                    onDrawBehind {
                        drawLine(
                            color = color,
                            start = start,
                            end = end,
                            strokeWidth = strokePx,
                            cap = StrokeCap.Round,
                        )
                    }
                },
    )
}

private fun buildTriangleMarkPath(size: Size): Path {
    val sx = size.width / MARK_VIEWPORT_16
    val sy = size.height / MARK_VIEWPORT_16
    return Path().apply {
        fillType = PathFillType.EvenOdd
        moveTo(8f * sx, 1.5f * sy)
        lineTo(15f * sx, 14f * sy)
        lineTo(1f * sx, 14f * sy)
        close()
        addRect(Rect(7.25f * sx, 6f * sy, 8.75f * sx, 9.8f * sy))
        addRect(Rect(7.25f * sx, 11f * sy, 8.75f * sx, 12.5f * sy))
    }
}

private fun buildCrossMarkPath(size: Size): Path {
    val sx = size.width / MARK_VIEWPORT_16
    val sy = size.height / MARK_VIEWPORT_16
    return Path().apply {
        fillType = PathFillType.EvenOdd
        addOval(Rect(1.5f * sx, 1.5f * sy, 14.5f * sx, 14.5f * sy))
        moveTo(5.5f * sx, 4.44f * sy)
        lineTo(8f * sx, 6.94f * sy)
        lineTo(10.5f * sx, 4.44f * sy)
        lineTo(11.56f * sx, 5.5f * sy)
        lineTo(9.06f * sx, 8f * sy)
        lineTo(11.56f * sx, 10.5f * sy)
        lineTo(10.5f * sx, 11.56f * sy)
        lineTo(8f * sx, 9.06f * sy)
        lineTo(5.5f * sx, 11.56f * sy)
        lineTo(4.44f * sx, 10.5f * sy)
        lineTo(6.94f * sx, 8f * sy)
        lineTo(4.44f * sx, 5.5f * sy)
        close()
    }
}

private val RADIO_INDICATOR_SIZE = 20.dp
private val RADIO_STROKE_WIDTH = 2.dp
private val RADIO_DOT_RADIUS = 5.dp
private const val MARK_VIEWPORT_16 = 16f
private const val RING_RADIUS_FRACTION = 3.5f / 14f
private const val RING_STROKE_FRACTION = 1.6f / 14f
private const val DASH_START_FRACTION = 3f / 14f
private const val DASH_END_FRACTION = 11f / 14f
private const val DASH_STROKE_FRACTION = 1.8f / 14f
