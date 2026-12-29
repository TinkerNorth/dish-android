// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Composable
internal fun PcDetailConfirmDialogs(
    ui: PcDetailUi,
    confirmSleep: Boolean,
    confirmForget: Boolean,
    onDismissSleep: () -> Unit,
    onDismissForget: () -> Unit,
    onIntent: (PcDetailIntent) -> Unit,
) {
    if (confirmSleep) {
        ConfirmSleepPcDialog(
            pcName = ui.name,
            onDismiss = onDismissSleep,
            onConfirm = {
                closeAndInvoke(dismiss = onDismissSleep, action = { onIntent(PcDetailIntent.SleepPc) })
            },
        )
    }
    if (confirmForget) {
        val boundNames = remember(ui.boundControllerNames) { ui.boundControllerNames.toDishList() }
        ConfirmForgetPcDialog(
            pcName = ui.name,
            boundControllerNames = boundNames,
            alsoStopsTvNote = ui.forgetAlsoStopsTvNote,
            onDismiss = onDismissForget,
            onConfirm = {
                closeAndInvoke(dismiss = onDismissForget, action = { onIntent(PcDetailIntent.ForgetConfirmed) })
            },
        )
    }
}

@Composable
internal fun BindControllerPickerDialog(
    prompt: PendingBindControllerPicker,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            DishText(
                text = stringResource(id = R.string.pc_detail_bind_controller_title, prompt.pcName),
                style = DishType.heading,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2)) {
                prompt.options.forEach { option ->
                    key(option.slotId) {
                        PcBoundControllerRow(
                            controller = PcBoundControllerUi(slotId = option.slotId, name = option.name, detail = option.detail),
                            onOpen = { onSelect(option.slotId) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            DishTextButton(
                text = stringResource(id = R.string.dish_cancel),
                onClick = onDismiss,
            )
        },
    )
}

@Composable
internal fun ConfirmForgetPcDialog(
    pcName: String,
    boundControllerNames: DishList<String>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    alsoStopsTvNote: String? = null,
) {
    val baseBody =
        if (boundControllerNames.isEmpty()) {
            stringResource(id = R.string.pc_forget_confirm_body_plain, pcName)
        } else {
            stringResource(
                id = R.string.pc_forget_confirm_body_bound,
                pcName,
                boundControllerNames.joinToString(separator = ", "),
            )
        }
    val body = if (alsoStopsTvNote != null) "$baseBody\n\n$alsoStopsTvNote" else baseBody
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DishText(text = stringResource(id = R.string.pc_forget_confirm_title, pcName), style = DishType.heading) },
        text = { DishText(text = body, style = DishType.detail) },
        confirmButton = {
            DishTextButton(
                text = stringResource(id = R.string.dish_forget),
                contentColor = DishTheme.colors.error,
                onClick = onConfirm,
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
