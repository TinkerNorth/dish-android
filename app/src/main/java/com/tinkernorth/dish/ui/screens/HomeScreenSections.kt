// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishBindingCard
import com.tinkernorth.dish.ui.kit.DishBindingCardUi
import com.tinkernorth.dish.ui.kit.DishCardMenuItem
import com.tinkernorth.dish.ui.kit.DishChevronRight
import com.tinkernorth.dish.ui.kit.DishEmptyCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishStatusMark
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.dishFocusRing
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.theme.DishColorRipple
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Calm interactive readiness row (`Ready · Den PC ›`, `2 PCs ready ›`,
 * `1 controller ready to bind ›`) placed above `Bindings` on Place 1 Home (D-88).
 */
@Composable
internal fun HomeReadinessStripRow(
    strip: HomeReadinessStripUi,
    intent: HomeIntent,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val ripple = remember(colors.onSurface) { DishColorRipple(color = colors.onSurface) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier =
            modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = DishSize.target)
                .dishFocusRing(shape = DishShape.control, color = colors.primary)
                .clip(DishShape.control)
                .drawDishSurface(
                    shape = DishShape.control,
                    fillColor = colors.surface,
                    borderColor = colors.outlineSubtle,
                ).clickable(
                    interactionSource = null,
                    indication = ripple,
                    role = Role.Button,
                    onClick = { onIntent(intent) },
                ).padding(horizontal = DishSpace.s6, vertical = DishSpace.s3),
    ) {
        DishStatusMark(mark = strip.mark, tone = strip.tone)
        DishText(
            text = strip.label,
            style = DishType.detail,
            color = colors.onSurface,
            modifier = Modifier.weight(1f),
        )
        DishChevronRight(color = colors.muted)
    }
}

@Composable
internal fun HomeBindingsHeader(
    showAction: Boolean,
    onIntent: (HomeIntent) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        DishEyebrow(
            text = stringResource(id = R.string.home_section_bindings),
            modifier = Modifier.weight(1f),
        )
        if (showAction) {
            DishTextButton(
                text = stringResource(id = R.string.dish_add_a_binding),
                iconRes = R.drawable.ic_add,
                onClick = { onIntent(HomeIntent.AddBinding) },
            )
        }
    }
}

@Composable
internal fun HomeEmptyBindingsCard(onIntent: (HomeIntent) -> Unit) {
    DishEmptyCard(
        iconRes = R.drawable.ic_overlay_link,
        title = stringResource(id = R.string.dish_no_active_bindings),
        body = stringResource(id = R.string.dish_connect_a_controller_to_a_pc_or_bluetooth_device_to_start),
        actionLabel = stringResource(id = R.string.dish_add_a_binding),
        onAction = { onIntent(HomeIntent.AddBinding) },
    )
}

@Composable
internal fun HomeBindingCardItem(
    card: DishBindingCardUi,
    onIntent: (HomeIntent) -> Unit,
    modifier: Modifier = Modifier,
    onResolveMenuItems: ((String) -> DishList<DishCardMenuItem>)? = null,
    batteryBadge: (@Composable (String) -> Unit)? = null,
    telemetryFooter: (@Composable (String) -> Unit)? = null,
) {
    val resolveMenu: (() -> DishList<DishCardMenuItem>)? =
        if (onResolveMenuItems != null) {
            remember(card.id, onResolveMenuItems) { { onResolveMenuItems(card.id) } }
        } else {
            null
        }
    DishBindingCard(
        ui = card,
        onOpenBinding = { onIntent(HomeIntent.OpenBinding(card.id)) },
        onPrimaryAction = { onIntent(HomeIntent.BindingPrimary(card.id)) },
        onEditBinding = { onIntent(HomeIntent.BindingEdit(card.id)) },
        onFixAction = { onIntent(HomeIntent.BindingFix(card.id)) },
        hasContextMenu = resolveMenu != null,
        onResolveMenuItems = resolveMenu,
        menuActionLabel = stringResource(id = R.string.card_menu_more_actions),
        onMenuItemClick = { onIntent(HomeIntent.BindingContextMenu(card.id, it)) },
        batteryBadge = batteryBadge?.let { leaf -> { leaf(card.id) } },
        telemetryFooter = telemetryFooter?.let { leaf -> { leaf(card.id) } },
        modifier = modifier,
    )
}
