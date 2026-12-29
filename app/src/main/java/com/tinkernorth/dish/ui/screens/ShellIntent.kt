// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Immutable
import com.tinkernorth.dish.source.store.RemapButton
import com.tinkernorth.dish.ui.main.DishDeepLink

/**
 * UI intents dispatched from [DishMainShell] into [ShellCommandDispatcher].
 */
@Immutable
sealed interface ShellIntent {
    data class SelectPlace(
        val place: DishPlace,
    ) : ShellIntent

    data object NavigateBack : ShellIntent

    data class OpenDeepLink(
        val deepLink: DishDeepLink,
    ) : ShellIntent

    data object ConfirmDiscardNavigation : ShellIntent

    data object DismissDiscardNavigation : ShellIntent

    data class OpenSessionMouse(
        val connectionId: String?,
    ) : ShellIntent

    data object DimNow : ShellIntent

    data object FloatTile : ShellIntent

    data object KeepInBackground : ShellIntent

    data object ToggleMicMute : ShellIntent

    data object OpenUpdateDownload : ShellIntent

    data object DismissUpdateChip : ShellIntent

    data class OpenEditBinding(
        val slotId: String,
        val preselectedHostId: String? = null,
    ) : ShellIntent

    data object CloseEditBinding : ShellIntent

    data object CloseControllerSettingsFromBinding : ShellIntent

    data class EditBinding(
        val slotId: String,
        val intent: EditBindingIntent,
    ) : ShellIntent

    data class BindingPrimary(
        val slotId: String,
    ) : ShellIntent

    data class BindingEdit(
        val slotId: String,
    ) : ShellIntent

    data class BindingFix(
        val slotId: String,
    ) : ShellIntent

    data class BindingContextMenu(
        val slotId: String,
        val actionId: String,
    ) : ShellIntent

    data class SelectController(
        val slotId: String?,
    ) : ShellIntent

    data class ControllerPrimary(
        val slotId: String,
    ) : ShellIntent

    data class ControllerFix(
        val slotId: String,
    ) : ShellIntent

    data class ControllerContextMenu(
        val slotId: String,
        val actionId: String,
    ) : ShellIntent

    data class ConfirmContextUnbind(
        val slotId: String,
    ) : ShellIntent

    data object DismissContextUnbind : ShellIntent

    data object AddController : ShellIntent

    data object DismissTvAddControllerDialog : ShellIntent

    data object OpenTvBluetoothAccessoryPairing : ShellIntent

    data object DismissPairRelay : ShellIntent

    data object OpenPcFromPairRelay : ShellIntent

    data object CopyPairRelayCode : ShellIntent

    data class Detail(
        val slotId: String,
        val intent: ControllerDetailIntent,
    ) : ShellIntent

    data class SetRemap(
        val slotId: String,
        val source: RemapButton,
        val target: RemapButton,
    ) : ShellIntent

    data class ResetRemaps(
        val slotId: String,
    ) : ShellIntent

    data object CloseRemap : ShellIntent

    data object ScanConnections : ShellIntent

    data object RequestLocalNetworkPermission : ShellIntent

    data object OpenAppSettings : ShellIntent

    data object OpenAddAddressSheet : ShellIntent

    data object DismissAddAddressSheet : ShellIntent

    data object AddBluetoothHost : ShellIntent

    data object OpenGetSatellite : ShellIntent

    data class BlockerAction(
        val blockerId: String,
    ) : ShellIntent

    data class SelectConnection(
        val connectionId: String?,
        val scrollToScreenAndSound: Boolean = false,
    ) : ShellIntent

    data class PlayTile(
        val connectionId: String,
        val appId: String,
    ) : ShellIntent

    data class PlaySoundToggle(
        val connectionId: String,
        val currentlyOn: Boolean,
    ) : ShellIntent

    data class PlayStop(
        val connectionId: String,
    ) : ShellIntent

    data class PlayFix(
        val connectionId: String,
    ) : ShellIntent

    data class PlayContextMenu(
        val connectionId: String,
        val actionId: String,
    ) : ShellIntent

    data class OpenPlayDestination(
        val connectionId: String,
    ) : ShellIntent

    data class PlayLiveAction(
        val connectionId: String,
        val actionId: String,
    ) : ShellIntent

    data class RefreshPlayHost(
        val connectionId: String,
    ) : ShellIntent

    data class OpenAppLibrary(
        val connectionId: String,
    ) : ShellIntent

    data object CloseAppLibrary : ShellIntent

    data class OpenPcStreamQuality(
        val connectionId: String,
    ) : ShellIntent

    data object DismissPcStreamQuality : ShellIntent

    data class ConnectionPrimary(
        val connectionId: String,
    ) : ShellIntent

    data class ConnectionSecondary(
        val connectionId: String,
    ) : ShellIntent

    data class PcContextMenu(
        val connectionId: String,
        val actionId: String,
    ) : ShellIntent

    data class ConfirmContextForget(
        val connectionId: String,
    ) : ShellIntent

    data object DismissContextForget : ShellIntent

    data class PcDetail(
        val connectionId: String,
        val intent: PcDetailIntent,
    ) : ShellIntent

    data object DismissBindControllerPicker : ShellIntent

    data class SelectBindControllerFromPicker(
        val slotId: String,
        val connectionId: String,
    ) : ShellIntent

    data class SubmitPairingPin(
        val pin: String,
    ) : ShellIntent

    data object RetryPairingApproval : ShellIntent

    data class SaveDeviceName(
        val name: String,
    ) : ShellIntent

    data object DismissPairingSheet : ShellIntent

    data class Settings(
        val intent: SettingsIntent,
    ) : ShellIntent
}
