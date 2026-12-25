// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCallout
import com.tinkernorth.dish.ui.kit.DishDivider
import com.tinkernorth.dish.ui.kit.DishErrorBanner
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishPinCells
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishSlotText
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.DishTvPinPicker
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.TV_PIN_LENGTH
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.TV_SAFE_VERTICAL
import com.tinkernorth.dish.ui.kit.TvPinFocusRequesters
import com.tinkernorth.dish.ui.kit.TvPinPickerState
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishBoundedSheetHeight
import com.tinkernorth.dish.ui.kit.dishIsolateSheetScroll
import com.tinkernorth.dish.ui.kit.dishReject
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import kotlinx.coroutines.delay
import java.util.Locale

@Immutable
data class PairingSheetUi(
    val pcName: String,
    val clientPin: String,
    val deviceName: String,
    val pathBExpiresAtElapsedMs: Long?,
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
 * Dual-path Satellite pairing sheet (D-68, D-80 Law 4):
 * - Capped to `sheetMaxWidth` (`560 dp`) with scrollable body and single-applied
 *   `statusBars(Horizontal) | navigationBars | displayCutout | ime` insets.
 * - Switches to a side-by-side 2-column layout (`Path A | Path B`) in phone landscape
 *   (`CompactHeight && width >= 600 dp`) so both paths stay visible above the keyboard.
 * - Retains typed PIN and device-name draft across rotation and theme changes, and drives the
 *   1 Hz Path B approval countdown inside a dedicated leaf composable from `pathBExpiresAtElapsedMs`.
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
    if (LocalIsTelevision.current) {
        TvPairingCardDialog(
            ui = ui,
            onSubmitPin = onSubmitPin,
            onRetryApproval = onRetryApproval,
            onDismiss = onDismiss,
        )
        return
    }
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = PAIRING_SHEET_ENABLED_VALUES,
        )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetMaxWidth = DishLayout.sheetMaxWidth,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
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
private fun TvPairingCardDialog(
    ui: PairingSheetUi,
    onSubmitPin: (String) -> Unit,
    onRetryApproval: () -> Unit,
    onDismiss: () -> Unit,
) {
    var pinState by remember(ui.pcName) { mutableStateOf(TvPinPickerState()) }
    val cellRequesters = remember { TvPinFocusRequesters() }
    val tryAgainRequester = remember { FocusRequester() }
    val cancelRequester = remember { FocusRequester() }
    var remainingSec by remember(ui.pathBExpiresAtElapsedMs, ui.awaitingApproval) {
        mutableIntStateOf(
            if (ui.awaitingApproval) {
                remainingPairingSeconds(ui.pathBExpiresAtElapsedMs, SystemClock.elapsedRealtime())
            } else {
                0
            },
        )
    }

    LaunchedEffect(ui.pathBExpiresAtElapsedMs, ui.awaitingApproval) {
        if (!ui.awaitingApproval || ui.pathBExpiresAtElapsedMs == null) {
            remainingSec = 0
            return@LaunchedEffect
        }
        while (true) {
            val next = remainingPairingSeconds(ui.pathBExpiresAtElapsedMs, SystemClock.elapsedRealtime())
            remainingSec = next
            if (next <= 0) break
            delay(PAIRING_COUNTDOWN_TICK_MS)
        }
    }

    LaunchedEffect(ui.wrongPinCount) {
        if (ui.wrongPinCount > 0) {
            pinState = TvPinPickerState()
            requestFocusQuietly(cellRequesters[0])
        }
    }

    val tryAgainVisible = !ui.awaitingApproval || remainingSec <= 0
    val moveBackToCells =
        remember(cellRequesters, pinState.activeCell) {
            TvPairingUpToCellsHandler(cellRequesters, pinState.activeCell)
        }
    val colors = DishTheme.colors
    val dividerColor = colors.outlineSubtle
    val spokenCode = remember(ui.clientPin) { ui.clientPin.toCharArray().joinToString(separator = ", ") }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = TV_SAFE_HORIZONTAL, vertical = TV_SAFE_VERTICAL),
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(DishSpace.s8),
                modifier =
                    Modifier
                        .widthIn(max = TV_PAIRING_CARD_MAX_WIDTH)
                        .fillMaxWidth()
                        .drawDishSurface(
                            shape = DishShape.card,
                            fillColor = colors.surface,
                            borderColor = colors.outline,
                            borderWidth = 1.dp,
                        ).padding(DishSpace.s12),
            ) {
                PairingModalHeader(pcName = ui.pcName)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(DishSpace.s12),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .drawBehind {
                                drawLine(
                                    color = dividerColor,
                                    start = Offset(size.width / 2f, 0f),
                                    end = Offset(size.width / 2f, size.height),
                                    strokeWidth = 1.dp.toPx(),
                                )
                            },
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
                        modifier = Modifier.weight(1f),
                    ) {
                        DishEyebrow(text = stringResource(id = R.string.dish_enter_the_pin_from_the_pc))
                        DishTvPinPicker(
                            state = pinState,
                            onStateChange = { pinState = it },
                            onSubmit = onSubmitPin,
                            onMoveFocusPastEnd = { focusControlAfterPinCells(tryAgainVisible, tryAgainRequester, cancelRequester) },
                            enabled = !ui.submittingPin,
                            isError = ui.errorMessage != null,
                            cellFocusRequesters = cellRequesters,
                        )
                        if (ui.errorMessage != null) {
                            DishErrorBanner(message = ui.errorMessage)
                        }
                        if (ui.wrongPinCount >= WRONG_PIN_ROTATION_THRESHOLD) {
                            DishCallout(
                                message = stringResource(id = R.string.pair_sheet_pin_rotated_hint),
                                tone = DishTone.WARNING,
                            )
                        }
                    }
                    Column(
                        verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
                        modifier = Modifier.weight(1f),
                    ) {
                        DishEyebrow(text = stringResource(id = R.string.pair_sheet_confirm_on_pc_eyebrow))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            DishText(
                                text = ui.clientPin,
                                style = DishType.numeric,
                                color = colors.primary,
                                modifier = Modifier.semantics { contentDescription = spokenCode },
                            )
                            if (tryAgainVisible) {
                                DishTextButton(
                                    text = stringResource(id = R.string.dish_try_again),
                                    onClick = onRetryApproval,
                                    modifier =
                                        Modifier
                                            .focusRequester(tryAgainRequester)
                                            .onPreviewKeyEvent(moveBackToCells::handle),
                                )
                            } else {
                                DishText(
                                    text = formatPairingCountdown(remainingSec),
                                    style = DishType.monoDetail,
                                    color = colors.muted,
                                )
                            }
                        }
                        DishText(
                            text = stringResource(id = R.string.dish_confirm_code_on_the_pc),
                            style = DishType.detail,
                            color = colors.muted,
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    DishText(
                        text = stringResource(id = R.string.pair_sheet_device_name_shown, ui.deviceName),
                        style = DishType.caption,
                        color = colors.muted,
                        modifier = Modifier.weight(1f),
                    )
                    DishSecondaryButton(
                        text = stringResource(id = R.string.dish_cancel),
                        onClick = onDismiss,
                        modifier =
                            Modifier
                                .focusRequester(cancelRequester)
                                .onPreviewKeyEvent(moveBackToCells::handle),
                    )
                }
            }
        }
    }
}

private fun focusControlAfterPinCells(
    tryAgainVisible: Boolean,
    tryAgainRequester: FocusRequester,
    cancelRequester: FocusRequester,
) {
    val nextRequester = if (tryAgainVisible) tryAgainRequester else cancelRequester
    requestFocusQuietly(nextRequester)
}

private class TvPairingUpToCellsHandler(
    private val cellRequesters: TvPinFocusRequesters,
    private val activeCell: Int,
) {
    fun handle(event: KeyEvent): Boolean {
        if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp) {
            requestFocusQuietly(cellRequesters[activeCell.coerceIn(0, TV_PIN_LENGTH - 1)])
            return true
        }
        return false
    }
}

@Composable
private fun PairingModalBody(
    ui: PairingSheetUi,
    onSubmitPin: (String) -> Unit,
    onRetryApproval: () -> Unit,
    onSaveDeviceName: (String) -> Unit,
) {
    val sideBySide = currentDishWindowMetrics().supportsSideBySidePairing
    val sheetInsets =
        WindowInsets.statusBars
            .only(WindowInsetsSides.Horizontal)
            .union(WindowInsets.navigationBars)
            .union(WindowInsets.displayCutout)
            .union(WindowInsets.ime)
    val scrollState = rememberScrollState()
    val haptics = LocalHapticFeedback.current

    LaunchedEffect(ui.wrongPinCount, ui.errorMessage) {
        if (ui.wrongPinCount > 0 || ui.errorMessage != null) haptics.dishReject()
    }

    var typedPin by rememberSaveable(ui.pcName) { mutableStateOf("") }
    var editingName by rememberSaveable { mutableStateOf(false) }
    var draftName by rememberSaveable(ui.deviceName) { mutableStateOf(ui.deviceName) }

    Column(
        verticalArrangement = Arrangement.spacedBy(if (sideBySide) DishSpace.s4 else DishSpace.s6),
        modifier =
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(sheetInsets)
                .dishBoundedSheetHeight()
                .dishIsolateSheetScroll(
                    enabled = { scrollState.canScrollForward || scrollState.canScrollBackward },
                ).verticalScroll(scrollState)
                .padding(
                    horizontal = if (sideBySide) DishSpace.s8 else DishSpace.s10,
                    vertical = if (sideBySide) DishSpace.s4 else DishSpace.s6,
                ),
    ) {
        PairingModalHeader(pcName = ui.pcName)
        PairingPathsSection(
            sideBySide = sideBySide,
            ui = ui,
            typedPin = typedPin,
            onPinChange = { typedPin = it },
            onSubmitPin = onSubmitPin,
            onRetryApproval = onRetryApproval,
        )
        PairingDeviceNameRow(
            deviceName = ui.deviceName,
            editing = editingName,
            draftName = draftName,
            onDraftChange = { draftName = it },
            onStartEdit = { editingName = true },
            onSave = { saveDeviceNameDraft(draftName, onSaveDeviceName) { editingName = false } },
        )
        Spacer(modifier = Modifier.height(DishSpace.s2))
    }
}

@Composable
private fun PairingModalHeader(pcName: String) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s1)) {
        DishText(
            text = stringResource(id = R.string.pair_dialog_title),
            style = DishType.heading,
            color = DishTheme.colors.onSurface,
        )
        DishText(
            text = stringResource(id = R.string.pair_sheet_subtitle, pcName),
            style = DishType.detail,
            color = DishTheme.colors.muted,
        )
    }
}

@Composable
private fun PairingPathsSection(
    sideBySide: Boolean,
    ui: PairingSheetUi,
    typedPin: String,
    onPinChange: (String) -> Unit,
    onSubmitPin: (String) -> Unit,
    onRetryApproval: () -> Unit,
) {
    if (sideBySide) {
        val dividerColor = DishTheme.colors.outlineSubtle
        Row(
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s12),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        drawLine(
                            color = dividerColor,
                            start = Offset(size.width / 2f, 0f),
                            end = Offset(size.width / 2f, size.height),
                            strokeWidth = 1.dp.toPx(),
                        )
                    },
        ) {
            Column(modifier = Modifier.weight(1f)) {
                PairingPathASection(
                    typedPin = typedPin,
                    submitting = ui.submittingPin,
                    wrongPinCount = ui.wrongPinCount,
                    errorMessage = ui.errorMessage,
                    onPinChange = onPinChange,
                    onSubmitPin = onSubmitPin,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                PairingPathBCard(
                    clientPin = ui.clientPin,
                    expiresAtElapsedMs = ui.pathBExpiresAtElapsedMs,
                    awaitingApproval = ui.awaitingApproval,
                    onRetryApproval = onRetryApproval,
                )
            }
        }
    } else {
        PairingPathBCard(
            clientPin = ui.clientPin,
            expiresAtElapsedMs = ui.pathBExpiresAtElapsedMs,
            awaitingApproval = ui.awaitingApproval,
            onRetryApproval = onRetryApproval,
        )
        DishDivider()
        PairingPathASection(
            typedPin = typedPin,
            submitting = ui.submittingPin,
            wrongPinCount = ui.wrongPinCount,
            errorMessage = ui.errorMessage,
            onPinChange = onPinChange,
            onSubmitPin = onSubmitPin,
        )
    }
}

@Composable
private fun PairingPathBCard(
    clientPin: String,
    expiresAtElapsedMs: Long?,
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
            DishText(
                text = clientPin,
                style = DishType.numeric,
                color = DishTheme.colors.primary,
            )
            PairingApprovalCountdownLeaf(
                expiresAtElapsedMs = expiresAtElapsedMs,
                awaitingApproval = awaitingApproval,
                onRetryApproval = onRetryApproval,
            )
        }
        DishText(
            text = stringResource(id = R.string.dish_confirm_code_on_the_pc),
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
    }
}

@Composable
private fun PairingApprovalCountdownLeaf(
    expiresAtElapsedMs: Long?,
    awaitingApproval: Boolean,
    onRetryApproval: () -> Unit,
) {
    var remainingSec by remember(expiresAtElapsedMs, awaitingApproval) {
        mutableIntStateOf(
            if (awaitingApproval) {
                remainingPairingSeconds(expiresAtElapsedMs, SystemClock.elapsedRealtime())
            } else {
                0
            },
        )
    }
    LaunchedEffect(expiresAtElapsedMs, awaitingApproval) {
        if (!awaitingApproval || expiresAtElapsedMs == null) {
            remainingSec = 0
            return@LaunchedEffect
        }
        while (true) {
            val next = remainingPairingSeconds(expiresAtElapsedMs, SystemClock.elapsedRealtime())
            remainingSec = next
            if (next <= 0) break
            delay(PAIRING_COUNTDOWN_TICK_MS)
        }
    }
    if (awaitingApproval && remainingSec > 0) {
        DishText(
            text = formatPairingCountdown(remainingSec),
            style = DishType.monoDetail,
            color = DishTheme.colors.muted,
        )
    } else {
        DishTextButton(
            text = stringResource(id = R.string.dish_try_again),
            onClick = onRetryApproval,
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
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onSave() }),
                label = { DishSlotText(text = stringResource(id = R.string.settings_device_name_label)) },
                modifier = Modifier.weight(1f),
            )
            DishPrimaryButton(
                text = stringResource(id = R.string.action_save),
                onClick = onSave,
            )
        }
    } else {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishText(
                text = stringResource(id = R.string.pair_sheet_device_name_shown, deviceName),
                style = DishType.caption,
                color = DishTheme.colors.muted,
                modifier = Modifier.weight(1f),
            )
            DishTextButton(
                text = stringResource(id = R.string.action_rename),
                onClick = onStartEdit,
            )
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

@OptIn(ExperimentalMaterial3Api::class)
private val PAIRING_SHEET_ENABLED_VALUES = setOf(SheetValue.Hidden, SheetValue.Expanded)
private const val PAIRING_COUNTDOWN_TICK_MS = 1_000L
private const val SECONDS_PER_MINUTE = 60
private const val WRONG_PIN_ROTATION_THRESHOLD = 3
private val TV_PAIRING_CARD_MAX_WIDTH = 720.dp
