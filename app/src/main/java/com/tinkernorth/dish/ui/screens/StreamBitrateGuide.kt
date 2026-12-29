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
        if (!isMoonlight) {
            DishTextButton(
                text =
                    stringResource(
                        id = if (guideExpanded) R.string.stream_bitrate_guide_hide else R.string.stream_bitrate_guide_show,
                    ),
                onClick = onToggleGuide,
            )
            if (guideExpanded) {
                Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2), modifier = Modifier.fillMaxWidth()) {
                    DishText(text = stringResource(R.string.stream_bitrate_guide_auto), style = DishType.caption, color = colors.muted)
                    DishText(text = stringResource(R.string.stream_bitrate_guide_low), style = DishType.caption, color = colors.muted)
                    DishText(text = stringResource(R.string.stream_bitrate_guide_mid), style = DishType.caption, color = colors.muted)
                    DishText(text = stringResource(R.string.stream_bitrate_guide_high), style = DishType.caption, color = colors.muted)
                    DishText(text = stringResource(R.string.stream_bitrate_guide_ultra), style = DishType.caption, color = colors.muted)
                }
            }
        }
    }
}
