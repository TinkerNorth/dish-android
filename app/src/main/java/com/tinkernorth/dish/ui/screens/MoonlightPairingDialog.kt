// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.MoonlightPinPrompt
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishSpinner
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.TV_SAFE_VERTICAL
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.requestFocusWithRetry
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Pure Compose Moonlight PIN pairing dialog replacing legacy XML `MaterialAlertDialogBuilder`:
 * - Android TV: 48 sp tabular monospace digits inside `48 × 27 dp` overscan + `BackHandler` + `Cancel`.
 * - Phone / Tablet: Material 3 `ModalBottomSheet`.
 */
@Composable
internal fun MoonlightPairingOverlayLeaf(connections: ConnectionsViewModel) {
    val prompt by connections.moonlightPin.collectAsStateWithLifecycle()
    val active = prompt ?: return
    if (LocalIsTelevision.current) {
        TvMoonlightPairingDialog(prompt = active, onCancel = connections::cancelMoonlightPairing)
    } else {
        PhoneMoonlightPairingSheet(prompt = active, onCancel = connections::cancelMoonlightPairing)
    }
}

@Composable
private fun TvMoonlightPairingDialog(
    prompt: MoonlightPinPrompt,
    onCancel: () -> Unit,
) {
    val cancelFocus = remember { FocusRequester() }
    LaunchedEffect(prompt.pin) { cancelFocus.requestFocusWithRetry() }
    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BackHandler(enabled = true, onBack = onCancel)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = TV_SAFE_HORIZONTAL, vertical = TV_SAFE_VERTICAL),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(DishSpace.s5),
                modifier =
                    Modifier
                        .widthIn(max = TV_MOONLIGHT_DIALOG_MAX_WIDTH)
                        .fillMaxWidth()
                        .drawDishSurface(
                            shape = DishShape.dialog,
                            fillColor = DishTheme.colors.surfaceFloating,
                            borderColor = DishTheme.colors.outline,
                        ).padding(DishSpace.s8),
            ) {
                MoonlightPinBodyContent(prompt = prompt, largeTvDigits = true)
                DishSecondaryButton(
                    text = stringResource(id = R.string.dish_cancel),
                    onClick = onCancel,
                    modifier = Modifier.focusRequester(cancelFocus),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhoneMoonlightPairingSheet(
    prompt: MoonlightPinPrompt,
    onCancel: () -> Unit,
) {
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = MOONLIGHT_PAIR_SHEET_VALUES,
        )
    ModalBottomSheet(
        onDismissRequest = onCancel,
        sheetState = sheetState,
        sheetMaxWidth = DishLayout.sheetMaxWidth,
        containerColor = DishTheme.colors.surfaceFloating,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(DishSpace.s5),
            modifier = Modifier.fillMaxWidth().padding(horizontal = DishSpace.s8, vertical = DishSpace.s4),
        ) {
            MoonlightPinBodyContent(prompt = prompt, largeTvDigits = false)
            DishSecondaryButton(
                text = stringResource(id = R.string.dish_cancel),
                onClick = onCancel,
            )
            Spacer(modifier = Modifier.height(DishSpace.s4))
        }
    }
}

@Composable
private fun MoonlightPinBodyContent(
    prompt: MoonlightPinPrompt,
    largeTvDigits: Boolean,
) {
    val colors = DishTheme.colors
    val spokenDigits = remember(prompt.pin) { prompt.pin.toCharArray().joinToString(separator = ", ") }
    val digitStyle = remember(largeTvDigits) { if (largeTvDigits) TvMoonlightPinTextStyle else DishType.numeric }
    DishEyebrow(text = stringResource(id = R.string.dish_moonlight_host))
    DishText(
        text = stringResource(id = R.string.moonlight_pin_title, prompt.hostName),
        style = DishType.title,
        color = colors.onSurface,
    )
    DishText(
        text = prompt.pin,
        style = digitStyle,
        color = colors.primary,
        modifier = Modifier.semantics { contentDescription = spokenDigits },
    )
    DishText(
        text = stringResource(id = R.string.ml_pair_pin_body, prompt.pin, prompt.hostName),
        style = DishType.detail,
        color = colors.muted,
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
    ) {
        DishSpinner(color = colors.primary, size = DishSize.glyphSm)
        DishText(
            text = stringResource(id = R.string.ml_pair_waiting),
            style = DishType.caption,
            color = colors.muted,
        )
    }
}

private val TV_MOONLIGHT_DIALOG_MAX_WIDTH = 520.dp
private val TvMoonlightPinTextStyle = DishType.numeric.copy(fontSize = 48.sp, lineHeight = 56.sp, letterSpacing = 8.sp)

@OptIn(ExperimentalMaterial3Api::class)
private val MOONLIGHT_PAIR_SHEET_VALUES = setOf(SheetValue.Hidden, SheetValue.Expanded)
