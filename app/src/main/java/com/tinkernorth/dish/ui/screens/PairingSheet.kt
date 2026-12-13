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
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCallout
import com.tinkernorth.dish.ui.kit.DishErrorBanner
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishPinCells
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import com.tinkernorth.dish.ui.theme.dishTabular
import java.util.Locale

@Immutable
data class PairingSheetUi(
    val pcName: String,
    val clientPin: String,
    val deviceName: String,
    val pathBRemainingSec: Int,
    val awaitingApproval: Boolean,
    val submittingPin: Boolean,
    val wrongPinCount: Int,
    val errorMessage: String? = null,
)

@Immutable
enum class AddHostTargetKind {
    SATELLITE,
    MOONLIGHT,
}

/**
 * Dual-path Satellite pairing sheet (D-68):
 * - Path A: 4 discrete PIN cells via [DishPinCells] with auto-submit on digit 4 and 3-wrong-PIN
 *   rotation hint.
 * - Path B: concurrent live `m:ss` countdown showing this device's confirmation PIN + retry trigger.
 * - Inline device rename backed by [com.tinkernorth.dish.source.store.DeviceNameStore].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairingModalSheet(
    ui: PairingSheetUi,
    onSubmitPin: (String) -> Unit,
    onRetryApproval: () -> Unit,
    onSaveDeviceName: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = DishTheme.colors.surface,
    ) {
        PairingModalBody(
            ui = ui,
            onSubmitPin = onSubmitPin,
            onRetryApproval = onRetryApproval,
            onSaveDeviceName = onSaveDeviceName,
        )
    }
}

@Composable
private fun PairingModalBody(
    ui: PairingSheetUi,
    onSubmitPin: (String) -> Unit,
    onRetryApproval: () -> Unit,
    onSaveDeviceName: (String) -> Unit,
) {
    var typedPin by remember(ui.pcName) { mutableStateOf("") }
    var editingName by remember { mutableStateOf(false) }
    var draftName by remember(ui.deviceName) { mutableStateOf(ui.deviceName) }

    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s6),
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = DishSpace.s10, vertical = DishSpace.s6),
    ) {
        Text(text = stringResource(id = R.string.pair_dialog_title), style = DishType.heading, color = DishTheme.colors.onSurface)
        Text(text = stringResource(id = R.string.pair_sheet_subtitle, ui.pcName), style = DishType.detail, color = DishTheme.colors.muted)
        PairingPathBCard(
            clientPin = ui.clientPin,
            remainingSec = ui.pathBRemainingSec,
            awaitingApproval = ui.awaitingApproval,
            onRetryApproval = onRetryApproval,
        )
        HorizontalDivider(color = DishTheme.colors.outlineSubtle)
        PairingPathASection(
            typedPin = typedPin,
            submitting = ui.submittingPin,
            wrongPinCount = ui.wrongPinCount,
            errorMessage = ui.errorMessage,
            onPinChange = { typedPin = it },
            onSubmitPin = onSubmitPin,
        )
        PairingDeviceNameRow(
            deviceName = ui.deviceName,
            editing = editingName,
            draftName = draftName,
            onDraftChange = { draftName = it },
            onStartEdit = { editingName = true },
            onSave = { saveDeviceNameDraft(draft = draftName, onSave = onSaveDeviceName, closeEditor = { editingName = false }) },
        )
        Spacer(modifier = Modifier.height(DishSpace.s4))
    }
}

@Composable
private fun PairingPathBCard(
    clientPin: String,
    remainingSec: Int,
    awaitingApproval: Boolean,
    onRetryApproval: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s3)) {
        DishEyebrow(text = stringResource(id = R.string.pair_sheet_confirm_on_pc_eyebrow))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = clientPin,
                style = DishType.numeric.dishTabular(),
                color = DishTheme.colors.primary,
            )
            if (awaitingApproval && remainingSec > 0) {
                Text(
                    text = formatPairingCountdown(remainingSec),
                    style = DishType.monoDetail.dishTabular(),
                    color = DishTheme.colors.muted,
                )
            } else {
                TextButton(onClick = onRetryApproval) {
                    Text(text = stringResource(id = R.string.dish_try_again), color = DishTheme.colors.primary)
                }
            }
        }
        Text(
            text = stringResource(id = R.string.dish_confirm_code_on_the_pc),
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
    }
}

@Composable
private fun PairingPathASection(
    typedPin: String,
    submitting: Boolean,
    wrongPinCount: Int,
    errorMessage: String?,
    onPinChange: (String) -> Unit,
    onSubmitPin: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s4)) {
        DishEyebrow(text = stringResource(id = R.string.dish_enter_the_pin_from_the_pc))
        DishPinCells(
            value = typedPin,
            onValueChange = onPinChange,
            onComplete = onSubmitPin,
            enabled = !submitting,
            isError = errorMessage != null,
        )
        if (errorMessage != null) {
            DishErrorBanner(message = errorMessage)
        }
        if (wrongPinCount >= WRONG_PIN_ROTATION_THRESHOLD) {
            DishCallout(
                message = stringResource(id = R.string.pair_sheet_pin_rotated_hint),
                tone = DishTone.WARNING,
            )
        }
    }
}

@Composable
private fun PairingDeviceNameRow(
    deviceName: String,
    editing: Boolean,
    draftName: String,
    onDraftChange: (String) -> Unit,
    onStartEdit: () -> Unit,
    onSave: () -> Unit,
) {
    if (editing) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
            modifier = Modifier.fillMaxWidth(),
        ) {
            OutlinedTextField(
                value = draftName,
                onValueChange = onDraftChange,
                singleLine = true,
                label = { Text(text = stringResource(id = R.string.settings_device_name_label)) },
                modifier = Modifier.weight(1f),
            )
            Button(onClick = onSave) {
                Text(text = stringResource(id = R.string.action_save))
            }
        }
    } else {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = stringResource(id = R.string.pair_sheet_device_name_shown, deviceName),
                style = DishType.caption,
                color = DishTheme.colors.muted,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onStartEdit) {
                Text(text = stringResource(id = R.string.action_rename), color = DishTheme.colors.primary)
            }
        }
    }
}

private fun saveDeviceNameDraft(
    draft: String,
    onSave: (String) -> Unit,
    closeEditor: () -> Unit,
) {
    onSave(draft)
    closeEditor()
}

internal fun formatPairingCountdown(remainingSec: Int): String {
    val clamped = remainingSec.coerceAtLeast(0)
    val mins = clamped / SECONDS_PER_MINUTE
    val secs = clamped % SECONDS_PER_MINUTE
    return String.format(Locale.ROOT, "%d:%02d", mins, secs)
}

private const val SECONDS_PER_MINUTE = 60
private const val WRONG_PIN_ROTATION_THRESHOLD = 3
