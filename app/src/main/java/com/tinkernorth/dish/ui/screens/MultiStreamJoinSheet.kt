// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.theme.DishLayout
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
    val isBusy: Boolean = false,
)

@Immutable
data class TvTakeoverPromptUi(
    val connectionId: String,
    val pcName: String,
    val appId: String,
    val currentPlaceLabel: String,
)

/**
 * Protocol v8 multi-stream join sheet: non-technical choice between joining the active screen,
 * opening an independent virtual screen (when VDD capacity exists), or taking over (Admin only).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MultiStreamJoinSheet(
    ui: MultiStreamJoinPromptUi,
    onWatchTogether: () -> Unit,
    onCreateVirtualScreen: () -> Unit,
    onTakeOver: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (LocalIsTelevision.current) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { DishText(text = stringResource(id = R.string.multistream_join_title), style = DishType.heading) },
            text = {
                MultiStreamJoinBody(
                    ui = ui,
                    onWatchTogether = onWatchTogether,
                    onCreateVirtualScreen = onCreateVirtualScreen,
                    onTakeOver = onTakeOver,
                )
            },
            confirmButton = {
                DishTextButton(text = stringResource(id = R.string.dish_cancel), onClick = onDismiss)
            },
        )
        return
    }
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = JOIN_SHEET_VALUES,
        )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetMaxWidth = DishLayout.sheetMaxWidth,
        containerColor = DishTheme.colors.surfaceFloating,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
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
private fun MultiStreamJoinBody(
    ui: MultiStreamJoinPromptUi,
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
                enabled = !ui.isBusy,
                onClick = onWatchTogether,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (ui.canCreateVirtual) {
            MultiStreamVirtualOptionCard(enabled = !ui.isBusy, onClick = onCreateVirtualScreen)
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

@OptIn(ExperimentalMaterial3Api::class)
private val JOIN_SHEET_VALUES = setOf(SheetValue.Hidden, SheetValue.Expanded)
