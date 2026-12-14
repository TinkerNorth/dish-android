// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import android.content.Context
import androidx.annotation.StringRes
import com.tinkernorth.dish.R
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedBt
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.bluetooth.BtStaleReason
import com.tinkernorth.dish.source.store.BluetoothPermissionBannerStore
import com.tinkernorth.dish.source.system.BluetoothAdapterState
import com.tinkernorth.dish.source.system.BluetoothPermissionState
import com.tinkernorth.dish.source.system.BluetoothPermissionStateObserver
import com.tinkernorth.dish.source.system.NetworkState
import com.tinkernorth.dish.source.system.NetworkStateObserver
import com.tinkernorth.dish.source.system.evaluate
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.screens.ConnectionBlockerUi
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject
import javax.inject.Singleton

internal const val BLOCKER_NETWORK_NONE = "network-none"
internal const val BLOCKER_NETWORK_CELLULAR = "network-cellular"
internal const val BLOCKER_BT_PERMISSION = "bt-permission"
internal const val BLOCKER_BT_ADAPTER_OFF = "bt-adapter-off"
internal const val BLOCKER_BT_ADAPTER_UNSUPPORTED = "bt-adapter-unsupported"
internal const val BLOCKER_BT_STALE_PREFIX = "bt-stale:"

internal data class ConnectionBlockerDescriptor(
    val id: String,
    @param:StringRes val titleRes: Int,
    val titleArg: String? = null,
    @param:StringRes val bodyRes: Int,
    @param:StringRes val actionLabelRes: Int? = null,
    val tone: DishTone = DishTone.WARNING,
)

internal fun buildConnectionBlockerDescriptors(
    network: NetworkState,
    btAdapter: BluetoothAdapterState,
    btPermission: BluetoothPermissionState,
    btBannerDismissed: Boolean,
    staleBt: Map<String, BtStaleReason>,
    rememberedBt: List<RememberedBt>,
): List<ConnectionBlockerDescriptor> =
    buildList {
        networkBlockerFor(network)?.let(::add)
        btPermissionBlockerFor(btPermission, btBannerDismissed)?.let(::add)
        btAdapterBlockerFor(btAdapter)?.let(::add)
        addAll(staleBtBlockers(staleBt, rememberedBt))
    }

private fun networkBlockerFor(network: NetworkState): ConnectionBlockerDescriptor? =
    when (networkBannerFor(network)) {
        NetworkBanner.NO_NETWORK ->
            ConnectionBlockerDescriptor(
                id = BLOCKER_NETWORK_NONE,
                titleRes = R.string.notif_no_network_title,
                bodyRes = R.string.notif_no_network_body,
                actionLabelRes = R.string.action_open_settings,
                tone = DishTone.ERROR,
            )
        NetworkBanner.CELLULAR_ONLY ->
            ConnectionBlockerDescriptor(
                id = BLOCKER_NETWORK_CELLULAR,
                titleRes = R.string.notif_cellular_only_title,
                bodyRes = R.string.notif_cellular_only_body,
                actionLabelRes = R.string.action_open_settings,
                tone = DishTone.WARNING,
            )
        null -> null
    }

private fun btPermissionBlockerFor(
    btPermission: BluetoothPermissionState,
    btBannerDismissed: Boolean,
): ConnectionBlockerDescriptor? =
    evaluate(btPermission, btBannerDismissed)?.let { variant ->
        val copy = btPermissionBannerCopy(variant)
        ConnectionBlockerDescriptor(
            id = BLOCKER_BT_PERMISSION,
            titleRes = copy.titleRes,
            bodyRes = copy.bodyRes,
            actionLabelRes = R.string.action_grant,
            tone = DishTone.WARNING,
        )
    }

private fun btAdapterBlockerFor(btAdapter: BluetoothAdapterState): ConnectionBlockerDescriptor? =
    when (btAdapterBannerFor(btAdapter)) {
        BtAdapterBanner.OFF ->
            ConnectionBlockerDescriptor(
                id = BLOCKER_BT_ADAPTER_OFF,
                titleRes = R.string.notif_bt_adapter_off_title,
                bodyRes = R.string.notif_bt_adapter_off_body,
                actionLabelRes = R.string.action_turn_on,
                tone = DishTone.WARNING,
            )
        BtAdapterBanner.UNSUPPORTED ->
            ConnectionBlockerDescriptor(
                id = BLOCKER_BT_ADAPTER_UNSUPPORTED,
                titleRes = R.string.notif_bt_unsupported_title,
                bodyRes = R.string.notif_bt_unsupported_body,
                actionLabelRes = null,
                tone = DishTone.MUTED,
            )
        null -> null
    }

private fun staleBtBlockers(
    staleBt: Map<String, BtStaleReason>,
    rememberedBt: List<RememberedBt>,
): List<ConnectionBlockerDescriptor> =
    staleBt.entries.sortedBy { it.key }.mapNotNull { (id, reason) ->
        val entry = rememberedBt.firstOrNull { it.id == id } ?: return@mapNotNull null
        val copy = staleBtCopy(reason)
        ConnectionBlockerDescriptor(
            id = "$BLOCKER_BT_STALE_PREFIX$id",
            titleRes = copy.titleRes,
            titleArg = entry.name,
            bodyRes = copy.bodyRes,
            actionLabelRes = R.string.action_open_settings,
            tone = DishTone.WARNING,
        )
    }

internal fun ConnectionBlockerDescriptor.toUi(context: Context): ConnectionBlockerUi =
    ConnectionBlockerUi(
        id = id,
        title = titleArg?.let { context.getString(titleRes, it) } ?: context.getString(titleRes),
        body = context.getString(bodyRes),
        actionLabel = actionLabelRes?.let(context::getString).orEmpty(),
        tone = tone,
    )

/**
 * Exposes live connection prerequisites (Wi-Fi availability, Bluetooth adapter, nearby permissions,
 * and stale Bluetooth bonds) for both the in-shell Connections tab and standalone ConnectionsActivity.
 */
@Singleton
class ConnectionsBlockerFeed
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        networkState: NetworkStateObserver,
        btAdapterState: com.tinkernorth.dish.source.system.BluetoothAdapterStateObserver,
        btPermissionState: BluetoothPermissionStateObserver,
        btPermissionBannerStore: BluetoothPermissionBannerStore,
        btRegistry: BluetoothGamepadRegistry,
        private val store: ConnectionStore,
    ) {
        val blockers: Flow<List<ConnectionBlockerUi>> =
            combine(
                networkState.state,
                btAdapterState.state,
                btPermissionState.state,
                btPermissionBannerStore.state,
                btRegistry.staleBtIds,
            ) { network, btAdapter, btPerm, btDismissed, staleBt ->
                buildConnectionBlockerDescriptors(
                    network = network,
                    btAdapter = btAdapter,
                    btPermission = btPerm,
                    btBannerDismissed = btDismissed,
                    staleBt = staleBt,
                    rememberedBt = store.rememberedBt(),
                ).map { descriptor -> descriptor.toUi(context) }
            }

        /** Looks up the MAC address for a stale-Bluetooth blocker so Settings can open the device sheet. */
        fun staleBtMacForBlocker(blockerId: String): String? {
            if (!blockerId.startsWith(BLOCKER_BT_STALE_PREFIX)) return null
            val connectionId = blockerId.removePrefix(BLOCKER_BT_STALE_PREFIX)
            return store.rememberedBt().firstOrNull { it.id == connectionId }?.mac
        }
    }
