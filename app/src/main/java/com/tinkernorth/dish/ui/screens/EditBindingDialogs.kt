// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.theme.DishTheme

@Composable
internal fun ConfirmStreamingUnbindDialog(
    controllerName: String,
    hostName: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(id = R.string.unbind_streaming_title)) },
        text = { Text(text = stringResource(id = R.string.unbind_streaming_body, controllerName, hostName)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = stringResource(id = R.string.dish_unbind), color = DishTheme.colors.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(id = R.string.dish_cancel))
            }
        },
    )
}

@Composable
internal fun UnifiedDiscardDraftDialog(
    onStay: () -> Unit,
    onDiscard: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onStay,
        title = { Text(text = stringResource(id = R.string.binding_discard_title)) },
        text = { Text(text = stringResource(id = R.string.binding_discard_body)) },
        confirmButton = {
            TextButton(onClick = onDiscard) {
                Text(text = stringResource(id = R.string.action_discard), color = DishTheme.colors.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onStay) {
                Text(text = stringResource(id = R.string.action_keep_editing))
            }
        },
    )
}
