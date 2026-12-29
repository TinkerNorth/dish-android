// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.composer.ShellEntry
import com.tinkernorth.dish.composer.ShellNavEffect
import com.tinkernorth.dish.composer.ShellNavEvent
import com.tinkernorth.dish.composer.ShellNavState
import com.tinkernorth.dish.composer.ShellPlace
import com.tinkernorth.dish.composer.reduceShellNav

internal fun DishPlace.toShellPlace(): ShellPlace =
    when (this) {
        DishPlace.HOME -> ShellPlace.HOME
        DishPlace.CONTROLLERS -> ShellPlace.CONTROLLERS
        DishPlace.CONNECTIONS -> ShellPlace.CONNECTIONS
        DishPlace.SETTINGS -> ShellPlace.SETTINGS
    }

internal fun ShellPlace.toDishPlace(): DishPlace =
    when (this) {
        ShellPlace.HOME -> DishPlace.HOME
        ShellPlace.CONTROLLERS -> DishPlace.CONTROLLERS
        ShellPlace.CONNECTIONS -> DishPlace.CONNECTIONS
        ShellPlace.SETTINGS -> DishPlace.SETTINGS
    }

internal fun ShellNavigationState.toShellNavState(): ShellNavState {
    val safeStack =
        if (backStack.isNotEmpty() && backStack.first() == ShellEntry.Tab(ShellPlace.HOME)) {
            backStack
        } else {
            listOf(ShellEntry.Tab(ShellPlace.HOME))
        }
    return ShellNavState(backStack = safeStack)
}

/**
 * Projects the authoritative ordered [ShellEntry] back stack onto [ShellNavigationState]'s UI
 * slots so every Compose host renders directly from the stack while preserving cross-tab parent
 * entries (`HOME -> PcDetail -> Back -> HOME`, `ControllerDetail -> Settings -> Back -> ControllerDetail`,
 * `EditBinding -> Connections -> Back -> EditBinding`, `NAV-AND-10..15`).
 */
internal fun ShellNavigationState.projectBackStack(nextStack: List<ShellEntry>): ShellNavigationState {
    val normalized =
        if (nextStack.isNotEmpty() && nextStack.first() == ShellEntry.Tab(ShellPlace.HOME)) {
            nextStack
        } else {
            listOf(ShellEntry.Tab(ShellPlace.HOME))
        }
    return when (val top = normalized.last()) {
        is ShellEntry.Tab ->
            copy(
                backStack = normalized,
                place = top.place.toDishPlace(),
                selectedSlotId = null,
                selectedControllerIdentity = null,
                editingBindingSlotId = null,
                editingBindingIdentity = null,
                showingControllerSettingsFromBinding = false,
                showingRemapForSlotId = null,
                selectedConnectionId = null,
                selectedLibraryConnectionId = null,
                pendingNavigation = null,
            )
        else -> projectDetailBackStackEntry(normalized, top)
    }
}

private fun ShellNavigationState.projectDetailBackStackEntry(
    normalized: List<ShellEntry>,
    top: ShellEntry,
): ShellNavigationState {
    val underlyingTab = (normalized.lastOrNull { it is ShellEntry.Tab } as? ShellEntry.Tab)?.place ?: ShellPlace.HOME
    val lastPc = normalized.filterIsInstance<ShellEntry.PcDetail>().lastOrNull()
    return when (top) {
        is ShellEntry.PcDetail ->
            copy(
                backStack = normalized,
                place = DishPlace.CONNECTIONS,
                selectedConnectionId = top.connectionId,
                selectedLibraryConnectionId = null,
                editingBindingSlotId = null,
                editingBindingIdentity = null,
                showingControllerSettingsFromBinding = false,
                showingRemapForSlotId = null,
                pendingNavigation = null,
            )
        is ShellEntry.AppLibrary ->
            copy(
                backStack = normalized,
                place = if (lastPc != null) DishPlace.CONNECTIONS else underlyingTab.toDishPlace(),
                selectedConnectionId = lastPc?.connectionId,
                selectedLibraryConnectionId = top.connectionId,
                pendingNavigation = null,
            )
        is ShellEntry.ControllerDetail,
        is ShellEntry.EditBinding,
        is ShellEntry.ButtonRemap,
        -> projectControllerBackStackEntry(normalized, top)
        is ShellEntry.Tab -> this
    }
}

private fun ShellNavigationState.projectControllerBackStackEntry(
    normalized: List<ShellEntry>,
    top: ShellEntry,
): ShellNavigationState {
    val lastEdit = normalized.filterIsInstance<ShellEntry.EditBinding>().lastOrNull()
    val lastCtrl = normalized.filterIsInstance<ShellEntry.ControllerDetail>().lastOrNull()
    return when (top) {
        is ShellEntry.ControllerDetail ->
            if (lastEdit != null) {
                copy(
                    backStack = normalized,
                    editingBindingSlotId = lastEdit.slotId,
                    showingControllerSettingsFromBinding = true,
                    showingRemapForSlotId = null,
                    pendingNavigation = null,
                )
            } else {
                copy(
                    backStack = normalized,
                    place = DishPlace.CONTROLLERS,
                    selectedSlotId = top.slotId,
                    editingBindingSlotId = null,
                    editingBindingIdentity = null,
                    showingControllerSettingsFromBinding = false,
                    showingRemapForSlotId = null,
                    pendingNavigation = null,
                )
            }
        is ShellEntry.EditBinding ->
            copy(
                backStack = normalized,
                editingBindingSlotId = top.slotId,
                showingControllerSettingsFromBinding = false,
                showingRemapForSlotId = null,
                pendingNavigation = null,
                pendingBindControllerPicker = null,
            )
        is ShellEntry.ButtonRemap ->
            copy(
                backStack = normalized,
                showingRemapForSlotId = top.slotId,
                editingBindingSlotId = lastEdit?.slotId,
                selectedSlotId = if (lastEdit == null) lastCtrl?.slotId ?: top.slotId else selectedSlotId,
                showingControllerSettingsFromBinding = lastEdit != null && lastCtrl != null,
                pendingNavigation = null,
            )
        else -> this
    }
}

internal fun MainShellController.dispatchBackStack(
    event: ShellNavEvent,
    skipDirtyGuard: Boolean = false,
): ShellNavEffect? {
    val current = state.value
    val dirty = if (skipDirtyGuard) false else isEditBindingDirty()
    val reduction =
        reduceShellNav(
            current = current.toShellNavState(),
            event = event,
            editBindingDirty = dirty,
            hasOpenModal = current.hasOpenModal,
            isTelevision = deps.isTelevision,
        )
    if (reduction.effect is ShellNavEffect.ConfirmDiscardEditBinding) {
        return reduction.effect
    }
    val nextStack = reduction.state.backStack
    val clearingEditBinding = current.editingBindingSlotId != null && nextStack.none { it is ShellEntry.EditBinding }
    if (clearingEditBinding) deps.bindingViewModel.clear()
    navViewModel.update { it.projectBackStack(nextStack) }
    notifyPlayNavigationChanged()
    return reduction.effect
}

internal fun MainShellController.pushCrossTabFromDetail(place: DishPlace) {
    val current = state.value
    if (isEditBindingDirty()) {
        navViewModel.update { it.copy(pendingNavigation = ShellIntent.SelectPlace(place)) }
        return
    }
    val nextStack = current.toShellNavState().backStack + ShellEntry.Tab(place.toShellPlace())
    navViewModel.update { it.projectBackStack(nextStack) }
    notifyPlayNavigationChanged()
}

internal fun MainShellController.pruneStaleNavigationEntities(
    knownSlotIds: Set<String>,
    knownConnectionIds: Set<String>,
) {
    val current = state.value
    if (current.backStack.size <= 1) return
    val reduction =
        reduceShellNav(
            current = current.toShellNavState(),
            event = ShellNavEvent.EntitiesChanged(knownSlotIds = knownSlotIds, knownConnectionIds = knownConnectionIds),
            editBindingDirty = false,
            hasOpenModal = current.hasOpenModal,
            isTelevision = deps.isTelevision,
        )
    if (reduction.state.backStack != current.backStack) {
        val nextStack = reduction.state.backStack
        if (current.editingBindingSlotId != null && nextStack.none { it is ShellEntry.EditBinding }) {
            deps.bindingViewModel.clear()
        }
        navViewModel.update { it.projectBackStack(nextStack) }
        notifyPlayNavigationChanged()
    }
}
