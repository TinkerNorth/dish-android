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
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.composer.linkTierFor
import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.core.model.DishNotification
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.databinding.ActivityConnectionsBinding
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.repository.RememberedBt
import com.tinkernorth.dish.source.bluetooth.BluetoothDeviceScanner
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.ConnectionEvent
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.store.BluetoothPermissionBannerStore
import com.tinkernorth.dish.source.system.BluetoothAdapterStateObserver
import com.tinkernorth.dish.source.system.BluetoothPermissionStateObserver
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
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class ConnectionsActivity :
    BaseGamepadHostActivity(),
    ConnectionsBannerActions,
    BluetoothPickerCallbacks,
    BluetoothRowActions,
    MoonlightRowActions {
    @Inject lateinit var satellite: SatelliteConnectionManager

    @Inject lateinit var btRegistry: BluetoothGamepadRegistry

    @Inject lateinit var btScanner: BluetoothDeviceScanner

    @Inject lateinit var hub: ConnectionCoordinator

    @Inject lateinit var moonlight: MoonlightConnectionManager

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

    private lateinit var banners: ConnectionsBannerHost
    private lateinit var btPermissionBanner: BtPermissionBannerHost
    private lateinit var satellitePairing: SatellitePairingHost
    private lateinit var moonlightPinHost: MoonlightPinDialogHost

    private var localNetworkPrompted = false
    private var pendingBtRegistration: PendingBtRegistration? = null
    private var addAfterPermission = false
    private var discoverabilityExpiryJob: Job? = null

    // Set before launching the discoverability prompt so the result routes back to the active
    // caller (the new wait-for-host-first flow), bypassing the legacy pendingBtRegistration path.
    private var discoverableCallback: ((granted: Boolean, durationSec: Int) -> Unit)? = null

    private val btPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ -> onBtPermissionResult() }

    private val btDiscoverableLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult(), ::onDiscoverableResult)

    private val localNetworkPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission(), ::onLocalNetworkPermission)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityConnectionsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        installGamepadHost(binding.root)
        setupDishToolbar(binding.toolbar)
        applyDishSystemBars(binding.root)
        applyDishActivityTransitions()
        attachDonatePill()

        banners = ConnectionsBannerHost(this, notifications, store, this)
        btPermissionBanner = BtPermissionBannerHost(this, binding.root, btPermissionBannerStore, ::onGrantBtPermissionClicked)
        satellitePairing = SatellitePairingHost(this, satellite)
        moonlightPinHost = MoonlightPinDialogHost(this, viewModel::cancelMoonlightPairing)

        setupList()
        observeSatelliteHub()
        observeSystemStateBanners()
        observeBluetoothRegistry()

        handlePairPromptIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handlePairPromptIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        ensureLocalNetworkThenDiscover()
    }

    override fun onDestroy() {
        // The dialog is this window's; the pairing it shows is the view model's, and the screen
        // recreated after a rotation opens it again.
        moonlightPinHost.dismiss()
        super.onDestroy()
    }

    private fun onGrantBtPermissionClicked() {
        requestBtPermissions(continueToAdd = false)
    }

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
            banners.dismissLocalNetworkBanner()
            satellite.startDiscovery()
            moonlight.startDiscovery()
        } else {
            banners.showLocalNetworkBanner()
        }
    }

    private fun observeSatelliteHub() {
        observeWhileStarted(viewModel.ui, ::renderConnections)
        observeWhileStarted(viewModel.moonlightPin, moonlightPinHost::render)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                satellite.events.collect(::onSatelliteEvent)
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                moonlight.events.collect(::onMoonlightEvent)
            }
        }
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

    private fun onSatelliteEvent(ev: ConnectionEvent) {
        when (ev) {
            is ConnectionEvent.Error -> onConnectionError(connectionErrorWords(ev.error, ContextStringLookup(this)))
            is ConnectionEvent.PairingRequired -> satellitePairing.show(ev.server)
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
        observeWhileStarted(btAdapterState.state, banners::applyBtAdapter)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                val bannerFlow =
                    combine(
                        btPermissionState.state,
                        btPermissionBannerStore.state,
                        ::evaluate,
                    )
                bannerFlow.collect(btPermissionBanner::apply)
            }
        }
        observeWhileStarted(networkState.state, banners::applyNetwork)
    }

    private fun observeBluetoothRegistry() {
        observeWhileStarted(btRegistry.staleBtIds, banners::applyStaleBt)
        observeWhileStarted(btRegistry.errors, ::showBtRegistryError)
    }

    private fun showBtRegistryError(msg: String) {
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

    private fun handlePairPromptIntent(intent: Intent) {
        val targetId = intent.getStringExtra(EXTRA_PAIR_PROMPT_FOR_ID) ?: return
        val remembered = satellite.remembered().firstOrNull { it.id == targetId } ?: return
        satellitePairing.show(remembered.toDiscovered())
        intent.removeExtra(EXTRA_PAIR_PROMPT_FOR_ID)
    }

    private fun setupList() {
        binding.btnScanAll.setOnClickListener { ensureLocalNetworkThenDiscover(userInitiated = true) }
        buildSectionHeaders()
        satelliteList =
            SatelliteListAdapter(
                ConnectionsSatelliteRows(this, satellite, hub, nav, notifications, satellitePairing),
            )
        bluetoothList =
            BluetoothListAdapter(
                ConnectionsBluetoothRows(this, btRegistry, store, nav, this),
            )
        moonlightList =
            MoonlightListAdapter(
                ConnectionsMoonlightRows(this, moonlight, viewModel, nav, this),
            )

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
                onAction = ::showAddSatelliteDialog,
            )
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
                onAction = ::showAddMoonlightDialog,
            )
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

    override fun confirmForgetBt(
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

    override fun openBluetoothDeviceDetails(mac: String) {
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
        BluetoothDevicePickerSession(
            activity = this,
            btRegistry = btRegistry,
            btScanner = btScanner,
            btPermissionState = btPermissionState,
            callbacks = this,
            profile = profile,
            tempId = tempId,
            initialDiscoverableUntilMs = discoverableUntilMs,
        ).show()
    }

    override fun requestDiscoverable(onResult: (granted: Boolean, durationSec: Int) -> Unit) {
        discoverableCallback = onResult
        val intent =
            Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, DISCOVERABLE_SECONDS)
            }
        btDiscoverableLauncher.launch(intent)
    }

    private fun startBtRegistration(
        profile: GamepadProfile,
        autoConnectMac: String? = null,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val tempId = "bt-pending-${System.currentTimeMillis()}"
        pendingBtRegistration = PendingBtRegistration(tempId, profile, autoConnectMac)
        val intent =
            Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, DISCOVERABLE_SECONDS)
            }
        btDiscoverableLauncher.launch(intent)
    }

    override fun reportMoonlightHostGone(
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

    override fun confirmForgetMoonlight(id: String) {
        val label = hub.summary(id)?.label ?: id
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.dialog_forget_moonlight_title, label))
            .setMessage(getString(R.string.dialog_forget_moonlight_message, label))
            .setPositiveButton(R.string.action_forget_short) { _, _ -> hub.forgetConnection(id) }
            .setNegativeButton(R.string.dialog_forget_bt_negative, null)
            .show()
    }

    override fun hostFor(id: String): MoonlightHost? =
        moonlight.get(id)?.host?.value
            ?: moonlight.remembered.value
                .firstOrNull { it.id == id }
                ?.toHost()
            ?: moonlight.discovered.value.firstOrNull { it.id == id }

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

    private fun ensureLocalNetworkThenDiscover(userInitiated: Boolean = false) {
        if (isGranted(this)) {
            banners.dismissLocalNetworkBanner()
            satellite.startDiscovery()
            moonlight.startDiscovery()
            return
        }
        if (userInitiated || !localNetworkPrompted) {
            localNetworkPrompted = true
            localNetworkPermissionLauncher.launch(PERMISSION)
        } else {
            banners.showLocalNetworkBanner()
        }
    }

    override fun openAppDetailsSettings() {
        val intent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = "package:$packageName".toUri()
            }
        runCatching { startActivity(intent) }
            .onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }

    override fun armDiscoverabilityExpiryTimer(connId: String) {
        discoverabilityExpiryJob?.cancel()
        discoverabilityExpiryJob =
            lifecycleScope.launch {
                delay(DISCOVERABLE_SECONDS * MS_PER_SECOND)
                val slots = btRegistry.states.value.values
                if (slots.any { it.connected }) return@launch
                notifications.warn(
                    glyph = R.drawable.ic_bluetooth_off,
                    title = getString(R.string.notif_discoverability_expired_title),
                    body = getString(R.string.notif_discoverability_expired_body),
                    action =
                        DishNotification.Action(
                            label = getString(R.string.action_re_extend),
                        ) { relaunchDiscoverabilityFor(connId) },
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

    override fun requestEnableBt() {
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

    override fun openWifiSettings() {
        bestEffort { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
    }

    companion object {
        const val EXTRA_PAIR_PROMPT_FOR_ID = "extra_pair_prompt_for_id"

        private const val TAG = "ConnectionsActivity"
        private const val DISCOVERABLE_SECONDS = 120
        private const val MS_PER_SECOND = 1000L

        // Hidden platform intent: the device-details screen has no public action or extra constant.
        private const val ACTION_BT_DEVICE_DETAILS = "android.settings.BLUETOOTH_DEVICE_DETAILS_SETTINGS"
        private const val EXTRA_DEVICE_ADDRESS = "device_address"
    }
}
