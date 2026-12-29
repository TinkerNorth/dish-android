// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.qr.encodeQrCode
import com.tinkernorth.dish.ui.kit.DishCallout
import com.tinkernorth.dish.ui.kit.DishErrorBanner
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.DishTvPinPicker
import com.tinkernorth.dish.ui.kit.TV_PIN_LENGTH
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.TV_SAFE_VERTICAL
import com.tinkernorth.dish.ui.kit.TvPinFocusRequesters
import com.tinkernorth.dish.ui.kit.TvPinPickerState
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.requestFocusQuietly
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import kotlinx.coroutines.delay
import java.net.URLEncoder
import kotlin.math.floor

@Composable
internal fun TvPairingCardDialog(
    ui: PairingSheetUi,
    onSubmitPin: (String) -> Unit,
    onRetryApproval: () -> Unit,
    onDismiss: () -> Unit,
) {
    var pinState by remember(ui.pcName) { mutableStateOf(TvPinPickerState()) }
    val cellRequesters = remember { TvPinFocusRequesters() }
    val tryAgainRequester = remember { FocusRequester() }
    val cancelRequester = remember { FocusRequester() }
    val remainingSec = rememberTvPairingCountdown(ui.pathBExpiresAtElapsedMs, ui.awaitingApproval)

    LaunchedEffect(ui.wrongPinCount) {
        if (ui.wrongPinCount > 0) {
            pinState = TvPinPickerState()
            cellRequesters[0].requestFocusQuietly()
        }
    }

    val tryAgainVisible = !ui.awaitingApproval || remainingSec <= 0
    val moveBackToCells =
        remember(cellRequesters, pinState.activeCell) {
            TvPairingUpHandler(preferredTarget = null, cellRequesters = cellRequesters, activeCell = pinState.activeCell)
        }
    val moveUpFromCancel =
        remember(tryAgainVisible, tryAgainRequester, cellRequesters, pinState.activeCell) {
            TvPairingUpHandler(
                preferredTarget = if (tryAgainVisible) tryAgainRequester else null,
                cellRequesters = cellRequesters,
                activeCell = pinState.activeCell,
            )
        }

    val focusPlan =
        remember(cellRequesters, tryAgainRequester, cancelRequester, moveBackToCells, moveUpFromCancel) {
            TvPairingFocusPlan(
                cellRequesters = cellRequesters,
                tryAgainRequester = tryAgainRequester,
                cancelRequester = cancelRequester,
                moveUpFromTryAgain = moveBackToCells,
                moveUpFromCancel = moveUpFromCancel,
            )
        }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BackHandler(enabled = true, onBack = onDismiss)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = TV_SAFE_HORIZONTAL, vertical = TV_SAFE_VERTICAL),
        ) {
            TvPairingCardSurface(
                ui = ui,
                pinState = pinState,
                onPinStateChange = { pinState = it },
                remainingSec = remainingSec,
                tryAgainVisible = tryAgainVisible,
                focusPlan = focusPlan,
                onSubmitPin = onSubmitPin,
                onRetryApproval = onRetryApproval,
                onDismiss = onDismiss,
            )
        }
    }
}

@Composable
private fun rememberTvPairingCountdown(
    expiresAtElapsedMs: Long?,
    awaitingApproval: Boolean,
): Int {
    var remainingSec by remember(expiresAtElapsedMs, awaitingApproval) {
        mutableIntStateOf(
            if (awaitingApproval) remainingPairingSeconds(expiresAtElapsedMs, SystemClock.elapsedRealtime()) else 0,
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
            delay(TV_PAIRING_COUNTDOWN_TICK_MS)
        }
    }
    return remainingSec
}

@Immutable
private class TvPairingFocusPlan(
    val cellRequesters: TvPinFocusRequesters,
    val tryAgainRequester: FocusRequester,
    val cancelRequester: FocusRequester,
    val moveUpFromTryAgain: TvPairingUpHandler,
    val moveUpFromCancel: TvPairingUpHandler,
) {
    fun movePastPinCells(tryAgainVisible: Boolean) {
        focusControlAfterPinCells(tryAgainVisible, tryAgainRequester, cancelRequester)
    }
}

@Composable
private fun TvPairingCardSurface(
    ui: PairingSheetUi,
    pinState: TvPinPickerState,
    onPinStateChange: (TvPinPickerState) -> Unit,
    remainingSec: Int,
    tryAgainVisible: Boolean,
    focusPlan: TvPairingFocusPlan,
    onSubmitPin: (String) -> Unit,
    onRetryApproval: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = DishTheme.colors
    val dividerColor = colors.outlineSubtle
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
        TvPairingPathsRow(
            ui = ui,
            pinState = pinState,
            onPinStateChange = onPinStateChange,
            remainingSec = remainingSec,
            tryAgainVisible = tryAgainVisible,
            focusPlan = focusPlan,
            dividerColor = dividerColor,
            onSubmitPin = onSubmitPin,
            onRetryApproval = onRetryApproval,
        )
        TvPairingCardFooter(
            deviceName = ui.deviceName,
            cancelRequester = focusPlan.cancelRequester,
            onUpFromCancel = focusPlan.moveUpFromCancel::handle,
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun TvPairingPathsRow(
    ui: PairingSheetUi,
    pinState: TvPinPickerState,
    onPinStateChange: (TvPinPickerState) -> Unit,
    remainingSec: Int,
    tryAgainVisible: Boolean,
    focusPlan: TvPairingFocusPlan,
    dividerColor: Color,
    onSubmitPin: (String) -> Unit,
    onRetryApproval: () -> Unit,
) {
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
        TvPairingPathAColumn(
            ui = ui,
            pinState = pinState,
            onPinStateChange = onPinStateChange,
            onSubmitPin = onSubmitPin,
            onMoveFocusPastEnd = { focusPlan.movePastPinCells(tryAgainVisible) },
            cellRequesters = focusPlan.cellRequesters,
            modifier = Modifier.weight(1f),
        )
        TvPairingPathBColumn(
            pcName = ui.pcName,
            clientPin = ui.clientPin,
            hostAddress = ui.hostAddress,
            remainingSec = remainingSec,
            tryAgainVisible = tryAgainVisible,
            tryAgainRequester = focusPlan.tryAgainRequester,
            onUpToCells = focusPlan.moveUpFromTryAgain::handle,
            onRetryApproval = onRetryApproval,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun TvPairingPathAColumn(
    ui: PairingSheetUi,
    pinState: TvPinPickerState,
    onPinStateChange: (TvPinPickerState) -> Unit,
    onSubmitPin: (String) -> Unit,
    onMoveFocusPastEnd: () -> Unit,
    cellRequesters: TvPinFocusRequesters,
    modifier: Modifier = Modifier,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s4), modifier = modifier) {
        DishEyebrow(text = stringResource(id = R.string.dish_enter_the_pin_from_the_pc))
        DishTvPinPicker(
            state = pinState,
            onStateChange = onPinStateChange,
            onSubmit = onSubmitPin,
            onMoveFocusPastEnd = onMoveFocusPastEnd,
            enabled = !ui.submittingPin,
            isError = ui.errorMessage != null,
            cellFocusRequesters = cellRequesters,
        )
        if (ui.errorMessage != null) {
            DishErrorBanner(message = ui.errorMessage)
        }
        if (ui.wrongPinCount >= TV_WRONG_PIN_ROTATION_THRESHOLD) {
            DishCallout(
                message = stringResource(id = R.string.pair_sheet_pin_rotated_hint),
                tone = DishTone.WARNING,
            )
        }
    }
}

@Composable
private fun TvPairingPathBColumn(
    pcName: String,
    clientPin: String,
    hostAddress: String?,
    remainingSec: Int,
    tryAgainVisible: Boolean,
    tryAgainRequester: FocusRequester,
    onUpToCells: (KeyEvent) -> Boolean,
    onRetryApproval: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val spokenCode = remember(clientPin) { clientPin.toCharArray().joinToString(separator = ", ") }
    val qrUri = remember(pcName, clientPin, hostAddress) { buildTvCompanionPairUri(pcName, clientPin, hostAddress) }
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s4), modifier = modifier) {
        DishEyebrow(text = stringResource(id = R.string.pair_sheet_confirm_on_pc_eyebrow))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishText(
                text = clientPin,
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
                            .onPreviewKeyEvent(onUpToCells),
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
        TvPairingCompanionQrRow(pairUri = qrUri)
    }
}

@Composable
private fun TvPairingCompanionQrRow(pairUri: String) {
    val qrMatrix = remember(pairUri) { runCatching { encodeQrCode(pairUri) }.getOrNull() } ?: return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                Modifier
                    .size(TV_PAIR_QR_SIZE)
                    .clip(RoundedCornerShape(DishSpace.s2))
                    .background(Color.White)
                    .padding(DishSpace.s2),
        ) {
            Canvas(modifier = Modifier.size(TV_PAIR_QR_INNER_SIZE)) {
                val n = qrMatrix.size
                if (n <= 0) return@Canvas
                val cell = floor(minOf(size.width, size.height) / n.toFloat()).coerceAtLeast(1f)
                val used = cell * n
                val ox = (size.width - used) / 2f
                val oy = (size.height - used) / 2f
                for (y in 0 until n) {
                    for (x in 0 until n) {
                        if (qrMatrix.isDark(x, y)) {
                            drawRect(
                                color = Color.Black,
                                topLeft = Offset(ox + x * cell, oy + y * cell),
                                size = Size(cell, cell),
                            )
                        }
                    }
                }
            }
        }
        DishText(
            text = stringResource(id = R.string.dish_tv_pair_qr_handoff_hint),
            style = DishType.caption,
            color = DishTheme.colors.muted,
            modifier = Modifier.weight(1f),
        )
    }
}

internal fun buildTvCompanionPairUri(
    pcName: String,
    clientPin: String,
    host: String? = null,
): String {
    val encodedName = URLEncoder.encode(pcName, Charsets.UTF_8.name())
    val encodedPin = URLEncoder.encode(clientPin, Charsets.UTF_8.name())
    val hostPart =
        host
            ?.trim()
            ?.takeIf(String::isNotEmpty)
            ?.let { "&host=${URLEncoder.encode(it, Charsets.UTF_8.name())}" }
            .orEmpty()
    return "dish://pair-relay?v=1$hostPart&name=$encodedName&pin=$encodedPin&protocol=satellite"
}

@Composable
private fun TvPairingCardFooter(
    deviceName: String,
    cancelRequester: FocusRequester,
    onUpFromCancel: (KeyEvent) -> Boolean,
    onDismiss: () -> Unit,
) {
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
        DishSecondaryButton(
            text = stringResource(id = R.string.dish_cancel),
            onClick = onDismiss,
            modifier =
                Modifier
                    .focusRequester(cancelRequester)
                    .onPreviewKeyEvent(onUpFromCancel),
        )
    }
}

private fun focusControlAfterPinCells(
    tryAgainVisible: Boolean,
    tryAgainRequester: FocusRequester,
    cancelRequester: FocusRequester,
) {
    val nextRequester = if (tryAgainVisible) tryAgainRequester else cancelRequester
    nextRequester.requestFocusQuietly()
}

@Immutable
private class TvPairingUpHandler(
    private val preferredTarget: FocusRequester?,
    private val cellRequesters: TvPinFocusRequesters,
    private val activeCell: Int,
) {
    fun handle(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown || event.key != Key.DirectionUp) return false
        if (preferredTarget != null && preferredTarget.requestFocusQuietly()) return true
        return cellRequesters[activeCell.coerceIn(0, TV_PIN_LENGTH - 1)].requestFocusQuietly()
    }
}

private const val TV_PAIRING_COUNTDOWN_TICK_MS = 1_000L
private const val TV_WRONG_PIN_ROTATION_THRESHOLD = 3
private val TV_PAIRING_CARD_MAX_WIDTH = 720.dp
private val TV_PAIR_QR_SIZE = 96.dp
private val TV_PAIR_QR_INNER_SIZE = 84.dp
