// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.progressSemantics
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusEnterExitScope
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.dialog
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import com.tinkernorth.dish.ui.theme.dishFloatingShadow

@Composable
internal fun DishLinearIndeterminateBar(
    label: String,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s2),
        modifier = modifier.progressSemantics(),
    ) {
        DishText(
            text = label,
            style = DishType.caption,
            color = DishTheme.colors.mutedStrong,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
        DishLinearIndeterminateBar()
    }
}

@Composable
fun DishApplyOverlay(
    message: String,
    modifier: Modifier = Modifier,
    cancelLabel: String? = null,
    onCancel: (() -> Unit)? = null,
) {
    val colors = DishTheme.colors
    val hasCancel = cancelLabel != null && onCancel != null
    val overlayFocusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        overlayFocusRequester.requestFocus()
    }
    val cardFocusModifier = if (hasCancel) Modifier else Modifier.focusable()
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier
                .fillMaxSize()
                .background(colors.scrim)
                .dishConsumeAllPointers()
                .semantics {
                    isTraversalGroup = true
                    dialog()
                }.focusRequester(overlayFocusRequester)
                .focusProperties {
                    onExit = FocusEnterExitScope::cancelFocusChange
                }.focusGroup(),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(DishSpace.s6),
            modifier =
                Modifier
                    .padding(DishSpace.s12)
                    .then(cardFocusModifier)
                    .drawDishSurface(
                        shape = DishShape.dialog,
                        fillColor = colors.surface,
                        borderColor = colors.outline,
                    ).padding(DishSpace.s12),
        ) {
            DishSpinner(
                color = colors.primary,
                size = APPLY_SPINNER_SIZE,
                strokeWidth = APPLY_SPINNER_STROKE,
            )
            DishText(
                text = message,
                style = DishType.heading,
                color = colors.onSurface,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (cancelLabel != null && onCancel != null) {
                DishTextButton(text = cancelLabel, onClick = onCancel)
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
    val colors = DishTheme.colors
    DishCard(
        bandTone = tone,
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s6),
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishIcon(
                iconRes = iconRes,
                tint = tone.foreground(colors),
                size = DishSize.glyphMd,
            )
            Column(
                verticalArrangement = Arrangement.spacedBy(DishSpace.s2),
                modifier = Modifier.weight(1f),
            ) {
                DishText(text = title, style = DishType.heading, color = colors.onSurface)
                DishText(text = body, style = DishType.detail, color = colors.muted)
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
                DishPrimaryButton(text = actionLabel, onClick = onAction)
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
    val colors = DishTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier =
            modifier
                .fillMaxWidth()
                .drawDishSurface(
                    shape = DishShape.control,
                    fillColor = colors.errorFill,
                    borderColor = colors.error,
                ).padding(horizontal = DishSpace.s6, vertical = DishSpace.s4),
    ) {
        DishIcon(
            iconRes = R.drawable.ic_warning,
            tint = colors.error,
            size = DishSize.glyphSm,
        )
        DishText(
            text = message,
            style = DishType.detail,
            color = colors.error,
            modifier = Modifier.weight(1f),
        )
        if (actionLabel != null && onAction != null) {
            DishTextButton(
                text = actionLabel,
                contentColor = colors.error,
                onClick = onAction,
            )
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
    val colors = DishTheme.colors
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier =
            modifier
                .fillMaxWidth()
                .drawDishSurface(
                    shape = DishShape.control,
                    fillColor = tone.fill(colors),
                ).padding(horizontal = DishSpace.s6, vertical = DishSpace.s4),
    ) {
        DishIcon(
            iconRes = iconRes,
            tint = tone.foreground(colors),
            size = DishSize.glyphSm,
        )
        DishText(
            text = message,
            style = DishType.detail,
            color = colors.onSurface,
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
        val colors = DishTheme.colors
        val floatingShadow = dishFloatingShadow(colors)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier =
                Modifier
                    .padding(horizontal = DishSpace.s6, vertical = DishSpace.s4)
                    .shadow(
                        elevation = floatingShadow.offsetY,
                        shape = DishShape.dialog,
                        clip = false,
                        ambientColor = floatingShadow.color,
                        spotColor = floatingShadow.color,
                    ).drawDishSurface(
                        shape = DishShape.dialog,
                        fillColor = colors.surfaceDim,
                        borderColor = colors.outlineStrong,
                    ).padding(horizontal = DishSpace.s6, vertical = DishSpace.s4),
        ) {
            DishText(
                text = data.visuals.message,
                style = DishType.detail,
                color = colors.onSurface,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (actionLabel != null) {
                DishTextButton(
                    text = actionLabel,
                    onClick = { data.performAction() },
                )
            }
        }
    }
}

private val APPLY_SPINNER_SIZE = 36.dp
private val APPLY_SPINNER_STROKE = 3.dp
