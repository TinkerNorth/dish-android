// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.connections

import android.content.Intent
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.pm.ShortcutManagerCompat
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
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.bluetooth.isBluetoothSessionId
import com.tinkernorth.dish.source.connection.ConnectionEvent
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.store.DeviceNameStore
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.source.system.BluetoothPermissionStateObserver
import com.tinkernorth.dish.source.system.PERMISSION
import com.tinkernorth.dish.source.system.requestPinPcShortcut
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.applyDishActivityTransitions
import com.tinkernorth.dish.ui.common.applyDishSystemBars
import com.tinkernorth.dish.ui.common.connectionErrorWords
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.openExternalLink
import com.tinkernorth.dish.ui.common.setupDishToolbar
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishSuspendCallback
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.ContextStringLookup
import com.tinkernorth.dish.ui.main.MouseOverlayActivity
import com.tinkernorth.dish.ui.screens.AddByAddressModalSheet
import com.tinkernorth.dish.ui.screens.BluetoothHostSheet
import com.tinkernorth.dish.ui.screens.ConfirmForgetPcDialog
import com.tinkernorth.dish.ui.screens.ConnectionBlockerUi
import com.tinkernorth.dish.ui.screens.ConnectionsScreen
import com.tinkernorth.dish.ui.screens.ConnectionsScreenUi
import com.tinkernorth.dish.ui.screens.CustomConnectionSubmitResult
import com.tinkernorth.dish.ui.screens.MENU_PC_DISCONNECT
import com.tinkernorth.dish.ui.screens.MENU_PC_FORGET
import com.tinkernorth.dish.ui.screens.MENU_PC_OPEN
import com.tinkernorth.dish.ui.screens.MENU_PC_OPEN_MOUSE
import com.tinkernorth.dish.ui.screens.MENU_PC_PRIMARY
import com.tinkernorth.dish.ui.screens.PairingModalSheet
import com.tinkernorth.dish.ui.screens.PcDetailIntent
import com.tinkernorth.dish.ui.screens.PcDetailScreen
import com.tinkernorth.dish.ui.screens.PcSessionTelemetryLeaf
import com.tinkernorth.dish.ui.screens.PcStatusTelemetryLeaf
import com.tinkernorth.dish.ui.screens.PendingForgetPrompt
import com.tinkernorth.dish.ui.screens.isReduceMotionEnabled
import com.tinkernorth.dish.ui.screens.isSatelliteConnectedInUi
import com.tinkernorth.dish.ui.screens.pairingUiFor
import com.tinkernorth.dish.ui.screens.partitionedPcCardsFrom
import com.tinkernorth.dish.ui.screens.pcDetailUiFor
import com.tinkernorth.dish.ui.screens.resolveBoundNamesForConnection
import com.tinkernorth.dish.ui.screens.resolveConnectionKindForShortcut
import com.tinkernorth.dish.ui.screens.resolveDarkTheme
import com.tinkernorth.dish.ui.screens.resolvePcCardMenuItems
import com.tinkernorth.dish.ui.theme.DishTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class ConnectionsActivity : BaseGamepadHostActivity() {
    @Inject lateinit var satellite: SatelliteConnectionManager

    @Inject lateinit var btRegistry: BluetoothGamepadRegistry

    @Inject lateinit var hub: ConnectionCoordinator

    @Inject lateinit var moonlight: MoonlightConnectionManager

    @Inject lateinit var btPermissionState: BluetoothPermissionStateObserver

    @Inject lateinit var deviceNameStore: DeviceNameStore

    @Inject lateinit var themePreferenceStore: ThemePreferenceStore

    @Inject lateinit var foregroundDiscovery: ForegroundDiscoveryCoordinator

    @Inject lateinit var blockerFeed: ConnectionsBlockerFeed

    private lateinit var binding: ActivityConnectionsBinding
    private val viewModel: ConnectionsViewModel by viewModels()
    private val btPairingViewModel: BluetoothHostPairingViewModel by viewModels()
    private val nav by lazy { DishNavigator(this) }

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

        moonlightPinHost = MoonlightPinDialogHost(this, viewModel::cancelMoonlightPairing)
        btPairingFlow =
            BluetoothHostPairingFlow(
                activity = this,
                btPermissionState = btPermissionState,
                onPermissionUpdated = btPairingViewModel::onPermissionResult,
                onDiscoverableUpdated = btPairingViewModel::onDiscoverableResult,
            )

        installComposeContent()
        observeStreams()
        handlePairPromptIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handlePairPromptIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        foregroundDiscovery.setConnectionsActivityStarted(true)
    }

    override fun onStop() {
        foregroundDiscovery.setConnectionsActivityStarted(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (::btPairingFlow.isInitialized) {
            btPairingViewModel.refreshEnvironment(btPairingFlow.shouldShowBtRationale())
        }
        val shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(this, PERMISSION)
        foregroundDiscovery.refreshPermission(shouldShowRationale)
    }

    override fun onDestroy() {
        moonlightPinHost.dismiss()
        super.onDestroy()
    }

    private fun installComposeContent() {
        val actions = ConnectionsComposeActions(this)
        binding.composeConnections.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.composeConnections.setContent {
            ConnectionsActivityComposeBody(
                viewModel = viewModel,
                btPairingViewModel = btPairingViewModel,
                foregroundDiscovery = foregroundDiscovery,
                blockerFeed = blockerFeed,
                deviceNameStore = deviceNameStore,
                themePreferenceStore = themePreferenceStore,
                actions = actions,
            )
        }
    }

    private fun observeStreams() {
        observeWhileStarted(viewModel.moonlightPin, moonlightPinHost::render)
        observeWhileStarted(btRegistry.errors, ::showBtRegistryError)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { satellite.events.collect(::onSatelliteEvent) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { moonlight.events.collect(::onMoonlightEvent) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { btPairingViewModel.events.collect(btPairingFlow::handleEvent) }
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

    internal fun addBluetooth() = btPairingViewModel.openSheet()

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
            PcActionKind.CANCEL -> btRegistry.stop(summary.id)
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
            PcDetailIntent.PinToHomeScreen -> pinPcShortcut(connectionId, state)
            is PcDetailIntent.OpenController -> nav.toConfigureBindings(intent.slotId)
        }
    }

    private fun pinPcShortcut(
        connectionId: String,
        state: ConnectionsUiState,
    ) {
        val (label, kind) = resolveConnectionKindForShortcut(connectionId, state) ?: return
        requestPinPcShortcut(this, connectionId, label, kind)
    }

    internal fun submitPairingPin(pin: String) = viewModel.submitSatellitePairingPin(pin)

    internal fun retryPairingApproval() = viewModel.retrySatellitePairingApproval()

    internal fun saveDeviceName(name: String) = deviceNameStore.setName(name)

    internal fun dismissPairing() = viewModel.dismissSatellitePairing()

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

    internal fun disconnectOrCancelConnection(
        connectionId: String,
        state: ConnectionsUiState,
    ) {
        val connectingBt =
            state.bluetoothSummaries.any { it.id == connectionId && it.live == LinkState.Connecting }
        if (connectingBt) {
            btRegistry.stop(connectionId)
        } else {
            disconnectConnection(connectionId)
        }
    }

    private fun disconnectConnection(connectionId: String) {
        satellite.disconnect(connectionId)
        moonlight.disconnect(connectionId)
        if (isBluetoothSessionId(connectionId)) btRegistry.disconnect(connectionId)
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

    private fun onLocalNetworkPermission(granted: Boolean) {
        val shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(this, PERMISSION)
        foregroundDiscovery.onPermissionResult(granted = granted, shouldShowRationale = shouldShowRationale)
    }

    private fun showBtRegistryError(msg: String) {
        notifications.error(title = getString(R.string.dish_bluetooth), body = msg, glyph = R.drawable.ic_bluetooth_off)
    }

    internal fun openAppDetailsSettings() = btPairingFlow.openAppDetailsSettings()

    companion object {
        const val EXTRA_PAIR_PROMPT_FOR_ID = "extra_pair_prompt_for_id"
    }
}

@Stable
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

    fun disconnectOrCancel(
        id: String,
        state: ConnectionsUiState,
    ) = activity.disconnectOrCancelConnection(id, state)

    fun submitPin(pin: String) = activity.submitPairingPin(pin)

    fun retryApproval() = activity.retryPairingApproval()

    fun saveDeviceName(name: String) = activity.saveDeviceName(name)

    fun dismissPairing() = activity.dismissPairing()
}

@Composable
private fun ConnectionsActivityComposeBody(
    viewModel: ConnectionsViewModel,
    btPairingViewModel: BluetoothHostPairingViewModel,
    foregroundDiscovery: ForegroundDiscoveryCoordinator,
    blockerFeed: ConnectionsBlockerFeed,
    deviceNameStore: DeviceNameStore,
    themePreferenceStore: ThemePreferenceStore,
    actions: ConnectionsComposeActions,
) {
    val themeMode by themePreferenceStore.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val reduceMotion = remember(context) { isReduceMotionEnabled(context) }

    DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
        CompositionLocalProvider(LocalDishReduceMotion provides reduceMotion) {
            ConnectionsActivityScreenLeaf(
                viewModel = viewModel,
                foregroundDiscovery = foregroundDiscovery,
                blockerFeed = blockerFeed,
                actions = actions,
            )
            ConnectionsPairingSheetLeaf(
                viewModel = viewModel,
                deviceNameStore = deviceNameStore,
                actions = actions,
            )
            ConnectionsBluetoothSheetLeaf(btPairingViewModel = btPairingViewModel)
        }
    }
}

@Composable
private fun ConnectionsActivityScreenLeaf(
    viewModel: ConnectionsViewModel,
    foregroundDiscovery: ForegroundDiscoveryCoordinator,
    blockerFeed: ConnectionsBlockerFeed,
    actions: ConnectionsComposeActions,
) {
    val state by viewModel.ui.collectAsStateWithLifecycle()
    val fgDiscovery by foregroundDiscovery.foregroundDiscoveryActive.collectAsStateWithLifecycle()
    val needsLocalNetwork by foregroundDiscovery.localNetworkNeedsPermission.collectAsStateWithLifecycle()
    val deniedLocalNetwork by foregroundDiscovery.localNetworkDenied.collectAsStateWithLifecycle()
    val blockers by blockerFeed.blockers.collectAsStateWithLifecycle(initialValue = emptyList())
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    var showAddSheet by rememberSaveable { mutableStateOf(false) }
    var pendingForget by remember { mutableStateOf<PendingForgetPrompt?>(null) }
    val blockersList = remember(blockers) { blockers.toDishList() }
    val submitSatellite = remember(actions) { DishSuspendCallback(actions::submitSatellite) }
    val submitMoonlight = remember(actions) { DishSuspendCallback(actions::submitMoonlight) }

    ConnectionsActivityScreenContent(
        viewModel = viewModel,
        state = state,
        blockers = blockersList,
        foregroundDiscoveryActive = fgDiscovery,
        localNetworkNeedsPermission = needsLocalNetwork,
        localNetworkDenied = deniedLocalNetwork,
        selectedId = selectedId,
        actions = actions,
        onSelectId = { selectedId = it },
        onShowAddSheet = { showAddSheet = true },
        onRequestForget = { pendingForget = it },
    )
    if (showAddSheet) {
        AddByAddressModalSheet(
            onSubmitSatellite = submitSatellite,
            onSubmitMoonlight = submitMoonlight,
            onDismiss = { showAddSheet = false },
        )
    }
    val forgetPrompt = pendingForget
    if (forgetPrompt != null) {
        val boundNames = remember(forgetPrompt.boundControllerNames) { forgetPrompt.boundControllerNames.toDishList() }
        ConfirmForgetPcDialog(
            pcName = forgetPrompt.pcName,
            boundControllerNames = boundNames,
            onDismiss = { pendingForget = null },
            onConfirm = {
                confirmStandalonePcForget(
                    connectionId = forgetPrompt.connectionId,
                    state = state,
                    selectedId = selectedId,
                    actions = actions,
                    onClearSelection = { selectedId = null },
                    onDismissPrompt = { pendingForget = null },
                )
            },
        )
    }
}

@Composable
private fun ConnectionsActivityScreenContent(
    viewModel: ConnectionsViewModel,
    state: ConnectionsUiState,
    blockers: DishList<ConnectionBlockerUi>,
    foregroundDiscoveryActive: Boolean,
    localNetworkNeedsPermission: Boolean,
    localNetworkDenied: Boolean,
    selectedId: String?,
    actions: ConnectionsComposeActions,
    onSelectId: (String?) -> Unit,
    onShowAddSheet: () -> Unit,
    onRequestForget: (PendingForgetPrompt) -> Unit,
) {
    val context = LocalContext.current
    val manualScanning = state.scanning || state.moonlightScanning
    val canPinShortcut = remember(context) { ShortcutManagerCompat.isRequestPinShortcutSupported(context) }
    val partitioned =
        remember(context, state, selectedId) {
            partitionedPcCardsFrom(context, state, selectedId, includeLiveTelemetry = false)
        }
    val resolveMenu =
        remember(context, viewModel) { { connectionId: String -> resolvePcCardMenuItems(context, connectionId, viewModel.ui.value) } }
    val screenUi =
        ConnectionsScreenUi(
            pairedCards = partitioned.paired,
            foundCards = partitioned.found,
            blockers = blockers,
            scanning = foregroundDiscoveryActive || manualScanning,
            manualScanning = manualScanning,
            localNetworkNeedsPermission = localNetworkNeedsPermission,
            localNetworkDenied = localNetworkDenied,
            selectedConnectionId = selectedId,
        )
    ConnectionsScreen(
        ui = screenUi,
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
        onResolveMenuItems = resolveMenu,
        onCardMenuAction = { id, actionId ->
            dispatchStandalonePcContextMenu(id, actionId, state, actions, onSelectId, onRequestForget)
        },
        statusSuffix = { connectionId -> PcStatusTelemetryLeaf(connectionId = connectionId, connections = viewModel) },
        sessionTelemetry = { card -> PcSessionTelemetryLeaf(card = card, connections = viewModel) },
        showTitle = false,
        extraBottomPadding = STANDALONE_CONNECTIONS_PILL_CLEARANCE,
        detailPane = { showBack, animatedConnectionId ->
            ConnectionsActivityDetailPane(state, animatedConnectionId, canPinShortcut, showBack, actions, onSelectId)
        },
    )
}

@Composable
private fun ConnectionsActivityDetailPane(
    state: ConnectionsUiState,
    animatedConnectionId: String?,
    canPinShortcut: Boolean,
    showBack: Boolean,
    actions: ConnectionsComposeActions,
    onSelectId: (String?) -> Unit,
) {
    val context = LocalContext.current
    val detail =
        remember(context, state, animatedConnectionId, canPinShortcut) {
            animatedConnectionId?.let { pcDetailUiFor(context, state, it, canPinShortcut = canPinShortcut) }
        }
    if (detail != null) {
        PcDetailScreen(
            ui = detail,
            showBackButton = showBack,
            onBack = { onSelectId(null) },
            onIntent = { intent -> actions.pcDetail(detail.id, intent, state) },
        )
    }
}

private fun dispatchStandalonePcContextMenu(
    connectionId: String,
    actionId: String,
    state: ConnectionsUiState,
    actions: ConnectionsComposeActions,
    onSelectId: (String?) -> Unit,
    onRequestForget: (PendingForgetPrompt) -> Unit,
) {
    when (actionId) {
        MENU_PC_OPEN -> onSelectId(connectionId)
        MENU_PC_PRIMARY -> actions.primaryAction(connectionId, state)
        MENU_PC_OPEN_MOUSE -> actions.pcDetail(connectionId, PcDetailIntent.OpenMouse, state)
        MENU_PC_DISCONNECT -> actions.disconnectOrCancel(connectionId, state)
        MENU_PC_FORGET -> {
            val (name, boundNames) = resolveBoundNamesForConnection(connectionId, state) ?: return
            onRequestForget(PendingForgetPrompt(connectionId, name, boundNames))
        }
    }
}

private fun confirmStandalonePcForget(
    connectionId: String,
    state: ConnectionsUiState,
    selectedId: String?,
    actions: ConnectionsComposeActions,
    onClearSelection: () -> Unit,
    onDismissPrompt: () -> Unit,
) {
    actions.pcDetail(connectionId, PcDetailIntent.ForgetConfirmed, state)
    if (selectedId == connectionId) onClearSelection()
    onDismissPrompt()
}

@Composable
private fun ConnectionsPairingSheetLeaf(
    viewModel: ConnectionsViewModel,
    deviceNameStore: DeviceNameStore,
    actions: ConnectionsComposeActions,
) {
    val pairing by viewModel.activePairing.collectAsStateWithLifecycle()
    val expiresAtElapsedMs by viewModel.activePairingExpiresAtElapsedMs.collectAsStateWithLifecycle()
    val pairingId = pairing?.server?.let(::satelliteConnectionIdFor)
    LaunchedEffect(pairingId, viewModel) {
        val targetId = pairingId ?: return@LaunchedEffect
        viewModel.ui
            .map { ui -> isSatelliteConnectedInUi(ui, targetId) }
            .distinctUntilChanged()
            .filter { it }
            .collect { actions.dismissPairing() }
    }
    val active = pairing ?: return
    val deviceName by deviceNameStore.state.collectAsStateWithLifecycle()
    val sheetUi =
        remember(active, expiresAtElapsedMs, deviceName) {
            pairingUiFor(active.copy(expiresAtElapsedMs = expiresAtElapsedMs ?: active.expiresAtElapsedMs), deviceName)
        } ?: return
    PairingModalSheet(
        ui = sheetUi,
        onSubmitPin = actions::submitPin,
        onRetryApproval = actions::retryApproval,
        onSaveDeviceName = actions::saveDeviceName,
        onDismiss = actions::dismissPairing,
    )
}

@Composable
private fun ConnectionsBluetoothSheetLeaf(btPairingViewModel: BluetoothHostPairingViewModel) {
    val btSheetUi by btPairingViewModel.ui.collectAsStateWithLifecycle()
    val btSheetActions = remember(btPairingViewModel) { bluetoothHostSheetActions(btPairingViewModel) }
    if (btSheetUi.open) {
        BluetoothHostSheet(
            ui = btSheetUi,
            actions = btSheetActions,
        )
    }
}

private val STANDALONE_CONNECTIONS_PILL_CLEARANCE = 96.dp
