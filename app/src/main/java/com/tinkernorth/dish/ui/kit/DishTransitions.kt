// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import com.tinkernorth.dish.ui.theme.DishMotion

/**
 * Pure Compose signal for Android's Remove Animations / reduced-motion setting.
 * Provided by screen/activity hosts that hold Android Context access.
 */
val LocalDishReduceMotion = staticCompositionLocalOf { false }

/**
 * Carries active [SharedTransitionScope] + [AnimatedVisibilityScope] into single-pane list and
 * detail containers so outer cards morph cleanly into detail containers when reduced motion is off.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Stable
class DishSharedBoundsScope(
    val sharedTransitionScope: SharedTransitionScope,
    val animatedVisibilityScope: AnimatedVisibilityScope,
)

@OptIn(ExperimentalSharedTransitionApi::class)
val LocalDishSharedBoundsScope = compositionLocalOf<DishSharedBoundsScope?> { null }

/**
 * Applies container-level `sharedBounds` when a [LocalDishSharedBoundsScope] is active and
 * reduced motion is disabled. Never wrap rapidly changing 500 ms telemetry text nodes.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.dishSharedContainerBounds(key: String): Modifier {
    val reduceMotion = LocalDishReduceMotion.current
    val scope = LocalDishSharedBoundsScope.current
    if (reduceMotion || scope == null) return this
    return with(scope.sharedTransitionScope) {
        this@dishSharedContainerBounds.sharedBounds(
            sharedContentState = rememberSharedContentState(key = key),
            animatedVisibilityScope = scope.animatedVisibilityScope,
        )
    }
}

/**
 * Applies `LazyColumn` item placement/appearance animation unless [reduceMotion] is active.
 */
fun Modifier.dishAnimateItem(
    scope: LazyItemScope,
    reduceMotion: Boolean,
): Modifier = if (reduceMotion) this else with(scope) { animateItem() }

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
 * Material 3 Expressive spring-driven transition paired with Dish motion tokens
 * (`DishMotion.FAST_MILLIS` 120 ms, `DishMotion.INSTANT_MILLIS` 80 ms).
 *
 * Forward transitions delay the incoming fade by [DishMotion.INSTANT_MILLIS] so a quick tap inside
 * a scrollable list visibly blooms its Material `press-wash` ripple on the exiting card before the
 * detail view covers it. Spatial slides use Material 3 [MotionScheme.expressive] spring physics.
 * Under reduced motion, all transitions become a 120 ms cross-fade.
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
            slideInHorizontally(animationSpec = ExpressiveDefaultSpatialSpec) {
                it / FORWARD_SLIDE_DIVISOR
            }
    val exit = fadeOut(tween(DishMotion.FAST_MILLIS, easing = DishMotion.accelerate))
    return enter togetherWith exit
}

private fun backwardContentTransform(): ContentTransform {
    val backDelayMs = DishMotion.INSTANT_MILLIS / 2
    val enter =
        fadeIn(tween(DishMotion.NORMAL_MILLIS - backDelayMs, delayMillis = backDelayMs, easing = DishMotion.decelerate)) +
            slideInHorizontally(animationSpec = ExpressiveDefaultSpatialSpec) {
                -it / BACKWARD_SLIDE_DIVISOR
            }
    val exit =
        fadeOut(tween(DishMotion.FAST_MILLIS, easing = DishMotion.accelerate)) +
            slideOutHorizontally(animationSpec = ExpressiveFastSpatialSpec) {
                it / FORWARD_SLIDE_DIVISOR
            }
    return enter togetherWith exit
}

private fun peerContentTransform(): ContentTransform =
    fadeIn(tween(DishMotion.FAST_MILLIS, easing = DishMotion.standard)) togetherWith
        fadeOut(tween(DishMotion.FAST_MILLIS, easing = DishMotion.accelerate))

// Material 3 Expressive spatial spring tokens (dampingRatio = 0.8f, default stiffness = 380f,
// fast stiffness = 800f); material3:1.4.0 stable marks MotionScheme internal so Dish defines the
// identical public Compose SpringSpec constants directly.
private val ExpressiveDefaultSpatialSpec: SpringSpec<IntOffset> =
    spring(dampingRatio = 0.8f, stiffness = 380f)
private val ExpressiveFastSpatialSpec: SpringSpec<IntOffset> =
    spring(dampingRatio = 0.8f, stiffness = 800f)

private const val FORWARD_SLIDE_DIVISOR = 12
private const val BACKWARD_SLIDE_DIVISOR = 16
