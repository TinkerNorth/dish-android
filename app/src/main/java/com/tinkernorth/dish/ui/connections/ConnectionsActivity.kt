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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.input.GamepadProfile
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.model.DiscoverySource
import com.tinkernorth.dish.databinding.ActivityConnectionsBinding
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.source.bluetooth.BluetoothDeviceScanner
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.ConnectionEvent
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.generatePin
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.store.BluetoothPermissionBannerStore
import com.tinkernorth.dish.source.store.DeviceNameStore
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.source.system.BluetoothAdapterStateObserver
import com.tinkernorth.dish.source.system.BluetoothPermissionStateObserver
import com.tinkernorth.dish.source.system.NetworkStateObserver
import com.tinkernorth.dish.source.system.PERMISSION
import com.tinkernorth.dish.source.system.evaluate
import com.tinkernorth.dish.source.system.isGranted
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.appCloseRequestedText
import com.tinkernorth.dish.ui.common.applyDishActivityTransitions
import com.tinkernorth.dish.ui.common.applyDishSystemBars
import com.tinkernorth.dish.ui.common.connectionErrorWords
import com.tinkernorth.dish.ui.common.moonlightErrorText
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.openBluetoothSettings
import com.tinkernorth.dish.ui.common.openExternalLink
import com.tinkernorth.dish.ui.common.setupDishToolbar
import com.tinkernorth.dish.ui.main.ContextStringLookup
import com.tinkernorth.dish.ui.main.MouseOverlayActivity
import com.tinkernorth.dish.ui.screens.ActivePairingState
import com.tinkernorth.dish.ui.screens.AddByAddressModalSheet
import com.tinkernorth.dish.ui.screens.ConnectionsScreen
import com.tinkernorth.dish.ui.screens.ConnectionsScreenUi
import com.tinkernorth.dish.ui.screens.PairingModalSheet
import com.tinkernorth.dish.ui.screens.PairingSheetUi
import com.tinkernorth.dish.ui.screens.PcDetailIntent
import com.tinkernorth.dish.ui.screens.PcDetailScreen
import com.tinkernorth.dish.ui.screens.allPcCardsFrom
import com.tinkernorth.dish.ui.screens.pcDetailUiFor
import com.tinkernorth.dish.ui.screens.resolveDarkTheme
import com.tinkernorth.dish.ui.theme.DishTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class ConnectionsActivity :
    BaseGamepadHostActivity(),
    ConnectionsBannerActions,
    BluetoothPickerCallbacks {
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

    @Inject lateinit var deviceNameStore: DeviceNameStore

    @Inject lateinit var themePreferenceStore: ThemePreferenceStore

    private lateinit var binding: ActivityConnectionsBinding
    private val viewModel: ConnectionsViewModel by viewModels()
    private val nav by lazy { DishNavigator(this) }

    private lateinit var banners: ConnectionsBannerHost
    private lateinit var btPermissionBanner: BtPermissionBannerHost
    private lateinit var moonlightPinHost: MoonlightPinDialogHost

    private val activePairing = MutableStateFlow<ActivePairingState?>(null)
    private var localNetworkPrompted = false
    private var pendingBtRegistration: PendingBtRegistration? = null
    private var addAfterPermission = false
    private var discoverabilityExpiryJob: Job? = null
    private var discoverableCallback: ((granted: Boolean, durationSec: Int) -> Unit)? = null

    private val btPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { onBtPermissionResult() }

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

        banners = ConnectionsBannerHost(this, notifications, store, this)
        btPermissionBanner = BtPermissionBannerHost(this, binding.root, btPermissionBannerStore, ::onGrantBtPermissionClicked)
        moonlightPinHost = MoonlightPinDialogHost(this, viewModel::cancelMoonlightPairing)

        installComposeContent()
        observeStreams()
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
        moonlightPinHost.dismiss()
        super.onDestroy()
    }

    private fun installComposeContent() {
        binding.composeConnections.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.composeConnections.setContent {
            ConnectionsActivityComposeBody(
                viewModel = viewModel,
                activePairing = activePairing,
                deviceNameStore = deviceNameStore,
                themePreferenceStore = themePreferenceStore,
                actions = ConnectionsComposeActions(this),
            )
        }
    }

    private fun observeStreams() {
        observeWhileStarted(viewModel.moonlightPin, moonlightPinHost::render)
        observeWhileStarted(btAdapterState.state, banners::applyBtAdapter)
        observeWhileStarted(networkState.state, banners::applyNetwork)
        observeWhileStarted(btRegistry.staleBtIds, banners::applyStaleBt)
        observeWhileStarted(btRegistry.errors, ::showBtRegistryError)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(btPermissionState.state, btPermissionBannerStore.state, ::evaluate).collect(btPermissionBanner::apply)
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { satellite.events.collect(::onSatelliteEvent) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { moonlight.events.collect(::onMoonlightEvent) }
        }
    }

    internal fun startScan() = ensureLocalNetworkThenDiscover(userInitiated = true)

    internal fun addBluetooth() = requestBtPermissions(continueToAdd = true)

    internal fun submitManualSatellite(address: ParsedSatelliteAddress) {
        satellite.connect(
            DiscoveredServer(
                name = address.host,
                ip = address.host,
                udpPort = address.udpPort,
                pairPort = address.httpsPort,
                httpPort = address.httpsPort,
                source = DiscoverySource.MANUAL,
            ),
        )
    }

    internal fun submitManualMoonlight(hostPort: ParsedHostPort) {
        moonlight.addManualHost(hostPort.host, hostPort.port)
    }

    internal fun handlePrimaryConnectionAction(
        connectionId: String,
        state: ConnectionsUiState,
    ) {
        val satKnown = state.satelliteRows.filterIsInstance<SatelliteRow.Known>().firstOrNull { it.summary.id == connectionId }
        if (satKnown != null) {
            handleSatelliteRowAction(satKnown)
            return
        }
        val satDisc =
            state.satelliteRows.filterIsInstance<SatelliteRow.Discovered>().firstOrNull {
                satelliteConnectionIdFor(it.server) == connectionId
            }
        if (satDisc != null) {
            satellite.connect(satDisc.server)
            return
        }
        val moonDisc = state.moonlightRows.filterIsInstance<MoonlightRow.Discovered>().firstOrNull { it.host.id == connectionId }
        if (moonDisc != null) viewModel.pairMoonlight(moonDisc.host)
    }

    internal fun handlePcDetailIntent(
        connectionId: String,
        intent: PcDetailIntent,
        state: ConnectionsUiState,
    ) {
        when (intent) {
            PcDetailIntent.PrimaryAction -> handlePrimaryConnectionAction(connectionId, state)
            PcDetailIntent.OpenMouse -> openMouseFor(connectionId, state)
            PcDetailIntent.Disconnect -> satellite.disconnect(connectionId)
            PcDetailIntent.PairAgain -> openPairingById(connectionId)
            PcDetailIntent.ForgetConfirmed -> hub.forgetConnection(connectionId)
            PcDetailIntent.InspectHost -> nav.toHostInspector(connectionId, hub.summary(connectionId)?.label ?: connectionId)
        }
    }

    internal fun submitPairingPin(pin: String) {
        val current = activePairing.value ?: return
        activePairing.value = current.copy(submittingPin = true, errorMessage = null)
        satellite.pairWithPin(current.server, pin)
    }

    internal fun retryPairingApproval() {
        val current = activePairing.value ?: return
        activePairing.value = current.copy(awaitingApproval = true, remainingSec = PAIRING_COUNTDOWN_SECONDS, errorMessage = null)
        satellite.requestApproval(current.server, current.clientPin)
    }

    internal fun saveDeviceName(name: String) = deviceNameStore.setName(name)

    internal fun dismissPairing() {
        activePairing.value = null
    }

    internal fun tickPairing() {
        activePairing.update { current ->
            if (current == null || !current.awaitingApproval || current.remainingSec <= 0) return@update current
            val next = current.remainingSec - 1
            current.copy(remainingSec = next, awaitingApproval = next > 0)
        }
    }

    private fun handleSatelliteRowAction(row: SatelliteRow.Known) {
        val action = mapSatelliteKnownCard(row).action ?: return
        when (action.kind) {
            PcActionKind.CONNECT, PcActionKind.RECONNECT -> hub.reconnectForThePerson(row.summary.id)
            PcActionKind.CANCEL -> satellite.disconnect(row.summary.id)
            PcActionKind.PAIR, PcActionKind.PAIR_AGAIN -> openPairingById(row.summary.id)
            PcActionKind.OPEN_MOUSE -> openMouseForRow(row)
            PcActionKind.HOW_TO_UPDATE, PcActionKind.UPDATE_DISH -> openExternalLink(getString(R.string.url_github), notifications)
        }
    }

    private fun openMouseFor(
        connectionId: String,
        state: ConnectionsUiState,
    ) {
        val row = state.satelliteRows.filterIsInstance<SatelliteRow.Known>().firstOrNull { it.summary.id == connectionId } ?: return
        openMouseForRow(row)
    }

    private fun openMouseForRow(row: SatelliteRow.Known) {
        if (row.summary.live != LinkState.Connected || !row.mouseControlSupported) return
        val slotId =
            row.summary.boundSlotIds.firstOrNull()
                ?: if (row.sessionScopedPointer) MouseOverlayActivity.SLOT_SESSION_POINTER else return
        nav.toMouse(connectionId = row.summary.id, slotId = slotId)
    }

    private fun openPairingById(connectionId: String) {
        val remembered = satellite.remembered().firstOrNull { it.id == connectionId } ?: return
        openPairing(remembered.toDiscovered())
    }

    private fun openPairing(server: DiscoveredServer) {
        val pin = generatePin()
        activePairing.value = ActivePairingState(server = server, clientPin = pin)
        satellite.requestApproval(server, pin)
    }

    private fun onSatelliteEvent(ev: ConnectionEvent) {
        when (ev) {
            is ConnectionEvent.PairingRequired -> openPairing(ev.server)
            is ConnectionEvent.Error -> onConnectionError(connectionErrorWords(ev.error, ContextStringLookup(this)).body)
        }
    }

    private fun onConnectionError(message: String) {
        val current = activePairing.value
        if (current != null) {
            activePairing.value =
                current.copy(
                    submittingPin = false,
                    awaitingApproval = false,
                    wrongPinCount = current.wrongPinCount + 1,
                    errorMessage = message,
                )
            return
        }
        notifications.error(glyph = R.drawable.ic_satellite_off, title = getString(R.string.satellite_fallback_name), body = message)
    }

    private fun onMoonlightEvent(ev: MoonlightConnectionEvent) {
        when (ev) {
            is MoonlightConnectionEvent.Paired ->
                notifications.info(
                    glyph = R.drawable.ic_pc_monitor,
                    title = getString(R.string.ml_paired_title, ev.host.name),
                    body = getString(R.string.ml_paired_body),
                    key = "moonlight-paired",
                )
            is MoonlightConnectionEvent.PairingFailed ->
                notifications.error(
                    glyph = R.drawable.ic_pc_monitor,
                    title = getString(R.string.ml_pair_failed_title, ev.host.name),
                    body = getString(R.string.ml_pair_failed_body),
                )
            is MoonlightConnectionEvent.AppCloseRequested ->
                notifications.info(
                    glyph = R.drawable.ic_pc_monitor,
                    title = getString(R.string.section_moonlight_hosts),
                    body = appCloseRequestedText(ev.host.name, ContextStringLookup(this)),
                    key = "moonlight-notice",
                )
            is MoonlightConnectionEvent.Error ->
                notifications.error(
                    glyph = R.drawable.ic_pc_monitor,
                    title = getString(R.string.section_moonlight_hosts),
                    body = moonlightErrorText(ev.error, ContextStringLookup(this)),
                )
            else -> Unit
        }
    }

    private fun handlePairPromptIntent(intent: Intent) {
        val targetId = intent.getStringExtra(EXTRA_PAIR_PROMPT_FOR_ID) ?: return
        openPairingById(targetId)
        intent.removeExtra(EXTRA_PAIR_PROMPT_FOR_ID)
    }

    private fun onGrantBtPermissionClicked() = requestBtPermissions(continueToAdd = false)

    private fun onBtPermissionResult() {
        btPermissionState.refresh()
        val continueToAdd = addAfterPermission
        addAfterPermission = false
        if (continueToAdd && !btPermissionState.state.value.connectMissing) showProfilePicker()
    }

    private fun onDiscoverableResult(result: ActivityResult) {
        val granted = result.resultCode != Activity.RESULT_CANCELED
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
            btRegistry.stopAll()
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

    private fun requestBtPermissions(continueToAdd: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val needed =
                arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
                    .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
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
        val tempId = "bt-pending-${System.currentTimeMillis()}"
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            pendingBtRegistration = PendingBtRegistration(tempId, profile, null)
            launchDiscoverableIntent()
            return
        }
        requestDiscoverable { granted, durationSec -> onPickerDiscoverable(profile, tempId, granted, durationSec) }
    }

    private fun onPickerDiscoverable(
        profile: GamepadProfile,
        tempId: String,
        granted: Boolean,
        durationSec: Int,
    ) {
        val untilMs =
            if (granted) {
                btRegistry.start(tempId, profile, autoConnectMac = null)
                armDiscoverabilityExpiryTimer(tempId)
                System.currentTimeMillis() + durationSec * MS_PER_SECOND
            } else {
                null
            }
        BluetoothDevicePickerSession(this, btRegistry, btScanner, btPermissionState, this, profile, tempId, untilMs).show()
    }

    override fun requestDiscoverable(onResult: (granted: Boolean, durationSec: Int) -> Unit) {
        discoverableCallback = onResult
        launchDiscoverableIntent()
    }

    private fun launchDiscoverableIntent() {
        val intent =
            Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
                putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, DISCOVERABLE_SECONDS)
            }
        btDiscoverableLauncher.launch(intent)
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
                    key = "bt-discoverability-expired:$connId",
                )
            }
    }

    private fun showBtRegistryError(msg: String) {
        notifications.error(title = getString(R.string.dish_bluetooth), body = msg, glyph = R.drawable.ic_bluetooth_off)
    }

    override fun openAppDetailsSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply { data = "package:$packageName".toUri() }
        runCatching { startActivity(intent) }.onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }

    override fun requestEnableBt() {
        try {
            startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            return
        } catch (e: SecurityException) {
            Log.w(TAG, "enable request refused: ${e.message}")
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "no activity for Bluetooth enable: ${e.message}")
        }
        openBluetoothSettings()
    }

    override fun openWifiSettings() {
        bestEffort { startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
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
        runCatching { startActivity(deepLink) }.onFailure { startActivity(fallback) }
    }

    companion object {
        const val EXTRA_PAIR_PROMPT_FOR_ID = "extra_pair_prompt_for_id"
        private const val TAG = "ConnectionsActivity"
        private const val DISCOVERABLE_SECONDS = 120
        private const val PAIRING_COUNTDOWN_SECONDS = 120
        private const val MS_PER_SECOND = 1000L
        private const val ACTION_BT_DEVICE_DETAILS = "android.settings.BLUETOOTH_DEVICE_DETAILS_SETTINGS"
        private const val EXTRA_DEVICE_ADDRESS = "device_address"
    }
}

private class ConnectionsComposeActions(
    private val activity: ConnectionsActivity,
) {
    fun scan() = activity.startScan()

    fun addBluetooth() = activity.addBluetooth()

    fun submitSatellite(address: ParsedSatelliteAddress) = activity.submitManualSatellite(address)

    fun submitMoonlight(hostPort: ParsedHostPort) = activity.submitManualMoonlight(hostPort)

    fun primaryAction(
        id: String,
        state: ConnectionsUiState,
    ) = activity.handlePrimaryConnectionAction(id, state)

    fun pcDetail(
        id: String,
        intent: PcDetailIntent,
        state: ConnectionsUiState,
    ) = activity.handlePcDetailIntent(id, intent, state)

    fun submitPin(pin: String) = activity.submitPairingPin(pin)

    fun retryApproval() = activity.retryPairingApproval()

    fun saveDeviceName(name: String) = activity.saveDeviceName(name)

    fun dismissPairing() = activity.dismissPairing()

    fun tickPairing() = activity.tickPairing()
}

@Composable
private fun ConnectionsActivityComposeBody(
    viewModel: ConnectionsViewModel,
    activePairing: MutableStateFlow<ActivePairingState?>,
    deviceNameStore: DeviceNameStore,
    themePreferenceStore: ThemePreferenceStore,
    actions: ConnectionsComposeActions,
) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val pairing by activePairing.collectAsStateWithLifecycle()
    val deviceName by deviceNameStore.state.collectAsStateWithLifecycle()
    val themeMode by themePreferenceStore.state.collectAsStateWithLifecycle()
    var selectedId by remember { mutableStateOf<String?>(null) }
    var showAddSheet by remember { mutableStateOf(false) }

    LaunchedEffect(pairing?.awaitingApproval) {
        while (pairing?.awaitingApproval == true) {
            delay(PAIRING_TICK_MS)
            actions.tickPairing()
        }
    }
    LaunchedEffect(state, pairing) {
        val active = pairing ?: return@LaunchedEffect
        val id = satelliteConnectionIdFor(active.server)
        val connected =
            state.satelliteRows.any { it is SatelliteRow.Known && it.summary.id == id && it.summary.live == LinkState.Connected }
        if (connected) actions.dismissPairing()
    }

    DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
        ConnectionsActivityScreenContent(
            state = state,
            selectedId = selectedId,
            actions = actions,
            onSelectId = { selectedId = it },
            onShowAddSheet = { showAddSheet = true },
        )
        ConnectionsActivitySheets(
            pairing = pairing,
            deviceName = deviceName,
            showAddSheet = showAddSheet,
            actions = actions,
            onDismissAddSheet = { showAddSheet = false },
        )
    }
}

@Composable
private fun ConnectionsActivityScreenContent(
    state: ConnectionsUiState,
    selectedId: String?,
    actions: ConnectionsComposeActions,
    onSelectId: (String?) -> Unit,
    onShowAddSheet: () -> Unit,
) {
    val context = LocalContext.current
    ConnectionsScreen(
        ui =
            ConnectionsScreenUi(
                cards = allPcCardsFrom(context, state, selectedId),
                blockers = emptyList(),
                scanning = state.scanning || state.moonlightScanning,
                selectedConnectionId = selectedId,
            ),
        onScan = actions::scan,
        onAddByAddress = onShowAddSheet,
        onAddBluetooth = actions::addBluetooth,
        onBlockerAction = {},
        onSelectConnection = onSelectId,
        onPrimaryAction = { id -> actions.primaryAction(id, state) },
        onSecondaryAction = onSelectId,
        detailPane = { showBack ->
            val detail = selectedId?.let { pcDetailUiFor(context, state, it) }
            if (detail != null) {
                PcDetailScreen(
                    ui = detail,
                    showBackButton = showBack,
                    onBack = { onSelectId(null) },
                    onIntent = { intent -> actions.pcDetail(detail.id, intent, state) },
                )
            }
        },
    )
}

@Composable
private fun ConnectionsActivitySheets(
    pairing: ActivePairingState?,
    deviceName: String,
    showAddSheet: Boolean,
    actions: ConnectionsComposeActions,
    onDismissAddSheet: () -> Unit,
) {
    if (pairing != null) {
        PairingModalSheet(
            ui =
                PairingSheetUi(
                    pcName = pairing.server.name,
                    clientPin = pairing.clientPin,
                    deviceName = deviceName,
                    pathBRemainingSec = pairing.remainingSec,
                    awaitingApproval = pairing.awaitingApproval,
                    submittingPin = pairing.submittingPin,
                    wrongPinCount = pairing.wrongPinCount,
                    errorMessage = pairing.errorMessage,
                ),
            onSubmitPin = actions::submitPin,
            onRetryApproval = actions::retryApproval,
            onSaveDeviceName = actions::saveDeviceName,
            onDismiss = actions::dismissPairing,
        )
    }
    if (showAddSheet) {
        AddByAddressModalSheet(
            onSubmitSatellite = actions::submitSatellite,
            onSubmitMoonlight = actions::submitMoonlight,
            onDismiss = onDismissAddSheet,
        )
    }
}

private const val PAIRING_TICK_MS = 1_000L
