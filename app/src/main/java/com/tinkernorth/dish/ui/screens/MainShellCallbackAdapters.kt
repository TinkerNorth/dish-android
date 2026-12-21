// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.connections.ConnectionsUiState

internal fun MainShellController.openEditBindingFor(slotId: String) = requestOpenEditBinding(slotId)

internal fun MainShellController.openControllerSettingsFromBinding(slotId: String) {
    navViewModel.update { current ->
        if (current.editingBindingSlotId != null) {
            current.copy(
                editingBindingSlotId = current.editingBindingSlotId.ifBlank { slotId },
                showingControllerSettingsFromBinding = true,
                showingRemapForSlotId = null,
            )
        } else {
            current
        }
    }
}

internal fun MainShellController.closeControllerSettingsFromBinding() {
    navViewModel.update {
        it.copy(
            showingControllerSettingsFromBinding = false,
            showingRemapForSlotId = null,
        )
    }
}

internal fun MainShellController.openManageConnectionsFromBinding() = requestPlaceSwitch(DishPlace.CONNECTIONS)

internal fun MainShellController.openCustomConnectionFromBinding() = openAddAddressSheet()

internal fun MainShellController.openGamepadForLive(slotId: String) = openGamepadFor(slotId, deps.mainViewModel.uiState.value)

internal fun MainShellController.openTouchpadForLive(slotId: String) = openTouchpadFor(slotId, deps.mainViewModel.uiState.value)

internal fun MainShellController.openSettingsFromDetail() = requestPlaceSwitch(DishPlace.SETTINGS)

internal fun MainShellController.openPadArrangeFromDetail() = deps.nav.toPadArrange(deps.detailViewModel.padArrangeSkin())

internal fun MainShellController.copyConnectionAddress(
    connectionId: String,
    connectionsUi: ConnectionsUiState,
) {
    val address =
        pcDetailUiFor(deps.context, connectionsUi, connectionId)
            ?.address
            ?.takeIf { it.isNotBlank() } ?: return
    val clipboard = deps.context.getSystemService(ClipboardManager::class.java) ?: return
    clipboard.setPrimaryClip(
        ClipData.newPlainText(deps.context.getString(R.string.pc_detail_copy_address), address),
    )
    hooks.performSessionAction(ShellSessionAction.ShowNotice(R.string.pc_detail_address_copied))
}
