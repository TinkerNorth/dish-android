// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.connections

import android.app.Activity
import android.os.Build
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedBt
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.main.MouseOverlayActivity

internal class ConnectionsSatelliteRows(
    private val activity: Activity,
    private val satellite: SatelliteConnectionManager,
    private val hub: ConnectionCoordinator,
    private val nav: DishNavigator,
    private val notifications: DishNotifications,
    private val pairing: SatellitePairingHost,
) : SatelliteRowListener {
    override fun onConnect(row: SatelliteRow) {
        when (row) {
            is SatelliteRow.Known -> hub.reconnectForThePerson(row.summary.id)
            is SatelliteRow.Discovered -> satellite.connect(row.server)
            is SatelliteRow.Empty -> Unit
        }
    }

    override fun onCancel(id: String) {
        satellite.disconnect(id)
    }

    override fun onRepair(id: String) {
        val remembered = satellite.remembered().firstOrNull { it.id == id } ?: return
        pairing.show(remembered.toDiscovered())
    }

    override fun onOpenMouse(row: SatelliteRow.Known) {
        val slotId = row.summary.boundSlotIds.firstOrNull()
        if (slotId == null && !row.sessionScopedPointer) {
            notifications.info(
                glyph = R.drawable.ic_mouse,
                title = activity.getString(R.string.notif_bind_first_title),
                key = "bind-first",
            )
            return
        }
        nav.toMouse(connectionId = row.summary.id, slotId = slotId ?: MouseOverlayActivity.SLOT_SESSION_POINTER)
    }

    override fun onHowToUpdate(row: SatelliteRow.Known) {
        activity.showProtocolUpdateDialog(
            title = activity.getString(R.string.conn_error_title_satellite_update_required, row.summary.label),
            body = activity.getString(R.string.conn_error_satellite_update_required),
            nav = nav,
            hostId = row.summary.id,
            hostLabel = row.summary.label,
        )
    }

    override fun onUpdateDish(row: SatelliteRow.Known) {
        activity.showProtocolUpdateDialog(
            title = activity.getString(R.string.conn_error_title_app_update_required, row.summary.label),
            body = activity.getString(R.string.conn_error_app_update_required),
            nav = nav,
            hostId = row.summary.id,
            hostLabel = row.summary.label,
        )
    }

    override fun onOpenMenu(row: SatelliteRow.Known) {
        activity.showHostActionMenu(
            title = row.summary.label,
            items = satelliteMenuItems(row),
            listener = SatelliteMenuDispatch(row.summary),
        )
    }

    private inner class SatelliteMenuDispatch(
        private val summary: ConnectionSummary,
    ) : HostMenuListener {
        override fun onAction(action: HostMenuAction) {
            when (action) {
                HostMenuAction.CONNECT -> hub.reconnectForThePerson(summary.id)
                HostMenuAction.DISCONNECT -> satellite.disconnect(summary.id)
                HostMenuAction.PAIR_AGAIN -> onRepair(summary.id)
                HostMenuAction.INSPECT -> nav.toHostInspector(summary.id, summary.label)
                HostMenuAction.FORGET -> hub.forgetConnection(summary.id)
                HostMenuAction.QUIT_SESSION, HostMenuAction.CANCEL -> Unit
            }
        }
    }
}

internal interface BluetoothRowActions {
    fun openBluetoothDeviceDetails(mac: String)

    fun confirmForgetBt(
        id: String,
        entry: RememberedBt,
    )
}

internal class ConnectionsBluetoothRows(
    private val activity: Activity,
    private val btRegistry: BluetoothGamepadRegistry,
    private val store: ConnectionStore,
    private val nav: DishNavigator,
    private val actions: BluetoothRowActions,
) : BluetoothRowListener {
    override fun onConnect(id: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) btRegistry.tryAutoReconnect(id)
    }

    override fun onCancel(id: String) {
        btRegistry.stop(id)
    }

    override fun onRepair(id: String) {
        val entry = store.rememberedBt().firstOrNull { it.id == id } ?: return
        actions.openBluetoothDeviceDetails(entry.mac)
    }

    override fun onOpenMenu(ui: BtRowUi) {
        val summary = ui.summary
        val remembered = store.rememberedBt().firstOrNull { it.id == summary.id }
        activity.showHostActionMenu(
            title = summary.label,
            items = bluetoothMenuItems(live = summary.live, remembered = remembered != null),
            listener = BluetoothMenuDispatch(summary, remembered),
        )
    }

    private inner class BluetoothMenuDispatch(
        private val summary: ConnectionSummary,
        private val remembered: RememberedBt?,
    ) : HostMenuListener {
        override fun onAction(action: HostMenuAction) {
            when (action) {
                HostMenuAction.DISCONNECT -> btRegistry.disconnect(summary.id)
                HostMenuAction.PAIR_AGAIN -> onRepair(summary.id)
                HostMenuAction.INSPECT -> nav.toHostInspector(summary.id, summary.label)
                HostMenuAction.FORGET -> remembered?.let { actions.confirmForgetBt(summary.id, it) }
                HostMenuAction.CANCEL -> btRegistry.stop(summary.id)
                HostMenuAction.CONNECT, HostMenuAction.QUIT_SESSION -> Unit
            }
        }
    }
}

internal interface MoonlightRowActions {
    fun hostFor(id: String): MoonlightHost?

    fun reportMoonlightHostGone(
        label: String,
        id: String,
    )

    fun confirmForgetMoonlight(id: String)
}

internal class ConnectionsMoonlightRows(
    private val activity: Activity,
    private val moonlight: MoonlightConnectionManager,
    private val viewModel: ConnectionsViewModel,
    private val nav: DishNavigator,
    private val actions: MoonlightRowActions,
) : MoonlightRowListener {
    override fun onPairKnown(summary: ConnectionSummary) {
        val host = actions.hostFor(summary.id)
        if (host == null) {
            actions.reportMoonlightHostGone(summary.label, summary.id)
            return
        }
        viewModel.pairMoonlight(host)
    }

    override fun onPairDiscovered(host: MoonlightHost) {
        viewModel.pairMoonlight(host)
    }

    override fun onOpenMouse(row: MoonlightRow.Known) {
        val slotId = row.summary.boundSlotIds.firstOrNull() ?: VIRTUAL_SLOT_ID
        nav.toMouse(connectionId = row.summary.id, slotId = slotId)
    }

    override fun onCancel(id: String) {
        viewModel.cancelMoonlightPairing()
    }

    override fun onOpenMenu(row: MoonlightRow.Known) {
        activity.showHostActionMenu(
            title = row.summary.label,
            items = moonlightMenuItems(row),
            listener = MoonlightMenuDispatch(row.summary),
        )
    }

    private inner class MoonlightMenuDispatch(
        private val summary: ConnectionSummary,
    ) : HostMenuListener {
        override fun onAction(action: HostMenuAction) {
            when (action) {
                HostMenuAction.QUIT_SESSION -> quitHostApp()
                HostMenuAction.PAIR_AGAIN -> onPairKnown(summary)
                HostMenuAction.INSPECT -> nav.toHostInspector(summary.id, summary.label)
                HostMenuAction.FORGET -> actions.confirmForgetMoonlight(summary.id)
                HostMenuAction.CONNECT, HostMenuAction.DISCONNECT, HostMenuAction.CANCEL -> Unit
            }
        }

        private fun quitHostApp() {
            val host = actions.hostFor(summary.id)
            if (host == null) {
                actions.reportMoonlightHostGone(summary.label, summary.id)
            } else {
                moonlight.quitHostApp(host)
            }
        }
    }
}
