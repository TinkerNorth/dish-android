// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ShellEntry
import com.tinkernorth.dish.composer.ShellNavEvent
import com.tinkernorth.dish.ui.connections.ConnectionsUiState

internal fun MainShellController.openEditBindingFor(slotId: String) = requestOpenEditBinding(slotId)

internal fun MainShellController.openControllerSettingsFromBinding(slotId: String) {
    val activeSlot = state.value.editingBindingSlotId?.takeIf(String::isNotBlank) ?: slotId
    dispatchBackStack(ShellNavEvent.PushDetail(ShellEntry.ControllerDetail(activeSlot)), skipDirtyGuard = true)
}

internal fun MainShellController.closeControllerSettingsFromBinding() {
    if (state.value.toShellNavState().topEntry is ShellEntry.ControllerDetail) {
        dispatchBackStack(ShellNavEvent.PopDetail, skipDirtyGuard = true)
    } else {
        navViewModel.update {
            it.copy(
                showingControllerSettingsFromBinding = false,
                showingRemapForSlotId = null,
            )
        }
    }
}

internal fun MainShellController.openManageConnectionsFromBinding() = pushCrossTabFromDetail(DishPlace.CONNECTIONS)

internal fun MainShellController.openCustomConnectionFromBinding() = openAddAddressSheet()

internal fun MainShellController.openGamepadForLive(slotId: String) = openGamepadFor(slotId, deps.mainViewModel.uiState.value)

internal fun MainShellController.openTouchpadForLive(slotId: String) = openTouchpadFor(slotId, deps.mainViewModel.uiState.value)

internal fun MainShellController.openSettingsFromDetail() = pushCrossTabFromDetail(DishPlace.SETTINGS)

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
