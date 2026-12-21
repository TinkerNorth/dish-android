// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

internal fun MainShellController.openEditBindingFor(slotId: String) = requestOpenEditBinding(slotId)

internal fun MainShellController.openManageConnectionsFromBinding() = requestPlaceSwitch(DishPlace.CONNECTIONS)

internal fun MainShellController.openCustomConnectionFromBinding() = openAddAddressSheet()

internal fun MainShellController.openGamepadForLive(slotId: String) = openGamepadFor(slotId, deps.mainViewModel.uiState.value)

internal fun MainShellController.openTouchpadForLive(slotId: String) = openTouchpadFor(slotId, deps.mainViewModel.uiState.value)

internal fun MainShellController.openSettingsFromDetail() = requestPlaceSwitch(DishPlace.SETTINGS)

internal fun MainShellController.openPadArrangeFromDetail() = deps.nav.toPadArrange(deps.detailViewModel.padArrangeSkin())
