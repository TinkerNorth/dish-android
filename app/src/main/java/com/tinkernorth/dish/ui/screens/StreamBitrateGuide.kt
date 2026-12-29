// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.STREAM_BITRATE_AUTO_MBPS
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun bitrateExplanationText(ui: StreamSettingsEditorUi): String {
    val mbps = ui.effective.bitrateMbps
    if (ui.capabilities.isMoonlight) {
        return if (mbps <= STREAM_BITRATE_AUTO_MBPS) {
            stringResource(id = R.string.stream_bitrate_explain_auto_moonlight)
        } else {
            stringResource(id = R.string.stream_bitrate_explain_moonlight_manual, mbps)
        }
    }
    if (mbps <= STREAM_BITRATE_AUTO_MBPS) {
        val est =
            estimateSatelliteAutoBitrateRange(
                width = ui.resolvedWidth,
                height = ui.resolvedHeight,
                fps = ui.resolvedRefreshHz,
                codec = ui.effective.codec,
                av1Supported = ui.capabilities.av1Supported,
                hevcSupported = ui.capabilities.hevcSupported,
            )
        return stringResource(
            id = R.string.stream_bitrate_explain_auto_satellite,
            est.ceilingMbps,
            est.startMbps,
            est.width,
            est.height,
            est.fps,
        )
    }
    val presetRes =
        when (mbps) {
            5 -> R.string.stream_bitrate_explain_cap_5
            10 -> R.string.stream_bitrate_explain_cap_10
            20 -> R.string.stream_bitrate_explain_cap_20
            35 -> R.string.stream_bitrate_explain_cap_35
            50 -> R.string.stream_bitrate_explain_cap_50
            80 -> R.string.stream_bitrate_explain_cap_80
            100 -> R.string.stream_bitrate_explain_cap_100
            150 -> R.string.stream_bitrate_explain_cap_150
            200 -> R.string.stream_bitrate_explain_cap_200
            250 -> R.string.stream_bitrate_explain_cap_250
            else -> null
        }
    return if (presetRes != null) {
        stringResource(id = presetRes)
    } else {
        stringResource(id = R.string.stream_bitrate_explain_cap_custom, mbps)
    }
}

@Composable
internal fun BitrateExplanationPanel(
    explanation: String,
    guideExpanded: Boolean,
    isMoonlight: Boolean,
    onToggleGuide: () -> Unit,
) {
    val colors = DishTheme.colors
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s2),
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(DishShape.control)
                .drawDishSurface(DishShape.control, colors.surfaceDim, colors.outlineSubtle)
                .padding(DishSpace.s4),
    ) {
        DishText(text = explanation, style = DishType.detail, color = colors.onSurface)
        DishTextButton(
            text =
                stringResource(
                    id = if (guideExpanded) R.string.stream_bitrate_guide_hide else R.string.stream_bitrate_guide_show,
                ),
            onClick = onToggleGuide,
        )
        if (guideExpanded) {
            Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
                for (tierRes in BITRATE_GUIDE_TIER_RES) {
                    DishText(text = stringResource(tierRes), style = DishType.caption, color = colors.muted)
                }
                if (!isMoonlight) {
                    DishText(
                        text = stringResource(R.string.dish_bitrate_satellite_cap_note),
                        style = DishType.caption,
                        color = colors.muted,
                    )
                }
            }
        }
    }
}

internal val BITRATE_GUIDE_TIER_RES: List<Int> =
    listOf(
        R.string.dish_bitrate_tier_auto,
        R.string.dish_bitrate_tier_5,
        R.string.dish_bitrate_tier_10,
        R.string.dish_bitrate_tier_20,
        R.string.dish_bitrate_tier_35,
        R.string.dish_bitrate_tier_50,
        R.string.dish_bitrate_tier_80,
        R.string.dish_bitrate_tier_100,
        R.string.dish_bitrate_tier_150,
        R.string.dish_bitrate_tier_200,
        R.string.dish_bitrate_tier_250,
    )
