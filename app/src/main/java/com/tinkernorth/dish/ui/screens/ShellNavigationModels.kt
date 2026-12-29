// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.MicIndicatorCoordinator
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.composer.ShellEntry
import com.tinkernorth.dish.composer.ShellPlace
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.hotpath.overlay.GamepadActivityHost
import com.tinkernorth.dish.runtime.ForegroundDiscoveryCoordinator
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.system.reportPcShortcutUsed
import com.tinkernorth.dish.source.update.UpdateNotices
import com.tinkernorth.dish.ui.connections.BluetoothHostPairingViewModel
import com.tinkernorth.dish.ui.connections.ConnectionsBlockerFeed
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.ShellModalRegistry
import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.DishDeepLink
import com.tinkernorth.dish.ui.main.LogicalControllerIdentity
import com.tinkernorth.dish.ui.main.MainViewModel

@Immutable
internal data class PendingDeepLink(
    val token: Long,
    val link: DishDeepLink,
)

@Immutable
internal data class AddAddressPrefill(
    val kind: AddHostTargetKind = AddHostTargetKind.SATELLITE,
    val host: String = "",
    val udpPort: String = "",
    val editingConnectionId: String? = null,
)

@Immutable
internal data class PendingUnbindPrompt(
    val slotId: String,
    val controllerName: String,
    val hostName: String,
)

@Immutable
internal data class PendingForgetPrompt(
    val connectionId: String,
    val pcName: String,
    val boundControllerNames: List<String>,
    val alsoStopsTvNote: String? = null,
)

@Immutable
internal data class BindControllerOptionUi(
    val slotId: String,
    val name: String,
    val detail: String,
)

@Immutable
internal data class PendingBindControllerPicker(
    val connectionId: String,
    val pcName: String,
    val options: DishList<BindControllerOptionUi>,
)

@Immutable
internal data class ShellOverlayState(
    val showAddAddressSheet: Boolean = false,
    val addAddressPrefill: AddAddressPrefill? = null,
    val showDiscardNavDialog: Boolean = false,
    val pendingContextUnbind: PendingUnbindPrompt? = null,
    val pendingContextForget: PendingForgetPrompt? = null,
    val pendingBindControllerPicker: PendingBindControllerPicker? = null,
    val streamQualityConnectionId: String? = null,
    val showTvAddControllerDialog: Boolean = false,
    val pendingPairRelay: DishDeepLink.PairRelay? = null,
)

@Immutable
internal data class ShellNavigationState(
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
    val streamQualityConnectionId: String? = null,
    val showAddAddressSheet: Boolean = false,
    val addAddressPrefill: AddAddressPrefill? = null,
    val updateChipDismissed: Boolean = false,
    val pendingNavigation: ShellIntent? = null,
    val pendingDeepLink: PendingDeepLink? = null,
    val pendingContextUnbind: PendingUnbindPrompt? = null,
    val pendingContextForget: PendingForgetPrompt? = null,
    val pendingBindControllerPicker: PendingBindControllerPicker? = null,
    val showTvAddControllerDialog: Boolean = false,
    val pendingPairRelay: DishDeepLink.PairRelay? = null,
) {
    val hasOpenModal: Boolean
        get() =
            showAddAddressSheet ||
                streamQualityConnectionId != null ||
                pendingNavigation != null ||
                pendingContextUnbind != null ||
                pendingContextForget != null ||
                pendingBindControllerPicker != null ||
                showTvAddControllerDialog ||
                pendingPairRelay != null
}

sealed interface ShellSessionAction {
    data object DimNow : ShellSessionAction

    data object FloatTile : ShellSessionAction

    data object Background : ShellSessionAction

    data object ToggleMicMute : ShellSessionAction

    data object RequestAddQsTile : ShellSessionAction

    data class PinPcShortcut(
        val connectionId: String,
        val label: String,
        val kind: ConnectionKind,
    ) : ShellSessionAction

    data class ShowNotice(
        @param:StringRes val messageRes: Int,
    ) : ShellSessionAction

    data class OpenExternalUrl(
        val url: String,
        val title: String,
    ) : ShellSessionAction
}

@Stable
internal interface MainShellActivityHooks {
    fun performSessionAction(action: ShellSessionAction)

    fun requestConnectionDiscovery(promptPermissionOnly: Boolean)

    fun openAppSettings()

    fun addBluetoothHost()

    fun onBlockerAction(blockerId: String)

    fun turnOnNotifications()

    fun requestMicPermission()

    fun pairMoonlight(host: MoonlightHost)

    fun openExternalUrl(url: String)

    fun showUnbindUndoToast(token: UnboundUndoToken)
}

/** Narrow platform bridge for strings, clipboard, and launcher shortcut reporting without exposing [Context] to command handlers. */
@Stable
internal interface ShellPlatformBridge {
    fun string(
        @StringRes resId: Int,
    ): String

    fun string(
        @StringRes resId: Int,
        vararg args: Any,
    ): String

    fun copyToClipboard(
        label: String,
        text: String,
    ): Boolean

    fun pcAddressForCopy(
        connectionsUi: ConnectionsUiState,
        connectionId: String,
    ): String?

    fun reportShortcutUsed(connectionId: String)
}

@Stable
internal class ContextShellPlatformBridge(
    private val context: Context,
) : ShellPlatformBridge {
    override fun string(resId: Int): String = context.getString(resId)

    override fun string(
        resId: Int,
        vararg args: Any,
    ): String = context.getString(resId, *args)

    override fun copyToClipboard(
        label: String,
        text: String,
    ): Boolean {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        return true
    }

    override fun pcAddressForCopy(
        connectionsUi: ConnectionsUiState,
        connectionId: String,
    ): String? =
        pcDetailUiFor(context, connectionsUi, connectionId)
            ?.address
            ?.takeIf(String::isNotBlank)

    override fun reportShortcutUsed(connectionId: String) = reportPcShortcutUsed(context, connectionId)
}

@Stable
internal class MainShellViewModels(
    val main: MainViewModel,
    val connections: ConnectionsViewModel,
    val detail: ControllerDetailViewModel,
    val settings: DishSettingsViewModel,
    val binding: ConfigureBindingsViewModel,
    val btPairing: BluetoothHostPairingViewModel,
)

@Stable
internal class MainShellChromeDeps(
    val snackbarHostState: SnackbarHostState,
    val gamepadHost: GamepadActivityHost? = null,
    val modalRegistry: ShellModalRegistry = ShellModalRegistry(),
)

@Stable
internal class MainShellFeedDeps(
    val play: PlayComposer,
    val micIndicator: MicIndicatorCoordinator,
    val foregroundDiscovery: ForegroundDiscoveryCoordinator,
    val blockerFeed: ConnectionsBlockerFeed,
    val hostFeatures: SatelliteHostFeaturesStore,
    val updateNotices: UpdateNotices,
)

@Stable
internal class MainShellComposeSources(
    val viewModels: MainShellViewModels,
    val sessionVms: MainShellSessionViewModels,
    val dispatcher: ShellCommandDispatcher,
    val hostServices: ShellHostServices,
    val screenServices: ShellScreenServices? = null,
    val feeds: MainShellFeedDeps,
    val chrome: MainShellChromeDeps,
) {
    val snackbarHostState: SnackbarHostState get() = chrome.snackbarHostState
    val gamepadHost: GamepadActivityHost? get() = chrome.gamepadHost
    val modalRegistry: ShellModalRegistry get() = chrome.modalRegistry
    val play: PlayComposer get() = feeds.play
    val micIndicator: MicIndicatorCoordinator get() = feeds.micIndicator
    val foregroundDiscovery: ForegroundDiscoveryCoordinator get() = feeds.foregroundDiscovery
    val blockerFeed: ConnectionsBlockerFeed get() = feeds.blockerFeed
    val hostFeatures: SatelliteHostFeaturesStore get() = feeds.hostFeatures
    val updateNotices: UpdateNotices get() = feeds.updateNotices
}
