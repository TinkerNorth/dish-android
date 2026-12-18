// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.ui.connections.BluetoothHostSheetActions
import com.tinkernorth.dish.ui.connections.BluetoothHostSheetUi
import com.tinkernorth.dish.ui.connections.BluetoothHostStep
import com.tinkernorth.dish.ui.kit.DishPredictiveBackContainer
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishSelectableRadioRow
import com.tinkernorth.dish.ui.kit.dishIsolateSheetScroll
import com.tinkernorth.dish.ui.kit.dishSheetMaxBodyHeight
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Pure Dish Compose two-step sheet for pairing or connecting as a Bluetooth HID controller (D-84.1):
 * - Step 1: pick HID profile (`Xbox` or `PlayStation`) with pinned Cancel + Continue footer.
 * - Step 2: delegate host/adapter/permission checks and device selection to [HostPairingContent].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BluetoothHostSheet(
    ui: BluetoothHostSheetUi,
    actions: BluetoothHostSheetActions,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = actions::onDismiss,
        sheetState = sheetState,
        sheetMaxWidth = DishLayout.sheetMaxWidth,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        containerColor = DishTheme.colors.surface,
    ) {
        val insets =
            WindowInsets.statusBars
                .only(WindowInsetsSides.Horizontal)
                .union(WindowInsets.navigationBars)
                .union(WindowInsets.displayCutout)
                .union(WindowInsets.ime)
        val maxBodyHeight = dishSheetMaxBodyHeight()
        BackHandler(enabled = ui.step == BluetoothHostStep.PROFILE_PICKER, onBack = actions::onDismiss)
        Box(modifier = Modifier.fillMaxWidth().windowInsetsPadding(insets)) {
            Column(modifier = Modifier.fillMaxWidth().heightIn(max = maxBodyHeight)) {
                when (ui.step) {
                    BluetoothHostStep.PROFILE_PICKER ->
                        ProfilePickerContent(
                            selected = ui.selectedProfile,
                            actions = actions,
                        )
                    BluetoothHostStep.HOST_PAIRING ->
                        DishPredictiveBackContainer(
                            enabled = true,
                            onBack = actions::onBackStep,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            HostPairingContent(
                                ui = ui,
                                actions = actions,
                            )
                        }
                }
            }
        }
    }
}

@Composable
private fun ProfilePickerContent(
    selected: GamepadProfile,
    actions: BluetoothHostSheetActions,
) {
    val scrollState = rememberScrollState()
    Column(modifier = Modifier.fillMaxWidth()) {
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier =
                Modifier
                    .weight(1f, fill = false)
                    .dishIsolateSheetScroll(
                        enabled = { scrollState.canScrollForward || scrollState.canScrollBackward },
                    ).verticalScroll(scrollState)
                    .padding(horizontal = DishSpace.s10),
        ) {
            Text(text = stringResource(id = R.string.dish_pair_bluetooth), style = DishType.heading, color = DishTheme.colors.onSurface)
            Text(text = stringResource(id = R.string.bt_sheet_profile_subtitle), style = DishType.detail, color = DishTheme.colors.muted)
            Spacer(modifier = Modifier.height(DishSpace.s2))
            ProfileChoiceRow(
                profile = GamepadProfile.XBOX,
                titleRes = R.string.setup_bth_type_xbox,
                subtitleRes = R.string.bt_sheet_profile_xbox_subtitle,
                iconRes = R.drawable.ic_ctrl_xbox,
                selected = selected == GamepadProfile.XBOX,
                onSelect = { actions.onSelectProfile(GamepadProfile.XBOX) },
            )
            ProfileChoiceRow(
                profile = GamepadProfile.PLAYSTATION,
                titleRes = R.string.setup_bth_type_playstation,
                subtitleRes = R.string.bt_sheet_profile_ps_subtitle,
                iconRes = R.drawable.ic_ctrl_ds4,
                selected = selected == GamepadProfile.PLAYSTATION,
                onSelect = { actions.onSelectProfile(GamepadProfile.PLAYSTATION) },
            )
            Spacer(modifier = Modifier.height(DishSpace.s4))
        }
        PinnedBluetoothSheetFooter(
            leftLabel = stringResource(id = R.string.action_cancel),
            onLeftClick = actions::onDismiss,
            rightLabel = stringResource(id = R.string.action_continue),
            onRightClick = actions::onContinue,
        )
    }
}

@Composable
private fun ProfileChoiceRow(
    profile: GamepadProfile,
    titleRes: Int,
    subtitleRes: Int,
    iconRes: Int,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    DishSelectableRadioRow(
        selected = selected,
        onSelect = onSelect,
        trailing = {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = profile.profileName,
                tint = if (selected) DishTheme.colors.primary else DishTheme.colors.muted,
                modifier = Modifier.size(DishSize.glyphLg),
            )
        },
    ) {
        Text(text = stringResource(id = titleRes), style = DishType.body, color = DishTheme.colors.onSurface)
        Text(text = stringResource(id = subtitleRes), style = DishType.caption, color = DishTheme.colors.muted)
    }
}

@Composable
internal fun PinnedBluetoothSheetFooter(
    leftLabel: String,
    onLeftClick: () -> Unit,
    rightLabel: String,
    onRightClick: () -> Unit,
    useSecondaryRight: Boolean = false,
) {
    HorizontalDivider(color = DishTheme.colors.outlineSubtle)
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(DishSpace.s3),
        itemVerticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = DishSpace.s10, vertical = DishSpace.s6),
    ) {
        DishSecondaryButton(text = leftLabel, onClick = onLeftClick, maxLines = 2)
        if (useSecondaryRight) {
            DishSecondaryButton(text = rightLabel, onClick = onRightClick, maxLines = 2)
        } else {
            DishPrimaryButton(text = rightLabel, onClick = onRightClick, maxLines = 2)
        }
    }
}
