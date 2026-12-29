// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.connections

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.Stable
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.ForegroundDiscoveryCoordinator
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.databinding.ActivityConnectionsBinding
import com.tinkernorth.dish.repository.AppArtRepository
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.bluetooth.isBluetoothSessionId
import com.tinkernorth.dish.source.connection.ConnectionEvent
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.resolveServerById
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.store.DeviceNameStore
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.source.system.BluetoothPermissionStateObserver
import com.tinkernorth.dish.source.system.PERMISSION
import com.tinkernorth.dish.source.system.requestPinPcShortcut
import com.tinkernorth.dish.ui.common.AppArtLoader
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.applyDishActivityTransitions
import com.tinkernorth.dish.ui.common.applyDishSystemBars
import com.tinkernorth.dish.ui.common.connectionErrorWords
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.openExternalLink
import com.tinkernorth.dish.ui.common.setupDishToolbar
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.ContextStringLookup
import com.tinkernorth.dish.ui.main.MainViewModel
import com.tinkernorth.dish.ui.main.MouseOverlayActivity
import com.tinkernorth.dish.ui.main.isSlotStreaming
import com.tinkernorth.dish.ui.screens.AddAddressPrefill
import com.tinkernorth.dish.ui.screens.AddHostTargetKind
import com.tinkernorth.dish.ui.screens.BindControllerOptionUi
import com.tinkernorth.dish.ui.screens.CustomConnectionSubmitResult
import com.tinkernorth.dish.ui.screens.PcDetailIntent
import com.tinkernorth.dish.ui.screens.PendingBindControllerPicker
import com.tinkernorth.dish.ui.screens.pcDetailUiFor
import com.tinkernorth.dish.ui.screens.resolveBoundNamesForConnection
import com.tinkernorth.dish.ui.screens.resolveConnectionKindForShortcut
import dagger.hilt.android.AndroidEntryPoint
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

    @Inject lateinit var appArtRepository: AppArtRepository

    private lateinit var binding: ActivityConnectionsBinding
    private val viewModel: ConnectionsViewModel by viewModels()
    private val mainViewModel: MainViewModel by viewModels()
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
        val artLoader = AppArtLoader(appArtRepository)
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
                appArtLoader = artLoader,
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

    internal fun openGetSatellite() =
        openExternalLink(getString(R.string.url_github), notifications, getString(R.string.connections_get_satellite))

    internal fun handleBlockerAction(blockerId: String) = btPairingFlow.handleBlockerAction(blockerId, blockerFeed)

    internal fun addBluetooth() = btPairingViewModel.openSheet()

    internal suspend fun submitManualSatellite(
        address: ParsedSatelliteAddress,
        editingConnectionId: String? = null,
        onConnectionIdChanged: (oldId: String, newId: String) -> Unit = { _, _ -> },
    ): CustomConnectionSubmitResult =
        if (editingConnectionId != null) {
            viewModel.updateRememberedSatelliteAddress(
                connectionId = editingConnectionId,
                address = address,
                onHostIdChanged = onConnectionIdChanged,
            )
        } else {
            viewModel.submitManualSatellite(address)
        }

    internal suspend fun submitManualMoonlight(
        hostPort: ParsedHostPort,
        editingConnectionId: String? = null,
        onConnectionIdChanged: (oldId: String, newId: String) -> Unit = { _, _ -> },
    ): CustomConnectionSubmitResult =
        if (editingConnectionId != null) {
            viewModel.updateRememberedMoonlightAddress(
                connectionId = editingConnectionId,
                hostPort = hostPort,
                onHostIdChanged = onConnectionIdChanged,
            )
        } else {
            viewModel.submitManualMoonlight(hostPort)
        }

    internal fun buildBindControllerPickerOrLaunch(
        connectionId: String,
        state: ConnectionsUiState,
    ): PendingBindControllerPicker? {
        val mainUi = mainViewModel.uiState.value
        val eligible = mainUi.slots.filter { !it.isDisconnecting && it.boundConnectionId != connectionId }
        return when {
            eligible.isEmpty() -> {
                nav.toSetupInput()
                null
            }
            eligible.size == 1 -> {
                nav.toConfigureBindings(eligible.first().id, preselectedHostId = connectionId)
                null
            }
            else -> {
                val pcName =
                    resolveBoundNamesForConnection(connectionId, state)?.first
                        ?: hub.summary(connectionId)?.label
                        ?: connectionId
                val options =
                    eligible
                        .map { slot ->
                            val host = slot.boundStatus?.label
                            val detail =
                                when {
                                    host == null -> getString(R.string.dish_not_bound)
                                    isSlotStreaming(slot.boundStatus, mainUi.slotAssignments[slot.id]) ->
                                        getString(R.string.card_prefix_and_name, getString(R.string.dish_streaming), host)
                                    else ->
                                        getString(R.string.card_prefix_and_name, getString(R.string.dish_waiting), host)
                                }
                            BindControllerOptionUi(slotId = slot.id, name = slot.name, detail = detail)
                        }.toDishList()
                PendingBindControllerPicker(connectionId = connectionId, pcName = pcName, options = options)
            }
        }
    }

    internal fun editAddressPrefillFor(connectionId: String): AddAddressPrefill? {
        val sat = viewModel.rememberedSatelliteAddressPrefill(connectionId)
        if (sat != null) {
            return AddAddressPrefill(
                kind = AddHostTargetKind.SATELLITE,
                host = sat.first,
                udpPort = sat.second,
                editingConnectionId = connectionId,
            )
        }
        val moon = viewModel.rememberedMoonlightAddressPrefill(connectionId)
        return moon?.let {
            AddAddressPrefill(
                kind = AddHostTargetKind.MOONLIGHT,
                host = it,
                editingConnectionId = connectionId,
            )
        }
    }

    internal fun openConfigureBinding(
        slotId: String,
        preselectedHostId: String? = null,
    ) = nav.toConfigureBindings(slotId, preselectedHostId)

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
            openPairing(satDisc.server)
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

    private fun handleBluetoothSummaryAction(summary: ConnectionSummary) {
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
            PcDetailIntent.PairAgain, PcDetailIntent.ReopenPairing -> pairAgainConnection(connectionId)
            PcDetailIntent.ForgetConfirmed -> hub.forgetConnection(connectionId)
            PcDetailIntent.InspectHost -> nav.toHostInspector(connectionId, hub.summary(connectionId)?.label ?: connectionId)
            PcDetailIntent.PinToHomeScreen -> pinPcShortcut(connectionId, state)
            PcDetailIntent.BindController, PcDetailIntent.EditAddress -> Unit
            PcDetailIntent.CopyAddress -> copyConnectionAddress(connectionId, state)
            is PcDetailIntent.OpenController -> nav.toConfigureBindings(intent.slotId)
            else -> Unit
        }
    }

    private fun copyConnectionAddress(
        connectionId: String,
        state: ConnectionsUiState,
    ) {
        val address =
            pcDetailUiFor(this, state, connectionId)
                ?.address
                ?.takeIf { it.isNotBlank() } ?: return
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.pc_detail_copy_address), address))
        notifications.info(
            glyph = R.drawable.ic_satellite_connected,
            title = getString(R.string.pc_detail_address_copied),
            key = "copy-address",
        )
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
            PcActionKind.HOW_TO_UPDATE ->
                openExternalLink(getString(R.string.url_github), notifications, getString(R.string.dish_how_to_update))
            PcActionKind.UPDATE_DISH ->
                openExternalLink(getString(R.string.url_github), notifications, getString(R.string.dish_update_dish))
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
        val server = satellite.resolveServerById(connectionId) ?: return
        openPairing(server)
    }

    private fun openPairing(server: DiscoveredServer) = viewModel.openSatellitePairing(server)

    private fun onSatelliteEvent(ev: ConnectionEvent) {
        when (ev) {
            is ConnectionEvent.PairingRequired -> openPairing(ev.server)
            is ConnectionEvent.Error ->
                onConnectionError(connectionErrorWords(ev.error, ContextStringLookup(this)).body, ev.error)
        }
    }

    private fun onConnectionError(
        message: String,
        error: com.tinkernorth.dish.source.connection.ConnectionError? = null,
    ) {
        if (viewModel.onSatellitePairingError(message, error)) return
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
        val sat = satellite.resolveServerById(connectionId)
        if (sat != null) {
            openPairing(sat)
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
internal class ConnectionsComposeActions(
    private val activity: ConnectionsActivity,
) {
    fun scan() = activity.startScan()

    fun addBluetooth() = activity.addBluetooth()

    fun getSatellite() = activity.openGetSatellite()

    fun grantLocalNetwork() = activity.requestLocalNetworkPermission()

    fun openAppSettings() = activity.openAppDetailsSettings()

    fun blockerAction(blockerId: String) = activity.handleBlockerAction(blockerId)

    suspend fun submitSatellite(
        address: ParsedSatelliteAddress,
        editingConnectionId: String? = null,
        onConnectionIdChanged: (oldId: String, newId: String) -> Unit = { _, _ -> },
    ): CustomConnectionSubmitResult = activity.submitManualSatellite(address, editingConnectionId, onConnectionIdChanged)

    suspend fun submitMoonlight(
        hostPort: ParsedHostPort,
        editingConnectionId: String? = null,
        onConnectionIdChanged: (oldId: String, newId: String) -> Unit = { _, _ -> },
    ): CustomConnectionSubmitResult = activity.submitManualMoonlight(hostPort, editingConnectionId, onConnectionIdChanged)

    fun buildBindPickerOrLaunch(
        connectionId: String,
        state: ConnectionsUiState,
    ): PendingBindControllerPicker? = activity.buildBindControllerPickerOrLaunch(connectionId, state)

    fun editAddressPrefill(connectionId: String): AddAddressPrefill? = activity.editAddressPrefillFor(connectionId)

    fun openConfigureBinding(
        slotId: String,
        preselectedHostId: String? = null,
    ) = activity.openConfigureBinding(slotId, preselectedHostId)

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
