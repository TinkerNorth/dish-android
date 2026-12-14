// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.connections

import android.content.Intent
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ForegroundDiscoveryCoordinator
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.databinding.ActivityConnectionsBinding
import com.tinkernorth.dish.repository.ConnectionStore
import com.tinkernorth.dish.source.bluetooth.BluetoothDeviceScanner
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.ConnectionEvent
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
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
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.applyDishActivityTransitions
import com.tinkernorth.dish.ui.common.applyDishSystemBars
import com.tinkernorth.dish.ui.common.connectionErrorWords
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.openExternalLink
import com.tinkernorth.dish.ui.common.setupDishToolbar
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.main.ContextStringLookup
import com.tinkernorth.dish.ui.main.MouseOverlayActivity
import com.tinkernorth.dish.ui.screens.ActivePairingState
import com.tinkernorth.dish.ui.screens.AddByAddressModalSheet
import com.tinkernorth.dish.ui.screens.ConnectionBlockerUi
import com.tinkernorth.dish.ui.screens.ConnectionsScreen
import com.tinkernorth.dish.ui.screens.ConnectionsScreenUi
import com.tinkernorth.dish.ui.screens.CustomConnectionSubmitResult
import com.tinkernorth.dish.ui.screens.PairingModalSheet
import com.tinkernorth.dish.ui.screens.PairingSheetUi
import com.tinkernorth.dish.ui.screens.PcDetailIntent
import com.tinkernorth.dish.ui.screens.PcDetailScreen
import com.tinkernorth.dish.ui.screens.isReduceMotionEnabled
import com.tinkernorth.dish.ui.screens.partitionedPcCardsFrom
import com.tinkernorth.dish.ui.screens.pcDetailUiFor
import com.tinkernorth.dish.ui.screens.resolveDarkTheme
import com.tinkernorth.dish.ui.theme.DishTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class ConnectionsActivity :
    BaseGamepadHostActivity(),
    ConnectionsBannerActions {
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

    @Inject lateinit var foregroundDiscovery: ForegroundDiscoveryCoordinator

    @Inject lateinit var blockerFeed: ConnectionsBlockerFeed

    private lateinit var binding: ActivityConnectionsBinding
    private val viewModel: ConnectionsViewModel by viewModels()
    private val nav by lazy { DishNavigator(this) }

    private lateinit var banners: ConnectionsBannerHost
    private lateinit var btPermissionBanner: BtPermissionBannerHost
    private lateinit var moonlightPinHost: MoonlightPinDialogHost
    private lateinit var btPairingFlow: BluetoothHostPairingFlow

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
        btPairingFlow = BluetoothHostPairingFlow(this, btRegistry, btScanner, btPermissionState, notifications)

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
        foregroundDiscovery.setConnectionsActivityStarted(true)
        val shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(this, PERMISSION)
        if (foregroundDiscovery.refreshPermission(shouldShowRationale)) {
            banners.dismissLocalNetworkBanner()
        }
    }

    override fun onStop() {
        foregroundDiscovery.setConnectionsActivityStarted(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        val shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(this, PERMISSION)
        if (foregroundDiscovery.refreshPermission(shouldShowRationale)) {
            banners.dismissLocalNetworkBanner()
        }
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
                foregroundDiscovery = foregroundDiscovery,
                blockerFeed = blockerFeed,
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

    internal fun startScan() {
        if (!foregroundDiscovery.scanNow()) {
            localNetworkPermissionLauncher.launch(PERMISSION)
        }
    }

    internal fun requestLocalNetworkPermission() {
        localNetworkPermissionLauncher.launch(PERMISSION)
    }

    internal fun openGetSatellite() = openExternalLink(getString(R.string.url_github), notifications)

    internal fun handleBlockerAction(blockerId: String) = btPairingFlow.handleBlockerAction(blockerId, blockerFeed)

    internal fun addBluetooth() = btPairingFlow.startAddBluetoothHost()

    internal suspend fun submitManualSatellite(address: ParsedSatelliteAddress): CustomConnectionSubmitResult =
        viewModel.submitManualSatellite(address)

    internal suspend fun submitManualMoonlight(hostPort: ParsedHostPort): CustomConnectionSubmitResult =
        viewModel.submitManualMoonlight(hostPort)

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
        val moonKnown = state.moonlightRows.filterIsInstance<MoonlightRow.Known>().firstOrNull { it.summary.id == connectionId }
        if (moonKnown != null) {
            handleMoonlightKnownAction(moonKnown)
            return
        }
        val moonDisc = state.moonlightRows.filterIsInstance<MoonlightRow.Discovered>().firstOrNull { it.host.id == connectionId }
        if (moonDisc != null) {
            viewModel.pairMoonlight(moonDisc.host)
            return
        }
        val btSummary = state.bluetoothSummaries.firstOrNull { it.id == connectionId }
        if (btSummary != null) {
            handleBluetoothSummaryAction(btSummary)
        }
    }

    private fun handleMoonlightKnownAction(row: MoonlightRow.Known) {
        val online = row.summary.live == LinkState.Connected
        val action = moonlightActionDisplay(row, online)
        when (action.kind) {
            PcActionKind.PAIR, PcActionKind.PAIR_AGAIN ->
                moonlight.rememberedHost(row.summary.id)?.let(viewModel::pairMoonlight)
            PcActionKind.CONNECT, PcActionKind.RECONNECT -> hub.reconnectForThePerson(row.summary.id)
            PcActionKind.CANCEL -> moonlight.disconnect(row.summary.id)
            else -> Unit
        }
    }

    private fun handleBluetoothSummaryAction(summary: com.tinkernorth.dish.composer.ConnectionSummary) {
        val action = bluetoothActionDisplay(summary) ?: return
        when (action.kind) {
            PcActionKind.CONNECT, PcActionKind.RECONNECT -> hub.reconnectForThePerson(summary.id)
            PcActionKind.PAIR_AGAIN -> handleBlockerAction("$BLOCKER_BT_STALE_PREFIX${summary.id}")
            else -> Unit
        }
    }

    internal fun handlePcDetailIntent(
        connectionId: String,
        intent: PcDetailIntent,
        state: ConnectionsUiState,
    ) {
        when (intent) {
            PcDetailIntent.PrimaryAction -> handlePrimaryConnectionAction(connectionId, state)
            PcDetailIntent.OpenMouse -> openMouseFor(connectionId, state)
            PcDetailIntent.Disconnect -> disconnectConnection(connectionId)
            PcDetailIntent.PairAgain -> pairAgainConnection(connectionId)
            PcDetailIntent.ForgetConfirmed -> hub.forgetConnection(connectionId)
            PcDetailIntent.InspectHost -> nav.toHostInspector(connectionId, hub.summary(connectionId)?.label ?: connectionId)
            is PcDetailIntent.OpenController -> nav.toConfigureBindings(intent.slotId)
        }
    }

    internal fun submitPairingPin(pin: String) = viewModel.submitSatellitePairingPin(pin)

    internal fun retryPairingApproval() = viewModel.retrySatellitePairingApproval()

    internal fun saveDeviceName(name: String) = deviceNameStore.setName(name)

    internal fun dismissPairing() = viewModel.dismissSatellitePairing()

    internal fun tickPairing() = viewModel.tickSatellitePairing()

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

    private fun openPairing(server: DiscoveredServer) = viewModel.openSatellitePairing(server)

    private fun onSatelliteEvent(ev: ConnectionEvent) {
        when (ev) {
            is ConnectionEvent.PairingRequired -> openPairing(ev.server)
            is ConnectionEvent.Error -> onConnectionError(connectionErrorWords(ev.error, ContextStringLookup(this)).body)
        }
    }

    private fun onConnectionError(message: String) {
        if (viewModel.onSatellitePairingError(message)) return
        notifications.error(glyph = R.drawable.ic_satellite_off, title = getString(R.string.satellite_fallback_name), body = message)
    }

    private fun disconnectConnection(connectionId: String) {
        satellite.disconnect(connectionId)
        moonlight.disconnect(connectionId)
    }

    private fun pairAgainConnection(connectionId: String) {
        val sat = satellite.remembered().firstOrNull { it.id == connectionId }
        if (sat != null) {
            openPairing(sat.toDiscovered())
            return
        }
        moonlight.rememberedHost(connectionId)?.let(viewModel::pairMoonlight)
    }

    private fun onMoonlightEvent(ev: MoonlightConnectionEvent) = postMoonlightEventNotification(this, notifications, ev)

    private fun handlePairPromptIntent(intent: Intent) {
        val targetId = intent.getStringExtra(EXTRA_PAIR_PROMPT_FOR_ID) ?: return
        openPairingById(targetId)
        intent.removeExtra(EXTRA_PAIR_PROMPT_FOR_ID)
    }

    private fun onGrantBtPermissionClicked() = btPairingFlow.requestPermissions(continueToAdd = false)

    private fun onLocalNetworkPermission(granted: Boolean) {
        val shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(this, PERMISSION)
        foregroundDiscovery.onPermissionResult(granted = granted, shouldShowRationale = shouldShowRationale)
        if (granted) {
            banners.dismissLocalNetworkBanner()
        } else {
            banners.showLocalNetworkBanner()
        }
    }

    private fun showBtRegistryError(msg: String) {
        notifications.error(title = getString(R.string.dish_bluetooth), body = msg, glyph = R.drawable.ic_bluetooth_off)
    }

    override fun openAppDetailsSettings() = btPairingFlow.openAppDetailsSettings()

    override fun requestEnableBt() = btPairingFlow.requestEnableBt()

    override fun openWifiSettings() = btPairingFlow.openWifiSettings()

    override fun openBluetoothDeviceDetails(mac: String) = btPairingFlow.openBluetoothDeviceDetails(mac)

    companion object {
        const val EXTRA_PAIR_PROMPT_FOR_ID = "extra_pair_prompt_for_id"
    }
}

private class ConnectionsComposeActions(
    private val activity: ConnectionsActivity,
) {
    fun scan() = activity.startScan()

    fun addBluetooth() = activity.addBluetooth()

    fun getSatellite() = activity.openGetSatellite()

    fun grantLocalNetwork() = activity.requestLocalNetworkPermission()

    fun openAppSettings() = activity.openAppDetailsSettings()

    fun blockerAction(blockerId: String) = activity.handleBlockerAction(blockerId)

    suspend fun submitSatellite(address: ParsedSatelliteAddress): CustomConnectionSubmitResult = activity.submitManualSatellite(address)

    suspend fun submitMoonlight(hostPort: ParsedHostPort): CustomConnectionSubmitResult = activity.submitManualMoonlight(hostPort)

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
    foregroundDiscovery: ForegroundDiscoveryCoordinator,
    blockerFeed: ConnectionsBlockerFeed,
    deviceNameStore: DeviceNameStore,
    themePreferenceStore: ThemePreferenceStore,
    actions: ConnectionsComposeActions,
) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val pairing by viewModel.activePairing.collectAsStateWithLifecycle()
    val fgDiscovery by foregroundDiscovery.foregroundDiscoveryActive.collectAsStateWithLifecycle()
    val needsLocalNetwork by foregroundDiscovery.localNetworkNeedsPermission.collectAsStateWithLifecycle()
    val deniedLocalNetwork by foregroundDiscovery.localNetworkDenied.collectAsStateWithLifecycle()
    val blockers by blockerFeed.blockers.collectAsStateWithLifecycle(initialValue = emptyList())
    val deviceName by deviceNameStore.state.collectAsStateWithLifecycle()
    val themeMode by themePreferenceStore.state.collectAsStateWithLifecycle()
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var showAddSheet by rememberSaveable { mutableStateOf(false) }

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

    val context = LocalContext.current
    val reduceMotion = remember(context) { isReduceMotionEnabled(context) }

    DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
        CompositionLocalProvider(LocalDishReduceMotion provides reduceMotion) {
            ConnectionsActivityScreenContent(
                state = state,
                blockers = blockers,
                foregroundDiscoveryActive = fgDiscovery,
                localNetworkNeedsPermission = needsLocalNetwork,
                localNetworkDenied = deniedLocalNetwork,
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
}

@Composable
private fun ConnectionsActivityScreenContent(
    state: ConnectionsUiState,
    blockers: List<ConnectionBlockerUi>,
    foregroundDiscoveryActive: Boolean,
    localNetworkNeedsPermission: Boolean,
    localNetworkDenied: Boolean,
    selectedId: String?,
    actions: ConnectionsComposeActions,
    onSelectId: (String?) -> Unit,
    onShowAddSheet: () -> Unit,
) {
    val context = LocalContext.current
    val manualScanning = state.scanning || state.moonlightScanning
    val partitioned = partitionedPcCardsFrom(context, state, selectedId)
    ConnectionsScreen(
        ui =
            ConnectionsScreenUi(
                pairedCards = partitioned.paired,
                foundCards = partitioned.found,
                blockers = blockers,
                scanning = foregroundDiscoveryActive || manualScanning,
                manualScanning = manualScanning,
                localNetworkNeedsPermission = localNetworkNeedsPermission,
                localNetworkDenied = localNetworkDenied,
                selectedConnectionId = selectedId,
            ),
        onScan = actions::scan,
        onAddByAddress = onShowAddSheet,
        onAddBluetooth = actions::addBluetooth,
        onGetSatellite = actions::getSatellite,
        onGrantLocalNetwork = actions::grantLocalNetwork,
        onOpenLocalNetworkSettings = actions::openAppSettings,
        onBlockerAction = actions::blockerAction,
        onSelectConnection = onSelectId,
        onPrimaryAction = { id -> actions.primaryAction(id, state) },
        onSecondaryAction = onSelectId,
        showTitle = false,
        extraBottomPadding = STANDALONE_CONNECTIONS_PILL_CLEARANCE,
        detailPane = { showBack, animatedConnectionId ->
            val detail = animatedConnectionId?.let { pcDetailUiFor(context, state, it) }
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
private val STANDALONE_CONNECTIONS_PILL_CLEARANCE = 96.dp
