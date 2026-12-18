// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCardMenuItem

/**
 * Pure D-49 / D-71 card context-menu item specification (group 0 = open/configure, group 1 = live
 * actions & inspection, group 2 = destructive actions).
 */
@Immutable
data class CardContextMenuSpec(
    val id: String,
    @param:StringRes val labelRes: Int,
    val group: Int,
    val destructive: Boolean = false,
)

/**
 * Pure input model for building a controller card's long-press / right-click context menu.
 */
@Immutable
data class ControllerMenuInput(
    val isBound: Boolean,
    val isStreaming: Boolean,
    val supportsRemap: Boolean,
    val primaryActionLabelRes: Int? = null,
    val primaryOpensConfig: Boolean = false,
)

/**
 * Pure input model for building a PC / connection card's long-press / right-click context menu.
 */
@Immutable
data class PcMenuInput(
    val isKnown: Boolean,
    val canOpenMouse: Boolean,
    val canDisconnect: Boolean,
    val disconnectIsCancel: Boolean = false,
    val canForget: Boolean,
    val primaryActionLabelRes: Int? = null,
)

const val MENU_CTRL_CONFIGURE = "ctrl_configure"
const val MENU_CTRL_PRIMARY = "ctrl_primary"
const val MENU_CTRL_CHECK_BUTTONS = "ctrl_check_buttons"
const val MENU_CTRL_REMAP = "ctrl_remap"
const val MENU_CTRL_UNBIND = "ctrl_unbind"

const val MENU_PC_PRIMARY = "pc_primary"
const val MENU_PC_OPEN_MOUSE = "pc_open_mouse"
const val MENU_PC_DISCONNECT = "pc_disconnect"
const val MENU_PC_INSPECT = "pc_inspect"
const val MENU_PC_FORGET = "pc_forget"

private const val MENU_GROUP_PRIMARY = 0
private const val MENU_GROUP_SECONDARY = 1
private const val MENU_GROUP_DESTRUCTIVE = 2

/**
 * Builds controller card context menu items following D-49 3-group ownership rules and D-71
 * unbind safeguards (idle unbind with Undo snackbar, streaming unbind with confirmation dialog).
 */
fun controllerContextMenuSpecs(input: ControllerMenuInput): List<CardContextMenuSpec> =
    buildList {
        add(CardContextMenuSpec(MENU_CTRL_CONFIGURE, R.string.dish_configure_binding, MENU_GROUP_PRIMARY))
        if (input.primaryActionLabelRes != null && !input.primaryOpensConfig) {
            add(CardContextMenuSpec(MENU_CTRL_PRIMARY, input.primaryActionLabelRes, MENU_GROUP_PRIMARY))
        }
        add(CardContextMenuSpec(MENU_CTRL_CHECK_BUTTONS, R.string.dish_check_buttons, MENU_GROUP_SECONDARY))
        if (input.supportsRemap) {
            add(CardContextMenuSpec(MENU_CTRL_REMAP, R.string.controller_remap_title, MENU_GROUP_SECONDARY))
        }
        if (input.isBound) {
            add(
                CardContextMenuSpec(
                    id = MENU_CTRL_UNBIND,
                    labelRes = R.string.dish_unbind,
                    group = MENU_GROUP_DESTRUCTIVE,
                    destructive = true,
                ),
            )
        }
    }

/**
 * Builds PC / connection card context menu items following D-49 3-group ownership rules and D-71
 * Forget confirmation naming bound controllers.
 */
fun pcContextMenuSpecs(input: PcMenuInput): List<CardContextMenuSpec> =
    buildList {
        if (input.primaryActionLabelRes != null && input.primaryActionLabelRes != R.string.dish_open_mouse) {
            add(CardContextMenuSpec(MENU_PC_PRIMARY, input.primaryActionLabelRes, MENU_GROUP_PRIMARY))
        }
        if (input.canOpenMouse) {
            add(CardContextMenuSpec(MENU_PC_OPEN_MOUSE, R.string.dish_open_mouse, MENU_GROUP_PRIMARY))
        }
        if (input.canDisconnect) {
            val labelRes = if (input.disconnectIsCancel) R.string.dish_cancel else R.string.dish_disconnect
            add(CardContextMenuSpec(MENU_PC_DISCONNECT, labelRes, MENU_GROUP_PRIMARY))
        }
        if (input.isKnown) {
            add(CardContextMenuSpec(MENU_PC_INSPECT, R.string.pc_detail_inspect, MENU_GROUP_SECONDARY))
        }
        if (input.canForget) {
            add(
                CardContextMenuSpec(
                    id = MENU_PC_FORGET,
                    labelRes = R.string.dish_forget,
                    group = MENU_GROUP_DESTRUCTIVE,
                    destructive = true,
                ),
            )
        }
    }

fun resolveCardMenuItems(
    specs: List<CardContextMenuSpec>,
    resolveString: (Int) -> String,
): List<DishCardMenuItem> =
    specs.map { spec ->
        DishCardMenuItem(
            id = spec.id,
            label = resolveString(spec.labelRes),
            group = spec.group,
            destructive = spec.destructive,
        )
    }
