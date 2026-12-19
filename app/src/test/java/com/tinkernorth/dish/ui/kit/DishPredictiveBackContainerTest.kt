// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.activity.BackEventCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DishPredictiveBackContainerTest {
    @Test
    fun `zero progress returns identity transform`() {
        val transform =
            computePredictiveBackTransform(
                progress = 0f,
                swipeEdge = BackEventCompat.EDGE_LEFT,
                widthPx = 1000f,
                resist = false,
                reduceMotion = false,
            )
        assertEquals(DishPredictiveBackTransform(), transform)
    }

    @Test
    fun `reduceMotion disables all predictive back geometry even at full drag`() {
        val transform =
            computePredictiveBackTransform(
                progress = 1f,
                swipeEdge = BackEventCompat.EDGE_LEFT,
                widthPx = 1000f,
                resist = false,
                reduceMotion = true,
            )
        assertEquals(DishPredictiveBackTransform(), transform)
    }

    @Test
    fun `left and right swipe edges translate in opposite directions`() {
        val left =
            computePredictiveBackTransform(
                progress = 1f,
                swipeEdge = BackEventCompat.EDGE_LEFT,
                widthPx = 1000f,
                resist = false,
                reduceMotion = false,
            )
        val right =
            computePredictiveBackTransform(
                progress = 1f,
                swipeEdge = BackEventCompat.EDGE_RIGHT,
                widthPx = 1000f,
                resist = false,
                reduceMotion = false,
            )
        assertEquals(1f - MAX_SCALE_DROP, left.scale, 1e-5f)
        assertEquals(1000f * MAX_TRANSLATION_FRACTION, left.translationX, 1e-4f)
        assertEquals(-1000f * MAX_TRANSLATION_FRACTION, right.translationX, 1e-4f)
        assertEquals(1f - MAX_ALPHA_DROP, left.alpha, 1e-5f)
        assertEquals(MAX_CORNER_RADIUS_DP, left.cornerRadiusDp, 1e-5f)
    }

    @Test
    fun `resist mode applies exact quarter-scale damping for dirty binding drafts`() {
        val normal =
            computePredictiveBackTransform(
                progress = 0.8f,
                swipeEdge = BackEventCompat.EDGE_LEFT,
                widthPx = 1000f,
                resist = false,
                reduceMotion = false,
            )
        val resisted =
            computePredictiveBackTransform(
                progress = 0.8f,
                swipeEdge = BackEventCompat.EDGE_LEFT,
                widthPx = 1000f,
                resist = true,
                reduceMotion = false,
            )
        assertEquals(normal.translationX * DIRTY_RESIST_FACTOR, resisted.translationX, 1e-4f)
        assertEquals(normal.cornerRadiusDp * DIRTY_RESIST_FACTOR, resisted.cornerRadiusDp, 1e-4f)
        assertTrue(resisted.scale > normal.scale)
        assertTrue(resisted.alpha > normal.alpha)
    }

    @Test
    fun `out-of-range progress and negative width clamp safely`() {
        val over =
            computePredictiveBackTransform(
                progress = 2.5f,
                swipeEdge = BackEventCompat.EDGE_LEFT,
                widthPx = -500f,
                resist = false,
                reduceMotion = false,
            )
        val under =
            computePredictiveBackTransform(
                progress = -0.3f,
                swipeEdge = BackEventCompat.EDGE_RIGHT,
                widthPx = 1000f,
                resist = false,
                reduceMotion = false,
            )
        assertEquals(0f, over.translationX, 1e-5f)
        assertEquals(1f - MAX_SCALE_DROP, over.scale, 1e-5f)
        assertEquals(DishPredictiveBackTransform(), under)
    }

    @Test
    fun `quantized predictive-back corner shape lookup returns cached instances without per-frame allocation`() {
        val a = predictiveBackCornerShape(12f)
        val b = predictiveBackCornerShape(12f)
        val clampedHigh = predictiveBackCornerShape(99f)
        val clampedMax = predictiveBackCornerShape(MAX_CORNER_RADIUS_DP)
        assertTrue(a === b)
        assertTrue(clampedHigh === clampedMax)
    }
}
