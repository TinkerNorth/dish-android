// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PlayAutoBindContext
import com.tinkernorth.dish.core.model.SeparateScreenReason
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishModalBottomSheet
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.LocalDishModalGuard
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.TV_HALO_GUTTER
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.requestFocusWithRetry
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Immutable
data class MultiStreamJoinPromptUi(
    val connectionId: String,
    val pcName: String,
    val appId: String,
    val appName: String,
    val activeDisplayId: String,
    val activeViewerCount: Int,
    val canCreateVirtual: Boolean,
    val isAdmin: Boolean,
    val virtualLimitError: String? = null,
    val fallbackDisplayId: String? = null,
    val separateScreenReason: SeparateScreenReason? = null,
    val isBusy: Boolean = false,
    val bindContext: PlayAutoBindContext = PlayAutoBindContext(pcName, emptyList(), 0, 0),
)

@Immutable
data class TvTakeoverPromptUi(
    val connectionId: String,
    val pcName: String,
    val appId: String,
    val currentPlaceLabel: String,
    val bindContext: PlayAutoBindContext = PlayAutoBindContext(pcName, emptyList(), 0, 0),
)

/**
 * Protocol v8 multi-stream join sheet: non-technical choice between joining the active screen,
 * opening an independent virtual screen (when VDD capacity exists), or taking over (Admin only).
 */
@Composable
internal fun MultiStreamJoinSheet(
    ui: MultiStreamJoinPromptUi,
    onWatchTogether: () -> Unit,
    onCreateVirtualScreen: () -> Unit,
    onTakeOver: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (LocalIsTelevision.current) {
        TvMultiStreamJoinDrawer(
            ui = ui,
            onWatchTogether = onWatchTogether,
            onCreateVirtualScreen = onCreateVirtualScreen,
            onTakeOver = onTakeOver,
            onDismiss = onDismiss,
        )
        return
    }
    DishModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = DishTheme.colors.surfaceFloating,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = DishSpace.s8, vertical = DishSpace.s4),
        ) {
            DishEyebrow(text = ui.pcName)
            DishText(
                text = stringResource(id = R.string.multistream_join_title),
                style = DishType.title,
                color = DishTheme.colors.onSurface,
            )
            MultiStreamJoinBody(
                ui = ui,
                primaryFocus = null,
                onWatchTogether = onWatchTogether,
                onCreateVirtualScreen = onCreateVirtualScreen,
                onTakeOver = onTakeOver,
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                DishTextButton(text = stringResource(id = R.string.dish_cancel), onClick = onDismiss)
            }
            Spacer(modifier = Modifier.height(DishSpace.s4))
        }
    }
}

@Composable
private fun TvMultiStreamJoinDrawer(
    ui: MultiStreamJoinPromptUi,
    onWatchTogether: () -> Unit,
    onCreateVirtualScreen: () -> Unit,
    onTakeOver: () -> Unit,
    onDismiss: () -> Unit,
) {
    LocalDishModalGuard.current()
    BackHandler(enabled = true, onBack = onDismiss)
    val colors = DishTheme.colors
    val primaryFocus = remember { FocusRequester() }
    val scrimInteraction = remember { MutableInteractionSource() }
    val panelInteraction = remember { MutableInteractionSource() }
    LaunchedEffect(ui.connectionId) { primaryFocus.requestFocusWithRetry() }
    Box(modifier = Modifier.fillMaxSize().background(colors.scrim)) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .clickable(interactionSource = scrimInteraction, indication = null, onClick = onDismiss),
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier =
                Modifier
                    .align(Alignment.CenterEnd)
                    .width(DishLayout.tvDrawerWidth)
                    .fillMaxHeight()
                    .padding(TV_HALO_GUTTER)
                    .clip(DishShape.card)
                    .drawDishSurface(DishShape.card, colors.surfaceFloating, colors.outline)
                    .clickable(interactionSource = panelInteraction, indication = null, onClick = ::noopJoinDrawerClick)
                    .focusGroup()
                    .verticalScroll(rememberScrollState())
                    .padding(DishSpace.s6),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    DishEyebrow(text = ui.pcName)
                    DishText(
                        text = stringResource(id = R.string.multistream_join_title),
                        style = DishType.heading,
                        color = colors.onSurface,
                    )
                }
                DishTextButton(text = stringResource(id = R.string.dish_cancel), onClick = onDismiss)
            }
            MultiStreamJoinBody(
                ui = ui,
                primaryFocus = primaryFocus,
                onWatchTogether = onWatchTogether,
                onCreateVirtualScreen = onCreateVirtualScreen,
                onTakeOver = onTakeOver,
            )
        }
    }
}

@Composable
private fun MultiStreamJoinBody(
    ui: MultiStreamJoinPromptUi,
    primaryFocus: FocusRequester?,
    onWatchTogether: () -> Unit,
    onCreateVirtualScreen: () -> Unit,
    onTakeOver: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s4)) {
        if (ui.virtualLimitError != null) {
            DishCard(bandTone = DishTone.WARNING) {
                DishText(text = ui.virtualLimitError, style = DishType.detail, color = DishTheme.colors.onSurface)
                Spacer(modifier = Modifier.height(DishSpace.s3))
                DishPrimaryButton(
                    text = stringResource(id = R.string.multistream_watch_active_instead),
                    enabled = !ui.isBusy,
                    onClick = onWatchTogether,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        MultiStreamJoinTogetherCard(
            enabled = !ui.isBusy,
            primaryFocus = primaryFocus,
            onWatchTogether = onWatchTogether,
        )
        if (ui.canCreateVirtual) {
            MultiStreamVirtualOptionCard(enabled = !ui.isBusy, onClick = onCreateVirtualScreen)
        } else {
            MultiStreamVddGuidanceLine(pcName = ui.pcName, reason = ui.separateScreenReason)
        }
        if (ui.isAdmin) {
            DishSecondaryButton(
                text = stringResource(id = R.string.dish_take_over),
                enabled = !ui.isBusy,
                onClick = onTakeOver,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun MultiStreamJoinTogetherCard(
    enabled: Boolean,
    primaryFocus: FocusRequester?,
    onWatchTogether: () -> Unit,
) {
    val buttonModifier =
        if (primaryFocus != null) Modifier.fillMaxWidth().focusRequester(primaryFocus) else Modifier.fillMaxWidth()
    DishCard {
        DishText(
            text = stringResource(id = R.string.multistream_join_together),
            style = DishType.heading,
            color = DishTheme.colors.onSurface,
        )
        Spacer(modifier = Modifier.height(DishSpace.s2))
        DishText(
            text = stringResource(id = R.string.multistream_join_together_body),
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
        Spacer(modifier = Modifier.height(DishSpace.s4))
        DishPrimaryButton(
            text = stringResource(id = R.string.multistream_join_together),
            enabled = enabled,
            onClick = onWatchTogether,
            modifier = buttonModifier,
        )
    }
}

@Composable
private fun MultiStreamVddGuidanceLine(
    pcName: String,
    reason: SeparateScreenReason?,
) {
    val guidanceRes =
        when (reason) {
            SeparateScreenReason.DRIVER_OUTDATED -> R.string.dish_multi_stream_vdd_outdated
            SeparateScreenReason.DRIVER_NOT_INSTALLED -> R.string.dish_multi_stream_vdd_missing
            else -> return
        }
    DishText(
        text = stringResource(id = guidanceRes, pcName),
        style = DishType.caption,
        color = DishTheme.colors.muted,
    )
}

@Composable
private fun MultiStreamVirtualOptionCard(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    DishCard {
        DishText(
            text = stringResource(id = R.string.multistream_join_virtual),
            style = DishType.heading,
            color = DishTheme.colors.onSurface,
        )
        Spacer(modifier = Modifier.height(DishSpace.s2))
        DishText(
            text = stringResource(id = R.string.multistream_join_virtual_body),
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
        Spacer(modifier = Modifier.height(DishSpace.s2))
        DishText(
            text = stringResource(id = R.string.multistream_windows_focus_note),
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
        Spacer(modifier = Modifier.height(DishSpace.s4))
        DishTonalButton(
            text = stringResource(id = R.string.multistream_join_virtual),
            enabled = enabled,
            onClick = onClick,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * Confirmation dialog preventing silent stream theft on single-stream v6/v7 hosts (AND-P1-4).
 */
@Composable
internal fun TvTakeoverConfirmDialog(
    prompt: TvTakeoverPromptUi,
    onConfirmTakeOver: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            DishText(
                text = stringResource(id = R.string.dish_tv_takeover_title, prompt.currentPlaceLabel),
                style = DishType.heading,
            )
        },
        text = {
            DishText(
                text = stringResource(id = R.string.dish_tv_takeover_body, prompt.pcName, prompt.currentPlaceLabel),
                style = DishType.detail,
                color = DishTheme.colors.muted,
            )
        },
        confirmButton = {
            DishTextButton(
                text = stringResource(id = R.string.dish_take_over),
                contentColor = DishTheme.colors.primary,
                onClick = onConfirmTakeOver,
            )
        },
        dismissButton = {
            DishTextButton(
                text = stringResource(id = R.string.dish_cancel),
                onClick = onDismiss,
            )
        },
    )
}

private fun noopJoinDrawerClick() = Unit
