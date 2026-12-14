// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.compositionLocalOf
import com.tinkernorth.dish.ui.theme.DishMotion

/**
 * Pure Compose signal for Android's Remove Animations / reduced-motion setting.
 * Provided by screen/activity hosts that hold Android Context access.
 */
val LocalDishReduceMotion = compositionLocalOf { false }

/**
 * Classifies a list/detail selection transition. Null -> non-null drills forward into detail,
 * non-null -> null returns backward to the list, and equal/id-to-id switches use peer fade.
 */
fun classifyListDetailTransition(
    fromId: String?,
    toId: String?,
): DishTransitionDirection =
    when {
        fromId == null && toId != null -> DishTransitionDirection.FORWARD
        fromId != null && toId == null -> DishTransitionDirection.BACKWARD
        else -> DishTransitionDirection.PEER
    }

/**
 * Classifies a top-level shell place switch. Moving from Home into a detail view drills forward
 * so the tapped Home card stays visible briefly for its Material press-wash ripple.
 */
fun classifyShellPlaceTransition(
    leavingHome: Boolean,
    enteringDetail: Boolean,
): DishTransitionDirection =
    if (leavingHome && enteringDetail) {
        DishTransitionDirection.FORWARD
    } else {
        DishTransitionDirection.PEER
    }

/**
 * Dish motion-token transition (`DishMotion.FAST_MILLIS` 120 ms, `DishMotion.NORMAL_MILLIS` 250 ms,
 * `DishMotion.INSTANT_MILLIS` 80 ms).
 *
 * Forward transitions delay the incoming fade by [DishMotion.INSTANT_MILLIS] so a quick tap inside
 * a scrollable list visibly blooms its Material `press-wash` ripple on the exiting card before the
 * detail view covers it. Under reduced motion, all transitions become a 120 ms cross-fade.
 */
fun dishContentTransform(
    direction: DishTransitionDirection,
    reduceMotion: Boolean,
): ContentTransform =
    when {
        reduceMotion -> reducedMotionTransform()
        direction == DishTransitionDirection.FORWARD -> forwardContentTransform()
        direction == DishTransitionDirection.BACKWARD -> backwardContentTransform()
        else -> peerContentTransform()
    }

private fun reducedMotionTransform(): ContentTransform =
    fadeIn(tween(durationMillis = DishMotion.FAST_MILLIS)) togetherWith
        fadeOut(tween(durationMillis = DishMotion.FAST_MILLIS))

private fun forwardContentTransform(): ContentTransform {
    val enterFadeMs = DishMotion.NORMAL_MILLIS - DishMotion.INSTANT_MILLIS
    val enter =
        fadeIn(tween(enterFadeMs, delayMillis = DishMotion.INSTANT_MILLIS, easing = DishMotion.decelerate)) +
            slideInHorizontally(tween(DishMotion.NORMAL_MILLIS, easing = DishMotion.decelerate)) {
                it / FORWARD_SLIDE_DIVISOR
            }
    val exit = fadeOut(tween(DishMotion.FAST_MILLIS, easing = DishMotion.accelerate))
    return enter togetherWith exit
}

private fun backwardContentTransform(): ContentTransform {
    val backDelayMs = DishMotion.INSTANT_MILLIS / 2
    val enter =
        fadeIn(tween(DishMotion.NORMAL_MILLIS - backDelayMs, delayMillis = backDelayMs, easing = DishMotion.decelerate)) +
            slideInHorizontally(tween(DishMotion.NORMAL_MILLIS, easing = DishMotion.decelerate)) {
                -it / BACKWARD_SLIDE_DIVISOR
            }
    val exit =
        fadeOut(tween(DishMotion.FAST_MILLIS, easing = DishMotion.accelerate)) +
            slideOutHorizontally(tween(DishMotion.FAST_MILLIS, easing = DishMotion.accelerate)) {
                it / FORWARD_SLIDE_DIVISOR
            }
    return enter togetherWith exit
}

private fun peerContentTransform(): ContentTransform =
    fadeIn(tween(DishMotion.FAST_MILLIS, easing = DishMotion.standard)) togetherWith
        fadeOut(tween(DishMotion.FAST_MILLIS, easing = DishMotion.accelerate))

private const val FORWARD_SLIDE_DIVISOR = 12
private const val BACKWARD_SLIDE_DIVISOR = 16
