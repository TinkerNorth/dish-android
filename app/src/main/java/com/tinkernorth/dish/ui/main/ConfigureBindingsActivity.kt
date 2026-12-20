// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.Manifest
import android.os.Bundle
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.app.ActivityCompat
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ForegroundDiscoveryCoordinator
import com.tinkernorth.dish.core.model.DishNotification
import com.tinkernorth.dish.databinding.ActivityConfigureBindingsBinding
import com.tinkernorth.dish.source.connection.ConnectionEvent
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.satelliteConnectionIdFor
import com.tinkernorth.dish.source.store.DeviceNameStore
import com.tinkernorth.dish.source.store.RemapButton
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.source.system.PERMISSION
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.applyDishActivityTransitions
import com.tinkernorth.dish.ui.common.connectionErrorWords
import com.tinkernorth.dish.ui.common.enableDishEdgeToEdge
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.MoonlightPinDialogHost
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.connections.postMoonlightEventNotification
import com.tinkernorth.dish.ui.kit.DishMap
import com.tinkernorth.dish.ui.kit.DishSuspendCallback
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.screens.AddByAddressModalSheet
import com.tinkernorth.dish.ui.screens.ButtonRemapScreen
import com.tinkernorth.dish.ui.screens.ControllerDetailScreen
import com.tinkernorth.dish.ui.screens.ControllerDetailUi
import com.tinkernorth.dish.ui.screens.ControllerDetailViewModel
import com.tinkernorth.dish.ui.screens.CustomConnectionSubmitResult
import com.tinkernorth.dish.ui.screens.DirectPollRateLeaf
import com.tinkernorth.dish.ui.screens.PairingModalSheet
import com.tinkernorth.dish.ui.screens.SlotDetailStoreSnapshot
import com.tinkernorth.dish.ui.screens.UnifiedDetailCallbacks
import com.tinkernorth.dish.ui.screens.buildUnifiedControllerDetailUi
import com.tinkernorth.dish.ui.screens.collectSlotDetailStoreSnapshot
import com.tinkernorth.dish.ui.screens.controllerRowsFrom
import com.tinkernorth.dish.ui.screens.dispatchUnifiedDetailIntent
import com.tinkernorth.dish.ui.screens.hostDestinationMetaMap
import com.tinkernorth.dish.ui.screens.isReduceMotionEnabled
import com.tinkernorth.dish.ui.screens.isSatelliteConnectedInUi
import com.tinkernorth.dish.ui.screens.pairingUiFor
import com.tinkernorth.dish.ui.screens.resolveDarkTheme
import com.tinkernorth.dish.ui.theme.DishTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Standalone entry point for configuring a controller binding (D-70, D-82): hosts the exact same
 * unified single-page [ControllerDetailScreen] shared with the in-app shell so every entry point
 * (deep link, notification, card tap, Bind) renders zero split-brain.
 */
@AndroidEntryPoint
class ConfigureBindingsActivity : BaseGamepadHostActivity() {
    @Inject lateinit var themePreferenceStore: ThemePreferenceStore

    @Inject lateinit var satellite: SatelliteConnectionManager

    @Inject lateinit var moonlight: MoonlightConnectionManager

    @Inject lateinit var foregroundDiscovery: ForegroundDiscoveryCoordinator

    @Inject lateinit var deviceNameStore: DeviceNameStore

    private lateinit var binding: ActivityConfigureBindingsBinding
    private val viewModel: ConfigureBindingsViewModel by viewModels()
    private val detailViewModel: ControllerDetailViewModel by viewModels()
    private val mainViewModel: MainViewModel by viewModels()
    private val connectionsViewModel: ConnectionsViewModel by viewModels()
    private val nav by lazy { DishNavigator(this) }
    private lateinit var moonlightPinHost: MoonlightPinDialogHost

    override val showsStreamingPill: Boolean get() = false

    private val micPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { refreshMicPermissions() }

    private fun refreshMicPermissions() {
        detailViewModel.refreshMicPermission()
        viewModel.refreshMicPermission()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityConfigureBindingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        installGamepadHost(binding.root)
        enableDishEdgeToEdge()
        ViewCompat.setOnApplyWindowInsetsListener(binding.lowPowerChipContainer, ::padOverlayForSystemBars)
        binding.root.findViewById<View>(R.id.llMicChip)?.let { micChip ->
            ViewCompat.setOnApplyWindowInsetsListener(micChip, ::padOverlayForSystemBars)
        }
        applyDishActivityTransitions()

        val slotId = intent.getStringExtra(EXTRA_SLOT_ID)
        if (slotId == null) {
            finish()
            return
        }
        viewModel.load(slotId)
        moonlightPinHost = MoonlightPinDialogHost(this, connectionsViewModel::cancelMoonlightPairing)
        observeActivityStreams()
        val submitSatellite = DishSuspendCallback(connectionsViewModel::submitManualSatellite)
        val submitMoonlight = DishSuspendCallback(connectionsViewModel::submitManualMoonlight)
        binding.composeBindingEditor.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.composeBindingEditor.setContent {
            ConfigureBindingsComposeRoot(
                initialSlotId = slotId,
                viewModel = viewModel,
                detailViewModel = detailViewModel,
                mainViewModel = mainViewModel,
                connectionsViewModel = connectionsViewModel,
                themePreferenceStore = themePreferenceStore,
                deviceNameStore = deviceNameStore,
                onCheckButtons = nav::toInputInspector,
                onOpenSettings = nav::toSettings,
                onManageConnections = nav::toConnections,
                onSubmitSatellite = submitSatellite,
                onSubmitMoonlight = submitMoonlight,
                onRequestMicPermission = ::requestMicPermission,
                onFinishedSuccess = ::finishWithSuccessToast,
                onNavigateBack = ::finish,
            )
        }
    }

    private fun observeActivityStreams() {
        observeWhileStarted(connectionsViewModel.moonlightPin, moonlightPinHost::render)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { satellite.events.collect(::onSatelliteEvent) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { moonlight.events.collect(::onMoonlightEvent) }
        }
    }

    private fun onSatelliteEvent(event: ConnectionEvent) {
        when (event) {
            is ConnectionEvent.PairingRequired -> connectionsViewModel.openSatellitePairing(event.server)
            is ConnectionEvent.Error -> {
                val message = connectionErrorWords(event.error, ContextStringLookup(this)).body
                if (!connectionsViewModel.onSatellitePairingError(message)) {
                    notifications.error(
                        glyph = R.drawable.ic_satellite_off,
                        title = getString(R.string.satellite_fallback_name),
                        body = message,
                    )
                }
            }
        }
    }

    private fun onMoonlightEvent(event: MoonlightConnectionEvent) = postMoonlightEventNotification(this, notifications, event)

    private fun requestMicPermission() {
        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    override fun onStart() {
        super.onStart()
        foregroundDiscovery.setConfigureBindingsActivityStarted(true)
        viewModel.refreshMoonlight()
        refreshMicPermissions()
    }

    override fun onResume() {
        super.onResume()
        foregroundDiscovery.syncPermission(ActivityCompat.shouldShowRequestPermissionRationale(this, PERMISSION))
    }

    override fun onStop() {
        foregroundDiscovery.setConfigureBindingsActivityStarted(false)
        super.onStop()
    }

    override fun onDestroy() {
        if (::moonlightPinHost.isInitialized) moonlightPinHost.dismiss()
        super.onDestroy()
    }

    private fun padOverlayForSystemBars(
        view: View,
        insets: WindowInsetsCompat,
    ): WindowInsetsCompat {
        val bars = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars())
        val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
        val edges = Insets.max(bars, cutout)
        view.updatePadding(left = edges.left, top = edges.top, right = edges.right, bottom = edges.bottom)
        return insets
    }

    private fun finishWithSuccessToast(state: ApplyState.Finished) {
        val warning = state.warningMessage
        if (warning != null) {
            notifications.postDeferred(
                severity = DishNotification.Severity.WARN,
                title = getString(R.string.binding_apply_warn_title),
                body = warning,
            )
        } else {
            notifications.postDeferred(
                severity = DishNotification.Severity.SUCCESS,
                title = getString(R.string.binding_apply_success_title),
                body = getString(R.string.binding_apply_success_detail, state.controllerName, state.hostName),
            )
        }
        finish()
    }

    companion object {
        const val EXTRA_SLOT_ID = "extra_slot_id"
    }
}

@Composable
private fun ConfigureBindingsComposeRoot(
    initialSlotId: String,
    viewModel: ConfigureBindingsViewModel,
    detailViewModel: ControllerDetailViewModel,
    mainViewModel: MainViewModel,
    connectionsViewModel: ConnectionsViewModel,
    themePreferenceStore: ThemePreferenceStore,
    deviceNameStore: DeviceNameStore,
    onCheckButtons: (slotId: String, name: String) -> Unit,
    onOpenSettings: () -> Unit,
    onManageConnections: () -> Unit,
    onSubmitSatellite: DishSuspendCallback<ParsedSatelliteAddress, CustomConnectionSubmitResult>,
    onSubmitMoonlight: DishSuspendCallback<ParsedHostPort, CustomConnectionSubmitResult>,
    onRequestMicPermission: () -> Unit,
    onFinishedSuccess: (ApplyState.Finished) -> Unit,
    onNavigateBack: () -> Unit,
) {
    val themeMode by themePreferenceStore.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val reduceMotion = remember(context) { isReduceMotionEnabled(context) }

    DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
        CompositionLocalProvider(LocalDishReduceMotion provides reduceMotion) {
            ConfigureBindingsContentLeaf(
                initialSlotId = initialSlotId,
                viewModel = viewModel,
                detailViewModel = detailViewModel,
                mainViewModel = mainViewModel,
                connectionsViewModel = connectionsViewModel,
                onCheckButtons = onCheckButtons,
                onOpenSettings = onOpenSettings,
                onManageConnections = onManageConnections,
                onSubmitSatellite = onSubmitSatellite,
                onSubmitMoonlight = onSubmitMoonlight,
                onRequestMicPermission = onRequestMicPermission,
                onFinishedSuccess = onFinishedSuccess,
                onNavigateBack = onNavigateBack,
            )
            ConfigureBindingsPairingLeaf(
                connectionsViewModel = connectionsViewModel,
                deviceNameStore = deviceNameStore,
            )
        }
    }
}

@Composable
private fun ConfigureBindingsContentLeaf(
    initialSlotId: String,
    viewModel: ConfigureBindingsViewModel,
    detailViewModel: ControllerDetailViewModel,
    mainViewModel: MainViewModel,
    connectionsViewModel: ConnectionsViewModel,
    onCheckButtons: (slotId: String, name: String) -> Unit,
    onOpenSettings: () -> Unit,
    onManageConnections: () -> Unit,
    onSubmitSatellite: DishSuspendCallback<ParsedSatelliteAddress, CustomConnectionSubmitResult>,
    onSubmitMoonlight: DishSuspendCallback<ParsedHostPort, CustomConnectionSubmitResult>,
    onRequestMicPermission: () -> Unit,
    onFinishedSuccess: (ApplyState.Finished) -> Unit,
    onNavigateBack: () -> Unit,
) {
    val configState by viewModel.ui.collectAsStateWithLifecycle()
    val applyState by viewModel.applyState.collectAsStateWithLifecycle()
    val mainUi by mainViewModel.structuralUiState.collectAsStateWithLifecycle()
    val connUi by connectionsViewModel.ui.collectAsStateWithLifecycle()

    LaunchedEffect(applyState) {
        val finished = applyState as? ApplyState.Finished ?: return@LaunchedEffect
        if (finished.errorMessage == null) onFinishedSuccess(finished)
    }
    LaunchedEffect(viewModel) {
        viewModel.micPermissionRequests.collect { onRequestMicPermission() }
    }

    val activeSlotId = configState.snapshot?.slotId ?: initialSlotId
    val stores = collectSlotDetailStoreSnapshot(activeSlotId, detailViewModel)
    val detailUi =
        collectBindingsDetailUi(
            activeSlotId = activeSlotId,
            mainUi = mainUi,
            connUi = connUi,
            stores = stores,
            detailViewModel = detailViewModel,
            bindingViewModel = viewModel,
            configState = configState,
            applyState = applyState,
        )

    ConfigureBindingsContent(
        detailUi = detailUi,
        remapOverrides = stores.remaps,
        detailViewModel = detailViewModel,
        bindingViewModel = viewModel,
        onCheckButtons = onCheckButtons,
        onOpenSettings = onOpenSettings,
        onManageConnections = onManageConnections,
        onSubmitSatellite = onSubmitSatellite,
        onSubmitMoonlight = onSubmitMoonlight,
        onRequestMicPermission = onRequestMicPermission,
        onNavigateBack = onNavigateBack,
    )
}

@Composable
private fun collectBindingsDetailUi(
    activeSlotId: String,
    mainUi: MainUiState,
    connUi: ConnectionsUiState,
    stores: SlotDetailStoreSnapshot,
    detailViewModel: ControllerDetailViewModel,
    bindingViewModel: ConfigureBindingsViewModel,
    configState: ConfigUiState,
    applyState: ApplyState,
): ControllerDetailUi? {
    val context = LocalContext.current
    val rows = remember(mainUi) { controllerRowsFrom(mainUi) }
    val detailRow = remember(rows, activeSlotId) { rows.firstOrNull { it.slot.id == activeSlotId } }
    val hostMeta = remember(connUi) { hostDestinationMetaMap(connUi) }
    return remember(context, detailRow, stores, detailViewModel, bindingViewModel, configState, applyState, hostMeta) {
        buildUnifiedControllerDetailUi(context, detailRow, detailViewModel, bindingViewModel, configState, applyState, hostMeta)
    }
}

@Composable
private fun ConfigureBindingsPairingLeaf(
    connectionsViewModel: ConnectionsViewModel,
    deviceNameStore: DeviceNameStore,
) {
    val pairing by connectionsViewModel.activePairing.collectAsStateWithLifecycle()
    val expiresAtElapsedMs by connectionsViewModel.activePairingExpiresAtElapsedMs.collectAsStateWithLifecycle()
    val pairingId = pairing?.server?.let(::satelliteConnectionIdFor)
    LaunchedEffect(pairingId, connectionsViewModel) {
        val targetId = pairingId ?: return@LaunchedEffect
        connectionsViewModel.ui
            .map { ui -> isSatelliteConnectedInUi(ui, targetId) }
            .distinctUntilChanged()
            .filter { it }
            .collect { connectionsViewModel.dismissSatellitePairing() }
    }
    val active = pairing ?: return
    val deviceName by deviceNameStore.state.collectAsStateWithLifecycle()
    val sheetUi =
        remember(active, expiresAtElapsedMs, deviceName) {
            pairingUiFor(active.copy(expiresAtElapsedMs = expiresAtElapsedMs ?: active.expiresAtElapsedMs), deviceName)
        } ?: return
    PairingModalSheet(
        ui = sheetUi,
        onSubmitPin = connectionsViewModel::submitSatellitePairingPin,
        onRetryApproval = connectionsViewModel::retrySatellitePairingApproval,
        onSaveDeviceName = deviceNameStore::setName,
        onDismiss = connectionsViewModel::dismissSatellitePairing,
    )
}

@Composable
private fun ConfigureBindingsContent(
    detailUi: ControllerDetailUi?,
    remapOverrides: DishMap<RemapButton, RemapButton>,
    detailViewModel: ControllerDetailViewModel,
    bindingViewModel: ConfigureBindingsViewModel,
    onCheckButtons: (slotId: String, name: String) -> Unit,
    onOpenSettings: () -> Unit,
    onManageConnections: () -> Unit,
    onSubmitSatellite: DishSuspendCallback<ParsedSatelliteAddress, CustomConnectionSubmitResult>,
    onSubmitMoonlight: DishSuspendCallback<ParsedHostPort, CustomConnectionSubmitResult>,
    onRequestMicPermission: () -> Unit,
    onNavigateBack: () -> Unit,
) {
    var showingRemap by rememberSaveable { mutableStateOf(false) }
    var showCustomConnectionSheet by rememberSaveable { mutableStateOf(false) }
    val safeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout).union(WindowInsets.ime)
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(safeInsets),
    ) {
        if (showingRemap && detailUi != null) {
            ButtonRemapScreen(
                controllerName = detailUi.name,
                overrides = remapOverrides,
                onSetMapping = { src, dst -> detailViewModel.setRemap(detailUi.slotId, src, dst) },
                onResetAll = { detailViewModel.resetRemaps(detailUi.slotId) },
                onBack = { showingRemap = false },
            )
        } else if (detailUi != null) {
            ConfigureBindingsDetailPane(
                detailUi = detailUi,
                detailViewModel = detailViewModel,
                bindingViewModel = bindingViewModel,
                onOpenRemap = { showingRemap = true },
                onOpenCustomConnection = { showCustomConnectionSheet = true },
                onCheckButtons = onCheckButtons,
                onOpenSettings = onOpenSettings,
                onManageConnections = onManageConnections,
                onRequestMicPermission = onRequestMicPermission,
                onNavigateBack = onNavigateBack,
            )
        }
        if (showCustomConnectionSheet) {
            AddByAddressModalSheet(
                onSubmitSatellite = onSubmitSatellite,
                onSubmitMoonlight = onSubmitMoonlight,
                onDismiss = { showCustomConnectionSheet = false },
            )
        }
    }
}

@Composable
private fun ConfigureBindingsDetailPane(
    detailUi: ControllerDetailUi,
    detailViewModel: ControllerDetailViewModel,
    bindingViewModel: ConfigureBindingsViewModel,
    onOpenRemap: () -> Unit,
    onOpenCustomConnection: () -> Unit,
    onCheckButtons: (slotId: String, name: String) -> Unit,
    onOpenSettings: () -> Unit,
    onManageConnections: () -> Unit,
    onRequestMicPermission: () -> Unit,
    onNavigateBack: () -> Unit,
) {
    val callbacks =
        remember(detailViewModel, onCheckButtons, onOpenSettings, onManageConnections, onRequestMicPermission, onNavigateBack) {
            UnifiedDetailCallbacks(
                onOpenButtonRemap = { _ -> onOpenRemap() },
                onCheckButtons = onCheckButtons,
                onOpenSettings = onOpenSettings,
                onManageConnections = onManageConnections,
                onCustomConnection = onOpenCustomConnection,
                onRequestMicPermission = onRequestMicPermission,
                onUnbindConfirmed = { targetSlot -> unbindAndLeave(detailViewModel, targetSlot, onNavigateBack) },
            )
        }
    ControllerDetailScreen(
        ui = detailUi,
        showBackButton = true,
        onBack = onNavigateBack,
        onIntent = { intent ->
            dispatchUnifiedDetailIntent(detailUi.slotId, detailUi.name, intent, detailViewModel, bindingViewModel, callbacks)
        },
        directPollBadge = {
            DirectPollRateLeaf(
                slotId = detailUi.slotId,
                usbDirectEnabled = detailUi.usbDirectEnabled,
                directVerified = detailUi.directVerified,
                fallbackPollHz = detailUi.directPollHz,
                binding = bindingViewModel,
            )
        },
    )
}

private fun unbindAndLeave(
    detailViewModel: ControllerDetailViewModel,
    slotId: String,
    onNavigateBack: () -> Unit,
) {
    detailViewModel.unbindWithUndo(slotId)
    onNavigateBack()
}
