// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCardMenuItem

/**
 * Pure D-49 / D-71 / D-85.4 / D-88 card context-menu item specification:
 * - group 0: `Open` alone
 * - group 1: state-available card actions in the card's order (hidden when unavailable, never dimmed)
 * - group 2: destructive action (`Unbind` or `Forget`) alone
 */
@Immutable
data class CardContextMenuSpec(
    val id: String,
    @param:StringRes val labelRes: Int,
    val group: Int,
    val destructive: Boolean = false,
)

/**
 * Pure input model for building a Binding card's long-press / right-click context menu (D-88).
 */
@Immutable
data class BindingMenuInput(
    val fixActionLabelRes: Int? = null,
    val primaryActionLabelRes: Int? = null,
    val primaryOpensEditor: Boolean = false,
)

/**
 * Pure input model for building a hardware Controller card's long-press / right-click context menu.
 */
@Immutable
data class ControllerMenuInput(
    val isBound: Boolean,
    val fixActionLabelRes: Int? = null,
    val primaryActionLabelRes: Int? = null,
    val primaryOpensConfig: Boolean = false,
)

/**
 * Pure input model for building a PC / connection card's long-press / right-click context menu.
 */
@Immutable
data class PcMenuInput(
    val canOpenMouse: Boolean,
    val canDisconnect: Boolean,
    val disconnectIsCancel: Boolean = false,
    val canForget: Boolean,
    val primaryActionLabelRes: Int? = null,
)

const val MENU_BINDING_OPEN = "binding_open"
const val MENU_BINDING_FIX = "binding_fix"
const val MENU_BINDING_PRIMARY = "binding_primary"
const val MENU_BINDING_EDIT = "binding_edit"
const val MENU_BINDING_UNBIND = "binding_unbind"

const val MENU_CTRL_OPEN = "ctrl_open"
const val MENU_CTRL_FIX = "ctrl_fix"
const val MENU_CTRL_PRIMARY = "ctrl_primary"
const val MENU_CTRL_CONFIGURE = "ctrl_configure"
const val MENU_CTRL_UNBIND = "ctrl_unbind"

const val MENU_PC_OPEN = "pc_open"
const val MENU_PC_PRIMARY = "pc_primary"
const val MENU_PC_OPEN_MOUSE = "pc_open_mouse"
const val MENU_PC_DISCONNECT = "pc_disconnect"
const val MENU_PC_FORGET = "pc_forget"

private const val MENU_GROUP_OPEN = 0
private const val MENU_GROUP_ACTIONS = 1
private const val MENU_GROUP_DESTRUCTIVE = 2

/**
 * Builds Binding card context menu items following D-49 / D-88 3-group ownership rules:
 * `Open` | state-available fix + primary + `Edit binding` | destructive `Unbind` (D-71).
 */
fun bindingContextMenuSpecs(input: BindingMenuInput): List<CardContextMenuSpec> =
    buildList {
        add(CardContextMenuSpec(MENU_BINDING_OPEN, R.string.dish_open, MENU_GROUP_OPEN))
        if (input.fixActionLabelRes != null) {
            add(CardContextMenuSpec(MENU_BINDING_FIX, input.fixActionLabelRes, MENU_GROUP_ACTIONS))
        }
        if (input.primaryActionLabelRes != null) {
            add(CardContextMenuSpec(MENU_BINDING_PRIMARY, input.primaryActionLabelRes, MENU_GROUP_ACTIONS))
        }
        if (!input.primaryOpensEditor) {
            add(CardContextMenuSpec(MENU_BINDING_EDIT, R.string.dish_edit_binding, MENU_GROUP_ACTIONS))
        }
        add(
            CardContextMenuSpec(
                id = MENU_BINDING_UNBIND,
                labelRes = R.string.dish_unbind,
                group = MENU_GROUP_DESTRUCTIVE,
                destructive = true,
            ),
        )
    }

/**
 * Builds hardware Controller card context menu items following D-49 / D-88 3-group ownership rules:
 * `Open` (Controller settings) | hardware fix + `Bind` or `Open binding` | destructive `Unbind`.
 */
fun controllerContextMenuSpecs(input: ControllerMenuInput): List<CardContextMenuSpec> =
    buildList {
        add(CardContextMenuSpec(MENU_CTRL_OPEN, R.string.dish_open, MENU_GROUP_OPEN))
        if (input.fixActionLabelRes != null) {
            add(CardContextMenuSpec(MENU_CTRL_FIX, input.fixActionLabelRes, MENU_GROUP_ACTIONS))
        }
        if (input.primaryActionLabelRes != null) {
            add(CardContextMenuSpec(MENU_CTRL_PRIMARY, input.primaryActionLabelRes, MENU_GROUP_ACTIONS))
        }
        if (input.isBound && !input.primaryOpensConfig) {
            add(CardContextMenuSpec(MENU_CTRL_CONFIGURE, R.string.dish_open_binding, MENU_GROUP_ACTIONS))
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
 * Builds PC / connection card context menu items following D-49 / D-85.4 3-group ownership rules
 * (`<= 3` groups, `<= 5` items, hidden never dimmed) and D-71 Forget confirmation naming bound
 * controllers.
 */
fun pcContextMenuSpecs(input: PcMenuInput): List<CardContextMenuSpec> =
    buildList {
        add(CardContextMenuSpec(MENU_PC_OPEN, R.string.dish_open, MENU_GROUP_OPEN))
        if (input.primaryActionLabelRes != null) {
            add(CardContextMenuSpec(MENU_PC_PRIMARY, input.primaryActionLabelRes, MENU_GROUP_ACTIONS))
        }
        if (input.canOpenMouse) {
            add(CardContextMenuSpec(MENU_PC_OPEN_MOUSE, R.string.dish_open_mouse, MENU_GROUP_ACTIONS))
        }
        if (input.canDisconnect) {
            val labelRes = if (input.disconnectIsCancel) R.string.dish_cancel else R.string.dish_disconnect
            add(CardContextMenuSpec(MENU_PC_DISCONNECT, labelRes, MENU_GROUP_ACTIONS))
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
