// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.theme.DishShadows
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
fun DishApplyOverlay(
    message: String,
    modifier: Modifier = Modifier,
    cancelLabel: String? = null,
    onCancel: (() -> Unit)? = null,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier
                .fillMaxSize()
                .background(DishTheme.colors.scrim),
    ) {
        Surface(
            shape = DishShape.dialog,
            color = DishTheme.colors.surface,
            border = BorderStroke(1.dp, DishTheme.colors.outline),
            modifier = Modifier.padding(DishSpace.s12),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(DishSpace.s6),
                modifier = Modifier.padding(DishSpace.s12),
            ) {
                CircularProgressIndicator(color = DishTheme.colors.primary)
                Text(
                    text = message,
                    style = DishType.heading,
                    color = DishTheme.colors.onSurface,
                )
                if (cancelLabel != null && onCancel != null) {
                    TextButton(onClick = onCancel) {
                        Text(text = cancelLabel)
                    }
                }
            }
        }
    }
}

@Composable
fun DishBlockerCard(
    title: String,
    body: String,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
    tone: DishTone = DishTone.WARNING,
    @DrawableRes iconRes: Int = R.drawable.ic_warning,
) {
    DishCard(
        bandTone = tone,
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s6),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = null,
                tint = tone.foreground(),
                modifier = Modifier.size(DishSize.glyphMd),
            )
            Column(
                verticalArrangement = Arrangement.spacedBy(DishSpace.s2),
                modifier = Modifier.weight(1f),
            ) {
                Text(text = title, style = DishType.heading, color = DishTheme.colors.onSurface)
                Text(text = body, style = DishType.detail, color = DishTheme.colors.muted)
            }
        }
        if (actionLabel.isNotBlank()) {
            Row(
                horizontalArrangement = Arrangement.End,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = DishSpace.s6),
            ) {
                Button(onClick = onAction) {
                    Text(text = actionLabel)
                }
            }
        }
    }
}

@Composable
fun DishErrorBanner(
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier =
            modifier
                .fillMaxWidth()
                .clip(DishShape.control)
                .background(DishTheme.colors.errorFill)
                .border(1.dp, DishTheme.colors.error, DishShape.control)
                .padding(horizontal = DishSpace.s6, vertical = DishSpace.s4),
    ) {
        Icon(
            painter = painterResource(id = R.drawable.ic_warning),
            contentDescription = null,
            tint = DishTheme.colors.error,
            modifier = Modifier.size(DishSize.glyphSm),
        )
        Text(
            text = message,
            style = DishType.detail,
            color = DishTheme.colors.error,
            modifier = Modifier.weight(1f),
        )
        if (actionLabel != null && onAction != null) {
            TextButton(onClick = onAction) {
                Text(text = actionLabel, color = DishTheme.colors.error)
            }
        }
    }
}

@Composable
fun DishCallout(
    message: String,
    modifier: Modifier = Modifier,
    tone: DishTone = DishTone.PRIMARY,
    @DrawableRes iconRes: Int = R.drawable.ic_lock_callout,
) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier =
            modifier
                .fillMaxWidth()
                .clip(DishShape.control)
                .background(tone.fill())
                .padding(horizontal = DishSpace.s6, vertical = DishSpace.s4),
    ) {
        Icon(
            painter = painterResource(id = iconRes),
            contentDescription = null,
            tint = tone.foreground(),
            modifier = Modifier.size(DishSize.glyphSm),
        )
        Text(
            text = message,
            style = DishType.detail,
            color = DishTheme.colors.onSurface,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
fun DishToastHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
) {
    SnackbarHost(
        hostState = hostState,
        modifier = modifier,
    ) { data ->
        val actionLabel = data.visuals.actionLabel
        val floatingElevation = DishShadows.floatingDark.offsetY
        Surface(
            shape = DishShape.dialog,
            color = DishTheme.colors.surfaceDim,
            contentColor = DishTheme.colors.onSurface,
            border = BorderStroke(1.dp, DishTheme.colors.outlineStrong),
            shadowElevation = floatingElevation,
            tonalElevation = floatingElevation,
            modifier = Modifier.padding(horizontal = DishSpace.s6, vertical = DishSpace.s4),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
                modifier = Modifier.padding(horizontal = DishSpace.s6, vertical = DishSpace.s4),
            ) {
                Text(
                    text = data.visuals.message,
                    style = DishType.detail,
                    color = DishTheme.colors.onSurface,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (actionLabel != null) {
                    TextButton(onClick = { data.performAction() }) {
                        Text(text = actionLabel, color = DishTheme.colors.primary)
                    }
                }
            }
        }
    }
}
