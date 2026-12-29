// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.lifecycle.SavedStateHandle
import com.tinkernorth.dish.composer.ShellEntry
import com.tinkernorth.dish.composer.ShellNavState
import com.tinkernorth.dish.composer.ShellPlace
import com.tinkernorth.dish.composer.decodeShellBackStack
import com.tinkernorth.dish.composer.encodeShellBackStack
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.ui.main.LogicalControllerIdentity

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

internal fun stripOverlaysForChrome(state: ShellNavigationState): ShellNavigationState =
    state.copy(
        showAddAddressSheet = false,
        addAddressPrefill = null,
        streamQualityConnectionId = null,
        pendingNavigation = null,
        pendingDeepLink = null,
        pendingContextUnbind = null,
        pendingContextForget = null,
        pendingBindControllerPicker = null,
        showTvAddControllerDialog = false,
        pendingPairRelay = null,
    )

internal fun overlayStateOf(state: ShellNavigationState): ShellOverlayState =
    ShellOverlayState(
        showAddAddressSheet = state.showAddAddressSheet,
        addAddressPrefill = state.addAddressPrefill,
        showDiscardNavDialog = state.pendingNavigation != null,
        pendingContextUnbind = state.pendingContextUnbind,
        pendingContextForget = state.pendingContextForget,
        pendingBindControllerPicker = state.pendingBindControllerPicker,
        streamQualityConnectionId = state.streamQualityConnectionId,
        showTvAddControllerDialog = state.showTvAddControllerDialog,
        pendingPairRelay = state.pendingPairRelay,
    )

@Immutable
internal data class PersistedShellNavigationState(
    val backStack: List<ShellEntry> = listOf(ShellEntry.Tab(ShellPlace.HOME)),
    val place: DishPlace = DishPlace.HOME,
    val selectedSlotId: String? = null,
    val selectedControllerIdentity: LogicalControllerIdentity? = null,
    val editingBindingSlotId: String? = null,
    val editingBindingIdentity: LogicalControllerIdentity? = null,
    val showingControllerSettingsFromBinding: Boolean = false,
    val showingRemapForSlotId: String? = null,
    val selectedConnectionId: String? = null,
    val selectedLibraryConnectionId: String? = null,
    val showAddAddressSheet: Boolean = false,
    val updateChipDismissed: Boolean = false,
)

@Stable
internal class ShellNavigationPersistence {
    fun snapshotOf(state: ShellNavigationState): PersistedShellNavigationState =
        PersistedShellNavigationState(
            backStack = state.backStack,
            place = state.place,
            selectedSlotId = state.selectedSlotId,
            selectedControllerIdentity = state.selectedControllerIdentity,
            editingBindingSlotId = state.editingBindingSlotId,
            editingBindingIdentity = state.editingBindingIdentity,
            showingControllerSettingsFromBinding = state.showingControllerSettingsFromBinding,
            showingRemapForSlotId = state.showingRemapForSlotId,
            selectedConnectionId = state.selectedConnectionId,
            selectedLibraryConnectionId = state.selectedLibraryConnectionId,
            showAddAddressSheet = state.showAddAddressSheet,
            updateChipDismissed = state.updateChipDismissed,
        )

    fun restore(handle: SavedStateHandle): ShellNavigationState {
        val encodedStack = handle.get<ArrayList<String>>(KEY_BACK_STACK)
        val placeName = handle.get<String>(KEY_PLACE)
        val place = DishPlace.entries.firstOrNull { it.name == placeName } ?: DishPlace.HOME
        val base =
            ShellNavigationState(
                place = place,
                selectedSlotId = handle.get<String>(KEY_SELECTED_SLOT),
                selectedControllerIdentity = restoreIdentity(handle, PREFIX_SELECTED_IDENTITY),
                editingBindingSlotId = handle.get<String>(KEY_EDIT_BINDING_SLOT),
                editingBindingIdentity = restoreIdentity(handle, PREFIX_EDIT_IDENTITY),
                showingControllerSettingsFromBinding = handle.get<Boolean>(KEY_CTRL_SETTINGS_FROM_BINDING) ?: false,
                showingRemapForSlotId = handle.get<String>(KEY_REMAP_SLOT),
                selectedConnectionId = handle.get<String>(KEY_SELECTED_CONN),
                selectedLibraryConnectionId = handle.get<String>(KEY_SELECTED_LIBRARY_CONN),
                showAddAddressSheet = handle.get<Boolean>(KEY_ADD_ADDRESS_SHEET) ?: false,
                updateChipDismissed = handle.get<Boolean>(KEY_UPDATE_DISMISSED) ?: false,
            )
        return if (encodedStack != null) {
            val decoded = decodeShellBackStack(encodedStack)
            if (decoded.size > 1) base.projectBackStack(decoded) else base.copy(backStack = decoded)
        } else {
            val fallbackStack =
                if (place == DishPlace.HOME) {
                    listOf(ShellEntry.Tab(ShellPlace.HOME))
                } else {
                    listOf(ShellEntry.Tab(ShellPlace.HOME), ShellEntry.Tab(place.toShellPlace()))
                }
            base.copy(backStack = fallbackStack)
        }
    }

    fun persist(
        handle: SavedStateHandle,
        state: PersistedShellNavigationState,
    ) {
        handle[KEY_BACK_STACK] = encodeShellBackStack(state.backStack)
        handle[KEY_PLACE] = state.place.name
        handle[KEY_SELECTED_SLOT] = state.selectedSlotId
        persistIdentity(handle, PREFIX_SELECTED_IDENTITY, state.selectedControllerIdentity)
        handle[KEY_EDIT_BINDING_SLOT] = state.editingBindingSlotId
        persistIdentity(handle, PREFIX_EDIT_IDENTITY, state.editingBindingIdentity)
        handle[KEY_CTRL_SETTINGS_FROM_BINDING] = state.showingControllerSettingsFromBinding
        handle[KEY_REMAP_SLOT] = state.showingRemapForSlotId
        handle[KEY_SELECTED_CONN] = state.selectedConnectionId
        handle[KEY_SELECTED_LIBRARY_CONN] = state.selectedLibraryConnectionId
        handle[KEY_ADD_ADDRESS_SHEET] = state.showAddAddressSheet
        handle[KEY_UPDATE_DISMISSED] = state.updateChipDismissed
    }

    private fun restoreIdentity(
        handle: SavedStateHandle,
        prefix: String,
    ): LogicalControllerIdentity? {
        val identitySlot = handle.get<String>("${prefix}_slot") ?: return null
        val transportName = handle.get<String>("${prefix}_transport")
        return LogicalControllerIdentity(
            slotId = identitySlot,
            vendorId = handle.get<Int>("${prefix}_vid") ?: 0,
            productId = handle.get<Int>("${prefix}_pid") ?: 0,
            descriptor = handle.get<String>("${prefix}_desc").orEmpty(),
            name = handle.get<String>("${prefix}_name").orEmpty(),
            transport = transportName?.let { n -> Transport.entries.firstOrNull { t -> t.name == n } },
            isUsbSynthetic = handle.get<Boolean>("${prefix}_synthetic") ?: false,
            isReceiverSlot = handle.get<Boolean>("${prefix}_receiver") ?: false,
        )
    }

    private fun persistIdentity(
        handle: SavedStateHandle,
        prefix: String,
        identity: LogicalControllerIdentity?,
    ) {
        handle["${prefix}_slot"] = identity?.slotId
        handle["${prefix}_vid"] = identity?.vendorId ?: 0
        handle["${prefix}_pid"] = identity?.productId ?: 0
        handle["${prefix}_desc"] = identity?.descriptor
        handle["${prefix}_name"] = identity?.name
        handle["${prefix}_transport"] = identity?.transport?.name
        handle["${prefix}_synthetic"] = identity?.isUsbSynthetic ?: false
        handle["${prefix}_receiver"] = identity?.isReceiverSlot ?: false
    }

    private companion object {
        const val KEY_BACK_STACK = "shell_back_stack"
        const val KEY_PLACE = "shell_place"
        const val KEY_SELECTED_SLOT = "shell_selected_slot"
        const val PREFIX_SELECTED_IDENTITY = "shell_identity"
        const val KEY_EDIT_BINDING_SLOT = "shell_edit_binding_slot"
        const val PREFIX_EDIT_IDENTITY = "shell_edit_identity"
        const val KEY_CTRL_SETTINGS_FROM_BINDING = "shell_ctrl_settings_from_binding"
        const val KEY_REMAP_SLOT = "shell_remap_slot"
        const val KEY_SELECTED_CONN = "shell_selected_conn"
        const val KEY_SELECTED_LIBRARY_CONN = "shell_selected_library_conn"
        const val KEY_ADD_ADDRESS_SHEET = "shell_add_address_sheet"
        const val KEY_UPDATE_DISMISSED = "shell_update_dismissed"
    }
}
