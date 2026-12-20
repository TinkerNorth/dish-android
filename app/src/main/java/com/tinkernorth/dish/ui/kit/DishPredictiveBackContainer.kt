// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.theme.DishMotion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Computes finger-tracked predictive-back geometry from [progress] (`0..1`), [swipeEdge], and
 * container [widthPx]. Applies damped `0.25x` resistance when [resist] is true (dirty binding
 * draft) and disables all motion geometry under [reduceMotion].
 */
fun computePredictiveBackTransform(
    progress: Float,
    swipeEdge: Int,
    widthPx: Float,
    resist: Boolean,
    reduceMotion: Boolean,
): DishPredictiveBackTransform {
    if (reduceMotion) return IdentityTransform
    val clamped = progress.coerceIn(0f, 1f)
    if (clamped <= 0f) return IdentityTransform
    val effective = clamped * if (resist) DIRTY_RESIST_FACTOR else 1f
    val direction = if (swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
    return DishPredictiveBackTransform(
        scale = 1f - effective * MAX_SCALE_DROP,
        translationX = direction * effective * widthPx.coerceAtLeast(0f) * MAX_TRANSLATION_FRACTION,
        alpha = 1f - effective * MAX_ALPHA_DROP,
        cornerRadiusDp = effective * MAX_CORNER_RADIUS_DP,
    )
}

/**
 * Returns a pre-allocated quantized [RoundedCornerShape] for [cornerRadiusDp] in `0.5 dp` steps so
 * `Modifier.graphicsLayer` performs zero `RoundedCornerShape` allocations per gesture frame.
 */
internal fun predictiveBackCornerShape(cornerRadiusDp: Float): Shape {
    val step = (cornerRadiusDp * CORNER_STEPS_PER_DP).roundToInt().coerceIn(0, PredictiveBackCornerShapes.lastIndex)
    return PredictiveBackCornerShapes[step]
}

/**
 * Live finger-tracked [PredictiveBackHandler] container (K-5).
 * Reads gesture progress strictly inside [Modifier.graphicsLayer] so active drags trigger
 * zero recompositions and zero shape allocations per frame, and animates smoothly back to rest
 * on gesture cancel or resisted commit.
 */
@Composable
fun DishPredictiveBackContainer(
    enabled: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    resist: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val reduceMotion = LocalDishReduceMotion.current
    val settleScope = rememberCoroutineScope()
    val gestureState = remember { PredictiveBackGestureState() }

    PredictiveBackHandler(enabled = enabled) { backEvents ->
        gestureState.cancelSettle()
        try {
            backEvents.collect(gestureState::update)
            onBack()
            gestureState.launchSettleToRest(scope = settleScope, reduceMotion = reduceMotion)
        } catch (cancelled: CancellationException) {
            gestureState.launchSettleToRest(scope = settleScope, reduceMotion = reduceMotion)
            throw cancelled
        }
    }

    Box(
        modifier =
            modifier.graphicsLayer {
                val transform =
                    computePredictiveBackTransform(
                        progress = gestureState.progress,
                        swipeEdge = gestureState.swipeEdge,
                        widthPx = size.width,
                        resist = resist,
                        reduceMotion = reduceMotion,
                    )
                scaleX = transform.scale
                scaleY = transform.scale
                translationX = transform.translationX
                alpha = transform.alpha
                if (transform.cornerRadiusDp > 0f) {
                    shape = predictiveBackCornerShape(transform.cornerRadiusDp)
                    clip = true
                } else {
                    clip = false
                }
            },
        content = content,
    )
}

@Stable
private class PredictiveBackGestureState {
    private val progressAnim = Animatable(0f)
    private var settleJob: Job? = null

    val progress: Float get() = progressAnim.value
    var swipeEdge: Int by mutableIntStateOf(BackEventCompat.EDGE_LEFT)

    suspend fun update(event: BackEventCompat) {
        swipeEdge = event.swipeEdge
        progressAnim.snapTo(event.progress)
    }

    fun cancelSettle() {
        settleJob?.cancel()
        settleJob = null
    }

    fun launchSettleToRest(
        scope: CoroutineScope,
        reduceMotion: Boolean,
    ) {
        settleJob?.cancel()
        settleJob =
            scope.launch {
                if (reduceMotion || progressAnim.value <= 0f) {
                    progressAnim.snapTo(0f)
                } else {
                    progressAnim.animateTo(
                        targetValue = 0f,
                        animationSpec = PredictiveBackSettleSpec,
                    )
                }
            }
    }
}

private val IdentityTransform = DishPredictiveBackTransform()
private val PredictiveBackSettleSpec = tween<Float>(durationMillis = DishMotion.FAST_MILLIS, easing = DishMotion.decelerate)

private const val CORNER_STEPS_PER_DP = 2
internal const val DIRTY_RESIST_FACTOR = 0.25f
internal const val MAX_SCALE_DROP = 0.08f
internal const val MAX_TRANSLATION_FRACTION = 0.06f
internal const val MAX_ALPHA_DROP = 0.14f
internal const val MAX_CORNER_RADIUS_DP = 24f

private val PredictiveBackCornerShapes: Array<RoundedCornerShape> =
    Array((MAX_CORNER_RADIUS_DP * CORNER_STEPS_PER_DP).toInt() + 1) { step ->
        RoundedCornerShape((step.toFloat() / CORNER_STEPS_PER_DP).dp)
    }
