// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.HybridPreset
import com.tinkernorth.dish.core.model.MAX_PAD_OVERLAY_OPACITY
import com.tinkernorth.dish.core.model.MAX_PAD_OVERLAY_SCALE
import com.tinkernorth.dish.core.model.MIN_PAD_OVERLAY_OPACITY
import com.tinkernorth.dish.core.model.MIN_PAD_OVERLAY_SCALE
import com.tinkernorth.dish.core.model.PlayControlPreferences
import com.tinkernorth.dish.core.model.StickBehavior
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.theme.DishPlayPill
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayInlineArrangeInspectorBar(
    prefs: PlayControlPreferences,
    callbacks: PlayArrangeCallbacks,
    modifier: Modifier = Modifier,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier =
            modifier
                .fillMaxWidth()
                .drawDishSurface(
                    shape = DishShape.card,
                    fillColor = DishPlayPill.surface,
                    borderColor = DishPlayPill.border,
                ).padding(DishSpace.s5),
    ) {
        PlayArrangeOpacityRow(opacity = prefs.padOverlayOpacity, onSetOpacity = callbacks.onSetOpacity)
        PlayArrangeScaleRow(scale = prefs.padOverlayScale, onSetScale = callbacks.onSetScale)
        PlayArrangeToggleRow(prefs = prefs, callbacks = callbacks)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayArrangeScaleRow(
    scale: Float,
    onSetScale: (Float) -> Unit,
) {
    val scalePct = (scale * 100f).toInt()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.fillMaxWidth(),
    ) {
        DishText(
            text = stringResource(R.string.dish_pad_scale_pct, scalePct),
            style = DishType.caption,
            color = DishTheme.colors.onSurface,
        )
        val sliderState =
            remember {
                SliderState(value = scale, trackRange = MIN_PAD_OVERLAY_SCALE..MAX_PAD_OVERLAY_SCALE)
            }
        sliderState.value = scale
        Slider(state = sliderState, onValueChange = onSetScale, modifier = Modifier.weight(1f))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayArrangeOpacityRow(
    opacity: Float,
    onSetOpacity: (Float) -> Unit,
) {
    val opacityPct = (opacity * 100f).toInt()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.fillMaxWidth(),
    ) {
        DishText(
            text = stringResource(R.string.play_pad_opacity_pct, opacityPct),
            style = DishType.caption,
            color = DishTheme.colors.onSurface,
        )
        val sliderState =
            remember {
                SliderState(value = opacity, trackRange = MIN_PAD_OVERLAY_OPACITY..MAX_PAD_OVERLAY_OPACITY)
            }
        sliderState.value = opacity
        Slider(state = sliderState, onValueChange = onSetOpacity, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun PlayArrangeToggleRow(
    prefs: PlayControlPreferences,
    callbacks: PlayArrangeCallbacks,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s2),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
    ) {
        val isFloating = prefs.stickBehavior == StickBehavior.FLOATING_TETHERED
        PlayModeChip(stringResource(R.string.play_stick_floating), isFloating) {
            callbacks.onSetStickBehavior(StickBehavior.FLOATING_TETHERED)
        }
        PlayModeChip(stringResource(R.string.play_stick_fixed), !isFloating) {
            callbacks.onSetStickBehavior(StickBehavior.FIXED_ANCHORED)
        }
        PlayModeChip(stringResource(R.string.play_pad_haptics), prefs.padHapticsEnabled) {
            callbacks.onSetHaptics(!prefs.padHapticsEnabled)
        }
        val isLeftOnly = prefs.hybridPreset == HybridPreset.LEFT_STICK_PLUS_MOUSE
        PlayModeChip(stringResource(R.string.play_hybrid_left_stick), isLeftOnly) {
            val next = if (isLeftOnly) HybridPreset.FULL_PAD_PLUS_MOUSE else HybridPreset.LEFT_STICK_PLUS_MOUSE
            callbacks.onSetHybridPreset(next)
        }
        Spacer(modifier = Modifier.width(DishSpace.s2))
        DishSecondaryButton(text = stringResource(R.string.dish_reset), onClick = callbacks.onResetOverlayDefaults)
        DishPrimaryButton(text = stringResource(R.string.dish_done), onClick = callbacks.onFinishArranging)
    }
}
