// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun HostPipelineAndPictureSubsections(
    hostPipelineSummary: String?,
    softwareEncodingNote: String?,
    pictureFigures: String?,
    livePictureSection: (@Composable () -> Unit)? = null,
) {
    if (hostPipelineSummary != null) {
        Spacer(modifier = Modifier.height(DishSpace.s6))
        HostPipelineSubsection(summary = hostPipelineSummary, softwareEncodingNote = softwareEncodingNote)
    }
    if (livePictureSection != null) {
        livePictureSection()
    } else if (pictureFigures != null) {
        Spacer(modifier = Modifier.height(DishSpace.s6))
        PictureSubsection(figures = pictureFigures)
    }
}

@Composable
private fun HostPipelineSubsection(
    summary: String,
    softwareEncodingNote: String?,
) {
    val colors = DishTheme.colors
    DishEyebrow(text = stringResource(id = R.string.dish_host_pipeline))
    Spacer(modifier = Modifier.height(DishSpace.s2))
    DishText(text = summary, style = DishType.detail, color = colors.onSurface)
    if (softwareEncodingNote != null) {
        Spacer(modifier = Modifier.height(DishSpace.s2))
        DishText(text = softwareEncodingNote, style = DishType.caption, color = colors.muted)
    }
}

@Composable
internal fun PictureSubsection(figures: String) {
    DishEyebrow(text = stringResource(id = R.string.dish_picture))
    Spacer(modifier = Modifier.height(DishSpace.s2))
    DishText(text = figures, style = DishType.mono, color = DishTheme.colors.onSurface)
}
