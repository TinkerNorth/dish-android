// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.ui.kit.DishArtBitmap
import com.tinkernorth.dish.ui.kit.DishArtFallbackCard
import com.tinkernorth.dish.ui.kit.DishIcon
import com.tinkernorth.dish.ui.kit.DishStatusMark
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.foreground
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun ScreenAllowedSubStatusRow(
    status: DishStatusUi,
    tailMuted: String?,
) {
    val colors = DishTheme.colors
    val wordsColor = if (status.banded) colors.onSurface else status.tone.foreground(colors)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.fillMaxWidth(),
    ) {
        DishStatusMark(mark = status.mark, tone = status.tone)
        val combined = if (tailMuted != null) "${status.label} · $tailMuted" else status.label
        DishText(text = combined, style = DishType.detail, color = wordsColor)
    }
}

@Composable
internal fun PcDetailAppThumbnail(
    app: PcDetailAppRowUi,
    art: DishArtBitmap?,
    glyphColor: Color,
) {
    val thumbW = if (app.isLauncher) PC_APP_LAUNCHER_THUMB_W else PC_APP_POSTER_THUMB_W
    val thumbH = if (app.isLauncher) PC_APP_LAUNCHER_THUMB_H else PC_APP_POSTER_THUMB_H
    when {
        art != null ->
            Image(
                bitmap = art.bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(width = thumbW, height = thumbH).clip(DishShape.chip),
            )
        app.hostId.isNotBlank() && !app.isLauncher ->
            Box(modifier = Modifier.size(width = thumbW, height = thumbH).clip(DishShape.chip)) {
                DishArtFallbackCard(
                    appId = app.id,
                    title = app.name,
                    iconRes = app.iconRes,
                    isLauncher = false,
                    isRunning = app.running,
                )
            }
        else ->
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(width = thumbW, height = thumbH).clip(DishShape.chip).background(DishTheme.colors.surface),
            ) {
                DishIcon(iconRes = app.iconRes, tint = glyphColor, size = DishSize.glyphMd)
            }
    }
}

private val PC_APP_LAUNCHER_THUMB_W = 48.dp
private val PC_APP_LAUNCHER_THUMB_H = 32.dp
private val PC_APP_POSTER_THUMB_W = 32.dp
private val PC_APP_POSTER_THUMB_H = 44.dp
