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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.main.DishDeepLink
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Companion phone sheet opened by `dish://pair-relay?v=1&...` scanned from Android TV / Apple TV.
 * Strictly displays the TV's code and requires an explicit user tap (zero auto-mutation!).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CompanionPairRelaySheet(
    relay: DishDeepLink.PairRelay,
    onOpenPcPairing: () -> Unit,
    onCopyCode: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = PAIR_RELAY_SHEET_VALUES,
        )
    val targetLabel = relay.pcName ?: relay.host.orEmpty()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        sheetMaxWidth = DishLayout.sheetMaxWidth,
        containerColor = DishTheme.colors.surfaceFloating,
    ) {
        CompanionPairRelayBody(
            targetLabel = targetLabel,
            relay = relay,
            onOpenPcPairing = onOpenPcPairing,
            onCopyCode = onCopyCode,
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun CompanionPairRelayBody(
    targetLabel: String,
    relay: DishDeepLink.PairRelay,
    onOpenPcPairing: () -> Unit,
    onCopyCode: () -> Unit,
    onDismiss: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier = Modifier.fillMaxWidth().padding(horizontal = DishSpace.s8, vertical = DishSpace.s4),
    ) {
        DishEyebrow(text = stringResource(id = R.string.dish_tv_pair_relay_title))
        DishText(text = targetLabel, style = DishType.title, color = DishTheme.colors.onSurface)
        DishText(
            text = stringResource(id = R.string.dish_tv_pair_relay_body),
            style = DishType.detail,
            color = DishTheme.colors.muted,
        )
        DishCard {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth().padding(vertical = DishSpace.s4),
            ) {
                DishText(text = relay.pin, style = DishType.numeric, color = DishTheme.colors.primary)
                if (!relay.host.isNullOrBlank() && relay.pcName != null) {
                    Spacer(modifier = Modifier.height(DishSpace.s2))
                    DishText(text = relay.host, style = DishType.monoDetail, color = DishTheme.colors.muted)
                }
            }
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishPrimaryButton(
                text = stringResource(id = R.string.dish_tv_pair_relay_open_pc),
                onClick = onOpenPcPairing,
                modifier = Modifier.weight(1f),
            )
            DishSecondaryButton(text = stringResource(id = R.string.dish_copy_code), onClick = onCopyCode)
        }
        DishTextButton(
            text = stringResource(id = R.string.dish_cancel),
            onClick = onDismiss,
            modifier = Modifier.align(Alignment.End),
        )
        Spacer(modifier = Modifier.height(DishSpace.s4))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
private val PAIR_RELAY_SHEET_VALUES = setOf(SheetValue.Hidden, SheetValue.Expanded)
