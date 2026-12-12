// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.connections

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.linkTierFor
import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.DishNotification
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.databinding.ActivityConnectionsBinding
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedBt
import com.tinkernorth.dish.source.bluetooth.BluetoothDeviceScanner
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.bluetooth.BtStaleReason
import com.tinkernorth.dish.source.connection.ConnectionEvent
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.generatePin
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.notification.dishSnackbar
import com.tinkernorth.dish.source.store.BluetoothPermissionBannerStore
import com.tinkernorth.dish.source.system.BluetoothAdapterState
import com.tinkernorth.dish.source.system.BluetoothAdapterStateObserver
import com.tinkernorth.dish.source.system.BluetoothPermissionBannerVariant
import com.tinkernorth.dish.source.system.BluetoothPermissionStateObserver
import com.tinkernorth.dish.source.system.NetworkState
import com.tinkernorth.dish.source.system.NetworkStateObserver
import com.tinkernorth.dish.source.system.PERMISSION
import com.tinkernorth.dish.source.system.evaluate
import com.tinkernorth.dish.source.system.isGranted
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.ConnectionErrorWords
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.StaticViewAdapter
import com.tinkernorth.dish.ui.common.appCloseRequestedText
import com.tinkernorth.dish.ui.common.applyDishActivityTransitions
import com.tinkernorth.dish.ui.common.applyDishSystemBars
import com.tinkernorth.dish.ui.common.connectionErrorWords
import com.tinkernorth.dish.ui.common.moonlightErrorText
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.openBluetoothSettings
import com.tinkernorth.dish.ui.common.setLoading
import com.tinkernorth.dish.ui.common.setupDishToolbar
import com.tinkernorth.dish.ui.donate.attachDonatePill
import com.tinkernorth.dish.ui.main.ContextStringLookup
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class ConnectionsActivity : BaseGamepadHostActivity() {
    @Inject lateinit var satellite: SatelliteConnectionManager

    @Inject lateinit var btRegistry: BluetoothGamepadRegistry

    @Inject lateinit var btScanner: BluetoothDeviceScanner

    @Inject lateinit var hub: ConnectionCoordinator

    @Inject lateinit var moonlight: com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager

    @Inject lateinit var store: ConnectionStore

    @Inject lateinit var btAdapterState: BluetoothAdapterStateObserver

    @Inject lateinit var btPermissionState: BluetoothPermissionStateObserver

    @Inject lateinit var btPermissionBannerStore: BluetoothPermissionBannerStore

    @Inject lateinit var networkState: NetworkStateObserver

    private lateinit var binding: ActivityConnectionsBinding
    private val viewModel: ConnectionsViewModel by viewModels()
    private val nav by lazy { DishNavigator(this) }

    private lateinit var satelliteHeader: SectionHeaderAdapter
    private lateinit var bluetoothHeader: SectionHeaderAdapter
    private lateinit var moonlightHeader: SectionHeaderAdapter
    private lateinit var satelliteList: SatelliteListAdapter
    private lateinit var bluetoothList: BluetoothListAdapter
    private lateinit var moonlightList: MoonlightListAdapter

    private inner class SatelliteRows : SatelliteRowListener {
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
            satellitePairing.show(remembered.toDiscovered())
        }

        override fun onOpenMouse(row: SatelliteRow.Known) {
            val slotId = row.summary.boundSlotIds.firstOrNull()
            if (slotId == null) {
                notifications.info(
                    glyph = R.drawable.ic_mouse,
                    title = getString(R.string.notif_bind_first_title),
                    key = "bind-first",
                )
                return
            }
            nav.toMouse(connectionId = row.summary.id, slotId = slotId)
        }

        override fun onHowToUpdate(row: SatelliteRow.Known) {
            showProtocolUpdateDialog(
                title = getString(R.string.conn_error_title_satellite_update_required, row.summary.label),
                body = getString(R.string.conn_error_satellite_update_required),
                nav = nav,
                hostId = row.summary.id,
                hostLabel = row.summary.label,
            )
        }

        override fun onUpdateDish(row: SatelliteRow.Known) {
            showProtocolUpdateDialog(
                title = getString(R.string.conn_error_title_app_update_required, row.summary.label),
                body = getString(R.string.conn_error_app_update_required),
                nav = nav,
                hostId = row.summary.id,
                hostLabel = row.summary.label,
            )
        }

        override fun onOpenMenu(row: SatelliteRow.Known) {
            showHostActionMenu(
                title = row.summary.label,
                items = satelliteMenuItems(row),
                listener = SatelliteMenuDispatch(row.summary),
            )
        }
    }

    private inner class SatelliteMenuDispatch(
        private val summary: ConnectionSummary,
    ) : HostMenuListener {
        override fun onAction(action: HostMenuAction) {
            when (action) {
                HostMenuAction.CONNECT -> hub.reconnectForThePerson(summary.id)
                HostMenuAction.DISCONNECT -> satellite.disconnect(summary.id)
                HostMenuAction.PAIR_AGAIN -> satelliteRowListener.onRepair(summary.id)
                HostMenuAction.INSPECT -> nav.toHostInspector(summary.id, summary.label)
                HostMenuAction.FORGET -> hub.forgetConnection(summary.id)
                HostMenuAction.QUIT_SESSION, HostMenuAction.CANCEL -> Unit
            }
        }
    }

    private val satelliteRowListener = SatelliteRows()

    private inner class BluetoothRows : BluetoothRowListener {
        override fun onConnect(id: String) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) btRegistry.tryAutoReconnect(id)
        }

        override fun onCancel(id: String) {
            btRegistry.stop(id)
        }

        override fun onRepair(id: String) {
            val entry = store.rememberedBt().firstOrNull { it.id == id } ?: return
            openBluetoothDeviceDetails(entry.mac)
        }

        override fun onOpenMenu(ui: BtRowUi) {
            val summary = ui.summary
            val remembered = store.rememberedBt().firstOrNull { it.id == summary.id }
            showHostActionMenu(
                title = summary.label,
                items = bluetoothMenuItems(live = summary.live, remembered = remembered != null),
                listener = BluetoothMenuDispatch(summary, remembered),
            )
        }
    }

    private inner class BluetoothMenuDispatch(
        private val summary: ConnectionSummary,
        private val remembered: RememberedBt?,
    ) : HostMenuListener {
        override fun onAction(action: HostMenuAction) {
            when (action) {
                HostMenuAction.DISCONNECT -> btRegistry.disconnect(summary.id)
                HostMenuAction.PAIR_AGAIN -> bluetoothRowListener.onRepair(summary.id)
                HostMenuAction.INSPECT -> nav.toHostInspector(summary.id, summary.label)
                HostMenuAction.FORGET -> remembered?.let { confirmForgetBt(summary.id, it) }
                HostMenuAction.CANCEL -> btRegistry.stop(summary.id)
                HostMenuAction.CONNECT, HostMenuAction.QUIT_SESSION -> Unit
            }
        }
    }

    private val bluetoothRowListener = BluetoothRows()

    private var btAdapterBannerId: Long? = null
    private var localNetworkBannerId: Long? = null

    private var localNetworkPrompted = false

    private val btPermissionBanner = BtPermissionBanner()

    private val connectionBanners = ConnectionBanners()

    private var pendingBtRegistration: PendingBtRegistration? = null

    private var addAfterPermission = false

    private var discoverabilityExpiryJob: Job? = null

    // Set before launching the discoverability prompt so the result routes back to the active
    // caller (the new wait-for-host-first flow), bypassing the legacy pendingBtRegistration path.
    private var discoverableCallback: ((granted: Boolean, durationSec: Int) -> Unit)? = null

    private val satellitePairing = SatellitePairing()

    private inner class MoonlightRows : MoonlightRowListener {
        override fun onPairKnown(summary: ConnectionSummary) {
            val host = hostFor(summary.id)
            if (host == null) {
                reportMoonlightHostGone(summary.label, summary.id)
                return
            }
            viewModel.pairMoonlight(host)
        }

        override fun onPairDiscovered(host: com.tinkernorth.dish.core.net.moonlight.MoonlightHost) {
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
            showHostActionMenu(
                title = row.summary.label,
                items = moonlightMenuItems(row),
                listener = MoonlightMenuDispatch(row.summary),
            )
        }
    }

    private inner class MoonlightMenuDispatch(
        private val summary: ConnectionSummary,
    ) : HostMenuListener {
        override fun onAction(action: HostMenuAction) {
            when (action) {
                HostMenuAction.QUIT_SESSION -> quitHostApp()
                HostMenuAction.PAIR_AGAIN -> moonlightRowListener.onPairKnown(summary)
                HostMenuAction.INSPECT -> nav.toHostInspector(summary.id, summary.label)
                HostMenuAction.FORGET -> confirmForgetMoonlight(summary.id)
                HostMenuAction.CONNECT, HostMenuAction.DISCONNECT, HostMenuAction.CANCEL -> Unit
            }
        }

        private fun quitHostApp() {
            val host = hostFor(summary.id)
            if (host == null) {
                reportMoonlightHostGone(summary.label, summary.id)
            } else {
                moonlight.quitHostApp(host)
            }
        }
    }

    private val moonlightRowListener = MoonlightRows()

    private var moonlightPinDialog: AlertDialog? = null

    // The prompt the dialog on screen shows, so a state that did not change does not reopen it.
    private var shownMoonlightPin: MoonlightPinPrompt? = null

    private val btPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ -> onBtPermissionResult() }

    private val btDiscoverableLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult(), ::onDiscoverableResult)

    private val localNetworkPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission(), ::onLocalNetworkPermission)

    private fun onBtPermissionResult() {
        btPermissionState.refresh()
        val continueToAdd = addAfterPermission
        addAfterPermission = false
        if (continueToAdd && !btPermissionState.state.value.connectMissing) {
            showProfilePicker()
        }
    }

    private fun onDiscoverableResult(result: ActivityResult) {
        val granted = result.resultCode != Activity.RESULT_CANCELED
        // RESULT_OK for this intent carries the granted duration in seconds; fall back to our request.
        val durationSec = if (result.resultCode > 0) result.resultCode else DISCOVERABLE_SECONDS
        val callback = discoverableCallback
        discoverableCallback = null
        if (callback != null) {
            callback(granted, durationSec)
            return
        }
        val pending = pendingBtRegistration
        pendingBtRegistration = null
        if (!granted || pending == null) {
            notifyDiscoverabilityDenied()
            return
        }
        btRegistry.start(pending.tempId, pending.profile, pending.autoConnectMac)
        armDiscoverabilityExpiryTimer(pending.tempId)
    }

    private fun onLocalNetworkPermission(granted: Boolean) {
        if (granted) {
            dismissLocalNetworkBanner()
            satellite.startDiscovery()
            moonlight.startDiscovery()
        } else {
            showLocalNetworkBanner()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityConnectionsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        installGamepadHost(binding.root)
        setupDishToolbar(binding.toolbar)
        applyDishSystemBars(binding.root)
        applyDishActivityTransitions()
        attachDonatePill()
        setupList()

        observeSatelliteHub()
        observeSystemStateBanners()
        observeBluetoothRegistry()

        handlePairPromptIntent(intent)
    }

    private fun observeSatelliteHub() {
        observeUiState()
        observeSatelliteEvents()
        observeMoonlightEvents()
    }

    private fun observeUiState() {
        observeWhileStarted(viewModel.ui) { state -> renderConnections(state) }
        observeWhileStarted(viewModel.moonlightPin, ::renderMoonlightPin)
    }

    private fun renderConnections(state: ConnectionsUiState) {
        render(state)
        binding.btnScanAll.setLoading(
            state.scanning || state.moonlightScanning,
            getString(R.string.action_scanning),
            getString(R.string.action_scan),
        )
        // The success path emits no ConnectionEvent, so the PIN dialog is dismissed off state.
        satellitePairing.dismissIfPaired(state)
    }

    private fun observeSatelliteEvents() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                satellite.events.collect(::onSatelliteEvent)
            }
        }
    }

    private fun onSatelliteEvent(ev: ConnectionEvent) {
        when (ev) {
            is ConnectionEvent.Error -> onConnectionError(connectionErrorWords(ev.error, ContextStringLookup(this)))
            is ConnectionEvent.PairingRequired -> satellitePairing.show(ev.server)
        }
    }

    private fun observeMoonlightEvents() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                moonlight.events.collect(::onMoonlightEvent)
            }
        }
    }

    private fun onMoonlightEvent(ev: MoonlightConnectionEvent) {
        when (ev) {
            // The view model holds the PIN, so a screen recreated mid-pairing shows it too.
            is MoonlightConnectionEvent.PairingPinReady -> Unit
            is MoonlightConnectionEvent.Paired -> onMoonlightPaired(ev)
            is MoonlightConnectionEvent.PairingFailed -> onMoonlightPairingFailed(ev)
            is MoonlightConnectionEvent.AppCloseRequested -> onMoonlightAppCloseRequested(ev)
            is MoonlightConnectionEvent.Error -> onMoonlightError(ev)
            // Every remaining event belongs to a session, and a session belongs to a binding; the
            // binding screen renders them where the user can act on them.
            else -> Unit
        }
    }

    // A pairing that succeeds has to LOOK like it succeeded. A host that already trusts this
    // device answers without a PIN, so there is no dialog to dismiss and the row's chip is the
    // only other feedback there would be.
    private fun onMoonlightPaired(ev: MoonlightConnectionEvent.Paired) {
        notifications.info(
            glyph = R.drawable.ic_pc_monitor,
            title = getString(R.string.ml_paired_title, ev.host.name),
            body = getString(R.string.ml_paired_body),
            key = "moonlight-paired",
        )
    }

    private fun onMoonlightPairingFailed(ev: MoonlightConnectionEvent.PairingFailed) {
        Log.w(TAG, "pairing with ${ev.host.address} failed: ${ev.reason}")
        notifications.error(
            glyph = R.drawable.ic_pc_monitor,
            title = getString(R.string.ml_pair_failed_title, ev.host.name),
            body = getString(R.string.ml_pair_failed_body),
        )
    }

    private fun onMoonlightAppCloseRequested(ev: MoonlightConnectionEvent.AppCloseRequested) {
        notifications.info(
            glyph = R.drawable.ic_pc_monitor,
            title = getString(R.string.section_moonlight_hosts),
            body = appCloseRequestedText(ev.host.name, ContextStringLookup(this)),
            key = "moonlight-notice",
        )
    }

    private fun onMoonlightError(ev: MoonlightConnectionEvent.Error) {
        notifications.error(
            glyph = R.drawable.ic_pc_monitor,
            title = getString(R.string.section_moonlight_hosts),
            body = moonlightErrorText(ev.error, ContextStringLookup(this)),
        )
    }

    private fun observeSystemStateBanners() {
        observeWhileStarted(btAdapterState.state) { state -> applyBtAdapterBanner(state) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                val bannerFlow =
                    combine(
                        btPermissionState.state,
                        btPermissionBannerStore.state,
                    ) { permission, dismissed ->
                        evaluate(permission, dismissed)
                    }
                bannerFlow.collect { variant -> btPermissionBanner.apply(variant) }
            }
        }
        observeWhileStarted(networkState.state) { state -> connectionBanners.applyNetwork(state) }
    }

    private fun observeBluetoothRegistry() {
        observeWhileStarted(btRegistry.staleBtIds) { stale -> connectionBanners.applyStaleBt(stale) }
        observeWhileStarted(btRegistry.errors) { msg ->
            notifications.error(
                title = "Bluetooth",
                body = msg,
                glyph = R.drawable.ic_bluetooth_off,
                action =
                    DishNotification.Action(
                        label = getString(R.string.action_retry),
                    ) { requestBtPermissions(continueToAdd = true) },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handlePairPromptIntent(intent)
    }

    private fun handlePairPromptIntent(intent: Intent) {
        val targetId = intent.getStringExtra(EXTRA_PAIR_PROMPT_FOR_ID) ?: return
        val remembered = satellite.remembered().firstOrNull { it.id == targetId } ?: return
        satellitePairing.show(remembered.toDiscovered())
        intent.removeExtra(EXTRA_PAIR_PROMPT_FOR_ID)
    }

    override fun onStart() {
        super.onStart()
        ensureLocalNetworkThenDiscover()
    }

    private fun setupList() {
        binding.btnScanAll.setOnClickListener { ensureLocalNetworkThenDiscover(userInitiated = true) }
        buildSectionHeaders()
        satelliteList = SatelliteListAdapter(satelliteRowListener)
        bluetoothList = BluetoothListAdapter(bluetoothRowListener)
        moonlightList = MoonlightListAdapter(moonlightRowListener)

        val single = binding.rvConnections
        if (single != null) {
            single.bindConnectionColumn(oneColumnAdapter())
            return
        }
        binding.rvSatellites?.bindConnectionColumn(ConcatAdapter(satelliteHeader, satelliteList))
        binding.rvBluetooth?.bindConnectionColumn(ConcatAdapter(bluetoothHeader, bluetoothList))
    }

    private fun buildSectionHeaders() {
        satelliteHeader =
            SectionHeaderAdapter(
                R.drawable.ic_satellite,
                R.string.section_satellites,
                R.string.action_add,
                tier = linkTierFor(ConnectionKind.SATELLITE),
            ) { showAddSatelliteDialog() }
        bluetoothHeader =
            SectionHeaderAdapter(
                R.drawable.ic_bluetooth,
                R.string.section_bluetooth_hosts,
                R.string.action_add,
                tier = linkTierFor(ConnectionKind.BLUETOOTH),
            ) { requestBtPermissions(continueToAdd = true) }
        moonlightHeader =
            SectionHeaderAdapter(
                R.drawable.ic_pc_monitor,
                R.string.section_moonlight_hosts,
                R.string.action_add,
                tier = linkTierFor(ConnectionKind.MOONLIGHT),
            ) { showAddMoonlightDialog() }
    }

    // Narrow layouts stack every section in one scroller, dividers included.
    private fun oneColumnAdapter(): ConcatAdapter =
        ConcatAdapter(
            satelliteHeader,
            satelliteList,
            StaticViewAdapter(R.layout.item_connection_divider),
            moonlightHeader,
            moonlightList,
            StaticViewAdapter(R.layout.item_connection_divider),
            bluetoothHeader,
            bluetoothList,
        )

    private fun RecyclerView.bindConnectionColumn(concat: ConcatAdapter) {
        layoutManager = LinearLayoutManager(this@ConnectionsActivity)
        adapter = concat
        setHasFixedSize(true)
        (itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false
    }

    private fun render(state: ConnectionsUiState) {
        satelliteList.submitList(
            state.satelliteRows.ifEmpty { listOf(SatelliteRow.Empty(satelliteEmptyMessage(state.lastScanAtMs))) },
        )
        val rows =
            state.bluetoothSummaries.map { c ->
                BluetoothRow.Item(
                    BtRowUi(
                        summary = c,
                        connectingLabel = if (c.live == LinkState.Connecting) btConnectingLabel(c.id) else null,
                        secondaryIsForget = c.id in state.rememberedBtIds,
                    ),
                )
            }
        bluetoothList.submitList(rows.ifEmpty { listOf(BluetoothRow.Empty(getString(R.string.bt_hosts_empty))) })
        moonlightList.submitList(
            state.moonlightRows.ifEmpty { listOf(MoonlightRow.Empty(getString(R.string.moonlight_hosts_empty))) },
        )
    }

    private fun satelliteEmptyMessage(lastScanAtMs: Long?): String =
        when (val copy = discoveryEmptyCopy(lastScanAtMs)) {
            DiscoveryEmptyCopy.NeverScanned -> getString(R.string.discovery_empty_never_scanned)
            is DiscoveryEmptyCopy.NoResultsAt -> getString(R.string.discovery_empty_no_results, copy.clock)
        }

    private fun btConnectingLabel(id: String): String = getString(btConnectingLabelRes(btRegistry.state(id)))

    private fun confirmForgetBt(
        id: String,
        entry: RememberedBt,
    ) {
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.dialog_forget_bt_title, entry.name))
            .setMessage(getString(R.string.dialog_forget_bt_message))
            .setPositiveButton(R.string.dialog_forget_bt_positive) { _, _ -> forgetBtAndOpenDetails(id, entry.mac) }
            .setNegativeButton(R.string.dialog_forget_bt_negative) { _, _ -> commitForgetBt(id) }
            .setNeutralButton(R.string.action_cancel, null)
            .show()
    }

    private fun forgetBtAndOpenDetails(
        id: String,
        mac: String,
    ) {
        commitForgetBt(id)
        openBluetoothDeviceDetails(mac)
    }

    private fun commitForgetBt(id: String) {
        btRegistry.stop(id)
        hub.forgetConnection(id)
    }

    private fun openBluetoothDeviceDetails(mac: String) {
        val fallback = Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            startActivity(fallback)
            return
        }
        val deepLink =
            Intent(ACTION_BT_DEVICE_DETAILS).apply {
                putExtra(EXTRA_DEVICE_ADDRESS, mac)
                data = "bt-mac:$mac".toUri()
            }
        runCatching { startActivity(deepLink) }
            .onFailure { startActivity(fallback) }
    }

    private fun requestBtPermissions(continueToAdd: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            notifyBtUnsupported()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val needed =
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN,
                ).filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
            if (needed.isNotEmpty()) {
                addAfterPermission = continueToAdd
                btPermissionLauncher.launch(needed.toTypedArray())
                return
            }
        }
        if (continueToAdd) showProfilePicker()
    }

    private fun showProfilePicker() {
        val profiles = GamepadProfile.entries
        val names = profiles.map { it.profileName }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.dialog_controller_profile_title)
            .setItems(names) { _, which -> onBtProfileChosen(profiles[which]) }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    private fun onBtProfileChosen(profile: GamepadProfile) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            startBtRegistration(profile)
            return
        }
        val tempId = "bt-pending-${System.currentTimeMillis()}"
        requestDiscoverable { granted, durationSec -> onPickerDiscoverable(profile, tempId, granted, durationSec) }
    }

    // A granted prompt starts advertising before the picker opens, so the countdown it shows is
    // already running; a refused one opens the picker with its wait button live instead.
    private fun onPickerDiscoverable(
        profile: GamepadProfile,
        tempId: String,
        granted: Boolean,
        durationSec: Int,
    ) {
        val discoverableUntilMs =
            if (granted) {
                btRegistry.start(tempId, profile, autoConnectMac = null)
                armDiscoverabilityExpiryTimer(tempId)
                System.currentTimeMillis() + durationSec * MS_PER_SECOND
            } else {
                null
            }
        showDevicePicker(profile, tempId, discoverableUntilMs)
    }

    private fun requestDiscoverable(onResult: (granted: Boolean, durationSec: Int) -> Unit) {
        discoverableCallback = onResult
        val intent =
            Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, DISCOVERABLE_SECONDS)
            }
        btDiscoverableLauncher.launch(intent)
    }

    private fun showDevicePicker(
        profile: GamepadProfile,
        tempId: String,
        initialDiscoverableUntilMs: Long?,
    ) {
        DevicePickerSession(profile, tempId, initialDiscoverableUntilMs).show()
    }

    private inner class DevicePickerSession(
        private val profile: GamepadProfile,
        private val tempId: String,
        initialDiscoverableUntilMs: Long?,
    ) {
        // Inflated against the activity's content root so layout params resolve without attaching.
        private val view =
            layoutInflater.inflate(
                R.layout.dialog_bt_device_picker,
                findViewById<ViewGroup>(android.R.id.content),
                false,
            )
        private val container = view.findViewById<LinearLayout>(R.id.deviceContainer)
        private val progress = view.findViewById<TextView>(R.id.scanProgress)
        private val empty = view.findViewById<TextView>(R.id.deviceEmpty)
        private val discovery = hostDiscoveryFor(Build.VERSION.SDK_INT, btPermissionState.state.value)
        private var discoverableUntilMs = initialDiscoverableUntilMs

        // Hosts already linked before this attempt; a newly connected id means our host arrived.
        private var baselineConnected = connectedIds()

        private val dialog = pickerDialogBuilder().create()

        private fun pickerDialogBuilder(): MaterialAlertDialogBuilder {
            val builder =
                MaterialAlertDialogBuilder(this@ConnectionsActivity)
                    .setTitle(R.string.dialog_bt_device_title)
                    .setView(view)
                    .setNeutralButton(R.string.bt_wait_for_host, null)
                    .setNegativeButton(R.string.action_cancel, null)
            if (discovery.offersBluetoothSettings) builder.setPositiveButton(R.string.bt_open_bluetooth_settings, null)
            return builder
        }

        fun show() {
            showDiscoveryNote()
            val job =
                lifecycleScope.launch {
                    launch { collectScan() }
                    launch { tickCountdown() }
                    launch { dismissOnConnect() }
                }
            dialog.setOnDismissListener { job.cancel() }
            dialog.setOnShowListener { onWaitDialogShown() }
            dialog.show()
        }

        private fun showDiscoveryNote() {
            val note = view.findViewById<TextView>(R.id.scanNote)
            val text = hostDiscoveryNote(discovery)
            note.isVisible = text != null
            if (text != null) note.setText(text)
        }

        // The neutral and positive buttons are wired after show() so they can be pressed without
        // closing the dialog.
        private fun onWaitDialogShown() {
            refreshWaitButton()
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { onWaitForHostClicked() }
            if (discovery.offersBluetoothSettings) {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener { openBluetoothSettings() }
            }
        }

        private fun connectedIds(): Set<String> {
            val slots = btRegistry.states.value
            return slots.filterValues { it.connected }.keys
        }

        private fun remainingSeconds(): Int = secondsLeft(discoverableUntilMs, System.currentTimeMillis())

        private fun refreshWaitButton() {
            val button = dialog.getButton(AlertDialog.BUTTON_NEUTRAL) ?: return
            if (remainingSeconds() > 0) {
                button.isEnabled = false
                button.text = getString(R.string.bt_waiting_for_host_timer, remainingSeconds())
            } else {
                discoverableUntilMs = null
                button.isEnabled = true
                button.text = getString(R.string.bt_wait_for_host)
            }
        }

        private fun beginRegistration(
            autoConnectMac: String?,
            durationSec: Int,
        ) {
            discoverableUntilMs = System.currentTimeMillis() + durationSec * MS_PER_SECOND
            btRegistry.start(tempId, profile, autoConnectMac)
            armDiscoverabilityExpiryTimer(tempId)
            baselineConnected = connectedIds()
            refreshWaitButton()
        }

        private fun onWaitForHostClicked() {
            requestDiscoverable { granted, durationSec -> onWaitDiscoverable(granted, durationSec) }
        }

        private fun onWaitDiscoverable(
            granted: Boolean,
            durationSec: Int,
        ) {
            if (granted) beginRegistration(autoConnectMac = null, durationSec) else refreshWaitButton()
        }

        private fun onDevicePicked(mac: String) {
            if (remainingSeconds() > 0) {
                btRegistry.start(tempId, profile, mac)
                dialog.dismiss()
                return
            }
            requestDiscoverable { granted, durationSec -> onDeviceDiscoverable(mac, granted, durationSec) }
        }

        private fun onDeviceDiscoverable(
            mac: String,
            granted: Boolean,
            durationSec: Int,
        ) {
            if (granted) {
                beginRegistration(mac, durationSec)
                dialog.dismiss()
            } else {
                refreshWaitButton()
            }
        }

        private suspend fun collectScan() {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                btScanner.start(discovery.scansInApp)
                try {
                    btScanner.state.collect { renderScan(it) }
                } finally {
                    btScanner.stop()
                }
            }
        }

        private fun renderScan(state: BluetoothDeviceScanner.State) {
            progress.visibility = if (state.scanning) View.VISIBLE else View.GONE
            empty.visibility = if (state.devices.isEmpty() && !state.scanning) View.VISIBLE else View.GONE
            renderDeviceRows(container, state.devices) { onDevicePicked(it.mac) }
        }

        private suspend fun tickCountdown() {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    refreshWaitButton()
                    delay(COUNTDOWN_TICK_MS)
                }
            }
        }

        private suspend fun dismissOnConnect() {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                btRegistry.states.collect(::dismissIfNewConnection)
            }
        }

        private fun dismissIfNewConnection(states: Map<String, BluetoothGamepadRegistry.SlotState>) {
            val connectedNow = states.filterValues { it.connected }.keys
            if ((connectedNow - baselineConnected).isNotEmpty()) dialog.dismiss()
        }
    }

    private fun renderDeviceRows(
        container: LinearLayout,
        devices: List<BluetoothDeviceScanner.Device>,
        onPick: (BluetoothDeviceScanner.Device) -> Unit,
    ) {
        container.removeAllViews()
        for (device in devices) {
            val row = layoutInflater.inflate(R.layout.row_bt_device, container, false)
            row.findViewById<TextView>(R.id.tvDeviceName).text =
                device.name?.takeIf { it.isNotBlank() } ?: device.mac
            row.findViewById<TextView>(R.id.tvDeviceTag).setText(
                if (device.bonded) R.string.bt_device_tag_paired else R.string.bt_device_tag_available,
            )
            row.setOnClickListener { onPick(device) }
            container.addView(row)
        }
    }

    private fun startBtRegistration(
        profile: GamepadProfile,
        autoConnectMac: String? = null,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val tempId = "bt-pending-${System.currentTimeMillis()}"
        // Defer HID registration until discoverability granted, else slot sits "Acquiring…" on deny.
        pendingBtRegistration = PendingBtRegistration(tempId, profile, autoConnectMac)
        val intent =
            Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, DISCOVERABLE_SECONDS)
            }
        btDiscoverableLauncher.launch(intent)
    }

    private data class PendingBtRegistration(
        val tempId: String,
        val profile: GamepadProfile,
        val autoConnectMac: String? = null,
    )

    // ── Moonlight host flow ─────────────────────────────────────────────────

    // The hosts screen owns trust and nothing else: pairing, forgetting, and the
    // escape hatch that closes an app the host is holding. The controller type,
    // the app, and the session itself belong to the binding.
    private fun reportMoonlightHostGone(
        label: String,
        id: String,
    ) {
        Log.w(TAG, "no Moonlight host behind $id; the row is stale")
        notifications.error(
            glyph = R.drawable.ic_pc_monitor,
            title = getString(R.string.ml_state_unreachable_title, label),
            body = getString(R.string.ml_host_gone_body),
        )
    }

    // Forget is UNILATERAL: the protocol has no unpair verb, so the host keeps its own
    // record of this device until a human removes it there. The confirmation says so,
    // mirroring the Bluetooth one, which has the same shape of half-truth to tell.
    private fun confirmForgetMoonlight(id: String) {
        val label = hub.summary(id)?.label ?: id
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.dialog_forget_moonlight_title, label))
            .setMessage(getString(R.string.dialog_forget_moonlight_message, label))
            .setPositiveButton(R.string.action_forget_short) { _, _ -> hub.forgetConnection(id) }
            .setNegativeButton(R.string.dialog_forget_bt_negative, null)
            .show()
    }

    private fun hostFor(id: String): com.tinkernorth.dish.core.net.moonlight.MoonlightHost? =
        moonlight.get(id)?.host?.value
            ?: moonlight.remembered.value
                .firstOrNull { it.id == id }
                ?.toHost()
            ?: moonlight.discovered.value.firstOrNull { it.id == id }

    // The PIN dialog follows the view model: it opens for a pairing's PIN, closes when the pairing
    // ends, and opens again on a screen recreated while it runs.
    private fun renderMoonlightPin(prompt: MoonlightPinPrompt?) {
        if (prompt == shownMoonlightPin) return
        shownMoonlightPin = prompt
        moonlightPinDialog?.dismiss()
        if (prompt != null) showMoonlightPinDialog(prompt)
    }

    private fun showMoonlightPinDialog(prompt: MoonlightPinPrompt) {
        val message = getString(R.string.ml_pair_pin_body, prompt.pin, prompt.hostName) + "\n\n" + getString(R.string.ml_pair_waiting)
        moonlightPinDialog =
            MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.moonlight_pin_title, prompt.hostName))
                .setMessage(message)
                .setNegativeButton(R.string.action_cancel) { _, _ -> viewModel.cancelMoonlightPairing() }
                // Back, or a tap beside the dialog, is the same Cancel: a pairing left running behind a
                // closed dialog would hold phase 1 open for the PIN window with no way to end it.
                .setOnCancelListener { viewModel.cancelMoonlightPairing() }
                .setOnDismissListener { moonlightPinDialog = null }
                .show()
    }

    override fun onDestroy() {
        // The dialog is this window's; the pairing it shows is the view model's, and the screen
        // recreated after a rotation opens it again.
        moonlightPinDialog?.dismiss()
        super.onDestroy()
    }

    // A pairing in flight owns the error: it belongs in the dialog the user is looking at, not in
    // a banner behind it.
    private fun onConnectionError(words: ConnectionErrorWords) {
        if (satellitePairing.showError(words.body)) return
        notifications.error(
            glyph = R.drawable.ic_satellite_off,
            title = getString(words.title, satellitePairing.serverName ?: getString(R.string.satellite_fallback_name)),
            body = words.body,
        )
    }

    private fun notifyDiscoverabilityDenied() {
        btRegistry.stopAll()
        notifications.warn(
            glyph = R.drawable.ic_bluetooth_off,
            title = getString(R.string.notif_bt_discoverability_denied_title),
            body = getString(R.string.notif_bt_discoverability_denied_body),
            action =
                DishNotification.Action(
                    label = getString(R.string.action_retry),
                ) { requestBtPermissions(continueToAdd = true) },
            key = "bt-discoverability-denied",
        )
    }

    private fun notifyBtUnsupported() {
        notifications.info(
            glyph = R.drawable.ic_bluetooth_off,
            title = getString(R.string.notif_bt_unsupported_title),
            body = getString(R.string.notif_bt_unsupported_body),
            key = "bt-unsupported",
        )
    }

    private fun applyBtAdapterBanner(state: BluetoothAdapterState) {
        btAdapterBannerId?.let { notifications.dismiss(it) }
        btAdapterBannerId =
            when (btAdapterBannerFor(state)) {
                null -> null
                BtAdapterBanner.UNSUPPORTED -> showBtUnsupportedBanner()
                BtAdapterBanner.OFF -> showBtOffBanner()
            }
    }

    // A phone with no Bluetooth radio at all. Informational rather than a warning: there is
    // nothing for the user to fix, and the rest of the screen still works.
    private fun showBtUnsupportedBanner() =
        notifications.info(
            glyph = R.drawable.ic_bluetooth_off,
            title = getString(R.string.notif_bt_unsupported_title),
            body = getString(R.string.notif_bt_unsupported_body),
            key = "bt-adapter-unsupported",
            durationMs = DishNotification.DURATION_PERSISTENT,
        )

    // A radio that is off is one tap from working, so this one carries the action.
    private fun showBtOffBanner() =
        notifications.warn(
            glyph = R.drawable.ic_bluetooth_off,
            title = getString(R.string.notif_bt_adapter_off_title),
            body = getString(R.string.notif_bt_adapter_off_body),
            action =
                DishNotification.Action(
                    label = getString(R.string.action_turn_on),
                ) { requestEnableBt() },
            key = "bt-adapter-off",
            durationMs = DishNotification.DURATION_PERSISTENT,
        )

    // The satellite PIN exchange: one dialog at a time and the server it belongs to, kept together
    // so the Activity does not carry either.
    private inner class SatellitePairing {
        private var dialog: PairPinDialog? = null
        private var server: DiscoveredServer? = null
        private var activeClientPin: String? = null

        val serverName: String? get() = server?.name

        fun show(target: DiscoveredServer) {
            dialog?.dismiss()
            server = target
            // This dish's own PIN for the reverse direction: the operator can accept it on the
            // satellite instead of the user typing the server's PIN.
            val clientPin = generatePin()
            activeClientPin = clientPin
            val built = build(target, clientPin)
            dialog = built
            built.show()
            // Sent immediately so the operator is notified the moment the user taps Connect, with
            // no extra "Accept on satellite" tap. The satellite-PIN field stays a fallback.
            built.setAwaitingApproval(true)
            satellite.requestApproval(target, clientPin)
        }

        /** Answers whether a pairing was in flight to take the error. */
        fun showError(message: String): Boolean {
            val live = dialog ?: return false
            if (server == null) return false
            live.setBusy(false)
            live.setAwaitingApproval(false)
            live.showError(message)
            return true
        }

        fun dismissIfPaired(state: ConnectionsUiState) {
            val pairing = server ?: return
            val pid = satelliteConnectionIdFor(pairing)
            val connected =
                state.satelliteRows.any {
                    it is SatelliteRow.Known && it.summary.id == pid && it.summary.live == LinkState.Connected
                }
            if (connected) dialog?.dismiss()
        }

        private fun build(
            target: DiscoveredServer,
            clientPin: String,
        ): PairPinDialog =
            PairPinDialog(
                this@ConnectionsActivity,
                clientPin = clientPin,
                onRequestApproval = ::requestApprovalAgain,
            ) { pin -> submitServerPin(target, pin) }
                .apply {
                    dishTitle = getString(R.string.pair_dialog_title)
                    dishSubtitle = subtitleFor(target)
                    setOnDismissListener { forget(this) }
                }

        private fun requestApprovalAgain() {
            val target = server ?: return
            val clientPin = activeClientPin ?: return
            dialog?.setAwaitingApproval(true)
            dialog?.showError(null)
            satellite.requestApproval(target, clientPin)
        }

        private fun submitServerPin(
            target: DiscoveredServer,
            pin: String,
        ) {
            dialog?.setBusy(true)
            dialog?.showError(null)
            satellite.pairWithPin(target, pin)
        }

        private fun subtitleFor(target: DiscoveredServer): String = getString(pairSubtitleRes(target.name), target.name)

        // Only the dialog still on screen may clear the fields; a late dismiss from a replaced one
        // must not wipe the new attempt.
        private fun forget(dismissed: PairPinDialog) {
            if (dialog !== dismissed) return
            dialog = null
            server = null
            activeClientPin = null
        }
    }

    // Two banner families with their own ids, kept together so the Activity does not carry the
    // dismissal bookkeeping for either.
    private inner class ConnectionBanners {
        private var networkBannerId: Long? = null
        private val staleBtBannerIds = HashMap<String, Long>()

        fun applyNetwork(state: NetworkState) {
            networkBannerId?.let { notifications.dismiss(it) }
            networkBannerId =
                when (networkBannerFor(state)) {
                    null -> null
                    NetworkBanner.NO_NETWORK -> showNoNetwork()
                    NetworkBanner.CELLULAR_ONLY -> showCellularOnly()
                }
        }

        fun applyStaleBt(stale: Map<String, BtStaleReason>) {
            val gone = staleBtBannerIds.keys - stale.keys
            for (id in gone) {
                staleBtBannerIds.remove(id)?.let(notifications::dismiss)
            }
            for ((id, reason) in stale) {
                val alreadyShowing = id in staleBtBannerIds
                if (alreadyShowing) continue
                val entry = store.rememberedBt().firstOrNull { it.id == id } ?: continue
                staleBtBannerIds[id] = showStaleBt(id, reason, entry)
            }
        }

        private fun openWifiSettingsAction() =
            DishNotification.Action(label = getString(R.string.action_open_settings)) { openWifiSettings() }

        private fun showNoNetwork(): Long =
            notifications.error(
                glyph = R.drawable.ic_satellite_off,
                title = getString(R.string.notif_no_network_title),
                body = getString(R.string.notif_no_network_body),
                action = openWifiSettingsAction(),
                key = "network-none",
                durationMs = DishNotification.DURATION_PERSISTENT,
            )

        private fun showCellularOnly(): Long =
            notifications.warn(
                glyph = R.drawable.ic_satellite_off,
                title = getString(R.string.notif_cellular_only_title),
                body = getString(R.string.notif_cellular_only_body),
                action = openWifiSettingsAction(),
                key = "network-cellular",
                durationMs = DishNotification.DURATION_PERSISTENT,
            )

        private fun showStaleBt(
            id: String,
            reason: BtStaleReason,
            entry: RememberedBt,
        ): Long {
            val copy = staleBtCopy(reason)
            return notifications.warn(
                glyph = R.drawable.ic_bluetooth_off,
                title = getString(copy.titleRes, entry.name),
                body = getString(copy.bodyRes),
                action =
                    DishNotification.Action(
                        label = getString(R.string.action_open_settings),
                    ) { openBluetoothDeviceDetails(entry.mac) },
                key = "bt-stale:$id",
                durationMs = DishNotification.DURATION_PERSISTENT,
            )
        }
    }

    // One snackbar with its own state, kept together so ConnectionsActivity does not carry the
    // banner's fields and lifecycle alongside everything else.
    private inner class BtPermissionBanner {
        private var snackbar: Snackbar? = null
        private var shownVariant: BluetoothPermissionBannerVariant? = null

        private inner class DismissCallback : Snackbar.Callback() {
            override fun onDismissed(
                transientBottomBar: Snackbar?,
                event: Int,
            ) {
                val isTheOneShowing = snackbar === transientBottomBar
                if (isTheOneShowing) {
                    snackbar = null
                    shownVariant = null
                }
                val swipedAway = event == DISMISS_EVENT_SWIPE
                if (swipedAway) btPermissionBannerStore.markDismissed()
            }
        }

        fun apply(variant: BluetoothPermissionBannerVariant?) {
            if (variant == null) {
                hide()
                return
            }
            val alreadyShowingIt = variant == shownVariant && snackbar?.isShownOrQueued == true
            if (alreadyShowingIt) return
            snackbar?.dismiss()
            show(variant)
        }

        private fun hide() {
            shownVariant = null
            snackbar?.dismiss()
            snackbar = null
        }

        private fun show(variant: BluetoothPermissionBannerVariant) {
            val copy = btPermissionBannerCopy(variant)
            val bar =
                dishSnackbar(
                    binding.root,
                    copy.severity,
                    getString(copy.titleRes),
                    getString(copy.bodyRes),
                    DishNotification.DURATION_PERSISTENT,
                )
            bar.setAction(getString(R.string.action_grant)) { requestBtPermissions(continueToAdd = false) }
            bar.addCallback(DismissCallback())
            shownVariant = variant
            snackbar = bar
            bar.show()
        }
    }

    private fun ensureLocalNetworkThenDiscover(userInitiated: Boolean = false) {
        if (isGranted(this)) {
            dismissLocalNetworkBanner()
            satellite.startDiscovery()
            moonlight.startDiscovery()
            return
        }
        if (userInitiated || !localNetworkPrompted) {
            localNetworkPrompted = true
            localNetworkPermissionLauncher.launch(PERMISSION)
        } else {
            showLocalNetworkBanner()
        }
    }

    private fun showLocalNetworkBanner() {
        if (localNetworkBannerId != null) return
        localNetworkBannerId =
            notifications.warn(
                glyph = R.drawable.ic_satellite_off,
                title = getString(R.string.notif_local_network_title),
                body = getString(R.string.notif_local_network_body),
                action =
                    DishNotification.Action(
                        label = getString(R.string.action_open_settings),
                    ) { openAppDetailsSettings() },
                key = "local-network-permission",
                durationMs = DishNotification.DURATION_PERSISTENT,
            )
    }

    private fun dismissLocalNetworkBanner() {
        localNetworkBannerId?.let { notifications.dismiss(it) }
        localNetworkBannerId = null
    }

    private fun openAppDetailsSettings() {
        val intent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = "package:$packageName".toUri()
            }
        runCatching { startActivity(intent) }
            .onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }

    private fun armDiscoverabilityExpiryTimer(connId: String) {
        discoverabilityExpiryJob?.cancel()
        discoverabilityExpiryJob =
            lifecycleScope.launch {
                delay(DISCOVERABLE_SECONDS * MS_PER_SECOND)
                // The slot re-keys from the temp id to bt:<mac> on connect, so check the live
                // session (single BT host at a time), not just connId.
                val slots = btRegistry.states.value.values
                if (slots.any { it.connected }) return@launch
                notifications.warn(
                    glyph = R.drawable.ic_bluetooth_off,
                    title = getString(R.string.notif_discoverability_expired_title),
                    body = getString(R.string.notif_discoverability_expired_body),
                    action =
                        DishNotification.Action(
                            label = getString(R.string.action_re_extend),
                        ) {
                            relaunchDiscoverabilityFor(connId)
                        },
                    key = "bt-discoverability-expired:$connId",
                )
            }
    }

    private fun relaunchDiscoverabilityFor(connId: String) {
        val intent =
            Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, DISCOVERABLE_SECONDS)
            }
        btDiscoverableLauncher.launch(intent)
        val resolvedProfile =
            btRegistry
                .state(connId)
                .profileName
                ?.let { name -> GamepadProfile.entries.firstOrNull { it.profileName == name } }
                ?: GamepadProfile.XBOX
        pendingBtRegistration = PendingBtRegistration(connId, resolvedProfile)
    }

    // The enable request needs BLUETOOTH_CONNECT from 31, and a cut-down build may carry no
    // activity for either intent. Both failures land on the same answer they always did: the
    // Bluetooth settings screen, which the user can act on without the grant.
    private fun requestEnableBt() {
        try {
            startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            return
        } catch (e: SecurityException) {
            Log.w(TAG, "enable request refused without BLUETOOTH_CONNECT: ${e.message}")
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "no activity for the Bluetooth enable request: ${e.message}")
        }
        openBluetoothSettings()
    }

    private fun openWifiSettings() {
        bestEffort { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
    }

    companion object {
        const val EXTRA_PAIR_PROMPT_FOR_ID = "extra_pair_prompt_for_id"

        private const val TAG = "ConnectionsActivity"
        private const val DISCOVERABLE_SECONDS = 120
        private const val MS_PER_SECOND = 1000L
        private const val COUNTDOWN_TICK_MS = 500L

        // Hidden platform intent: the device-details screen has no public action or extra constant.
        private const val ACTION_BT_DEVICE_DETAILS = "android.settings.BLUETOOTH_DEVICE_DETAILS_SETTINGS"
        private const val EXTRA_DEVICE_ADDRESS = "device_address"
    }
}
