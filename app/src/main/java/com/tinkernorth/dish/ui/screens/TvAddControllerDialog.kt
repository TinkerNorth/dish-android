// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishIcon
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.TV_SAFE_VERTICAL
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.requestFocusWithRetry
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * 10-foot Android TV Add Controller dialog replacing touch-only `SetupInputActivity` on TV (D-108):
 * offers live USB controller detection, TV Bluetooth accessory pairing, and phone co-op guidance.
 */
@Composable
internal fun TvAddControllerDialog(
    connectedUsbCount: Int,
    onOpenBluetoothAccessoryPairing: () -> Unit,
    onDismiss: () -> Unit,
) {
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { firstFocus.requestFocusWithRetry() }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BackHandler(enabled = true, onBack = onDismiss)
        TvAddControllerDialogBody(
            connectedUsbCount = connectedUsbCount,
            firstFocus = firstFocus,
            onOpenBluetoothAccessoryPairing = onOpenBluetoothAccessoryPairing,
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun TvAddControllerDialogBody(
    connectedUsbCount: Int,
    firstFocus: FocusRequester,
    onOpenBluetoothAccessoryPairing: () -> Unit,
    onDismiss: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.padding(horizontal = TV_SAFE_HORIZONTAL, vertical = TV_SAFE_VERTICAL),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier =
                Modifier
                    .widthIn(max = TV_ADD_CONTROLLER_MAX_WIDTH)
                    .fillMaxWidth()
                    .drawDishSurface(
                        shape = DishShape.dialog,
                        fillColor = DishTheme.colors.surfaceFloating,
                        borderColor = DishTheme.colors.outline,
                    ).padding(DishSpace.s8),
        ) {
            DishEyebrow(text = stringResource(id = R.string.dish_add_a_controller))
            DishText(
                text = stringResource(id = R.string.dish_tv_add_controller_title),
                style = DishType.title,
                color = DishTheme.colors.onSurface,
            )
            TvAddControllerOptionRow(
                iconRes = R.drawable.ic_gamepad,
                title = stringResource(id = R.string.dish_tv_add_usb_title),
                body =
                    if (connectedUsbCount > 0) {
                        pluralStringResource(id = R.plurals.dish_tv_add_usb_detected, count = connectedUsbCount, connectedUsbCount)
                    } else {
                        stringResource(id = R.string.dish_tv_add_usb_body)
                    },
                onClick = onDismiss,
                modifier = Modifier.focusRequester(firstFocus),
            )
            TvAddControllerOptionRow(
                iconRes = R.drawable.ic_bluetooth,
                title = stringResource(id = R.string.dish_tv_add_bt_title),
                body = stringResource(id = R.string.dish_tv_add_bt_body),
                onClick = onOpenBluetoothAccessoryPairing,
            )
            TvAddControllerOptionRow(
                iconRes = R.drawable.ic_phone,
                title = stringResource(id = R.string.dish_tv_add_phone_title),
                body = stringResource(id = R.string.dish_tv_add_phone_body),
                onClick = onDismiss,
            )
            DishSecondaryButton(
                text = stringResource(id = R.string.dish_close),
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.End),
            )
        }
    }
}

@Composable
private fun TvAddControllerOptionRow(
    iconRes: Int,
    title: String,
    body: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    DishCard(onClick = onClick, modifier = modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishIcon(iconRes = iconRes, tint = DishTheme.colors.primary, size = DishSize.glyphMd)
            Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s1), modifier = Modifier.weight(1f)) {
                DishText(text = title, style = DishType.heading, color = DishTheme.colors.onSurface)
                DishText(text = body, style = DishType.detail, color = DishTheme.colors.muted)
            }
        }
    }
}

private val TV_ADD_CONTROLLER_MAX_WIDTH = 640.dp
