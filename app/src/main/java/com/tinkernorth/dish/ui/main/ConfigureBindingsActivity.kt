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
import androidx.compose.runtime.Stable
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
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.source.system.PERMISSION
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.applyDishActivityTransitions
import com.tinkernorth.dish.ui.common.connectionErrorWords
import com.tinkernorth.dish.ui.common.enableDishEdgeToEdge
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.MoonlightPinDialogHost
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.connections.postMoonlightEventNotification
import com.tinkernorth.dish.ui.kit.DishSuspendCallback
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.screens.AddByAddressModalSheet
import com.tinkernorth.dish.ui.screens.BindingRateLeaf
import com.tinkernorth.dish.ui.screens.ButtonRemapScreen
import com.tinkernorth.dish.ui.screens.ControllerBatteryLeaf
import com.tinkernorth.dish.ui.screens.ControllerDetailCallbacks
import com.tinkernorth.dish.ui.screens.ControllerDetailScreen
import com.tinkernorth.dish.ui.screens.ControllerDetailUi
import com.tinkernorth.dish.ui.screens.ControllerDetailViewModel
import com.tinkernorth.dish.ui.screens.ControllerRateLeaf
import com.tinkernorth.dish.ui.screens.CustomConnectionSubmitResult
import com.tinkernorth.dish.ui.screens.DirectPollRateLeaf
import com.tinkernorth.dish.ui.screens.EditBindingCallbacks
import com.tinkernorth.dish.ui.screens.EditBindingScreen
import com.tinkernorth.dish.ui.screens.EditBindingUi
import com.tinkernorth.dish.ui.screens.PairingModalSheet
import com.tinkernorth.dish.ui.screens.SlotDetailStoreSnapshot
import com.tinkernorth.dish.ui.screens.buildEditBindingUi
import com.tinkernorth.dish.ui.screens.collectSlotDetailStoreSnapshot
import com.tinkernorth.dish.ui.screens.controllerRowsFrom
import com.tinkernorth.dish.ui.screens.dispatchControllerDetailIntent
import com.tinkernorth.dish.ui.screens.dispatchEditBindingIntent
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
 * Standalone entry point for editing a controller binding (D-70, D-82, D-88): hosts the exact
 * same Draft [EditBindingScreen] shared with the in-app shell, with seamless navigation into
 * immediate-apply [ControllerDetailScreen] and [ButtonRemapScreen] when needed.
 */
@AndroidEntryPoint
class ConfigureBindingsActivity : BaseGamepadHostActivity() {
    @Inject lateinit var themePreferenceStore: ThemePreferenceStore

    @Inject lateinit var satellite: SatelliteConnectionManager

    @Inject lateinit var moonlight: MoonlightConnectionManager

    @Inject lateinit var foregroundDiscovery: ForegroundDiscoveryCoordinator

    @Inject lateinit var deviceNameStore: DeviceNameStore

    @Inject lateinit var hostFeatures: SatelliteHostFeaturesStore

    private lateinit var binding: ActivityConfigureBindingsBinding
    internal val viewModel: ConfigureBindingsViewModel by viewModels()
    internal val detailViewModel: ControllerDetailViewModel by viewModels()
    internal val mainViewModel: MainViewModel by viewModels()
    internal val connectionsViewModel: ConnectionsViewModel by viewModels()
    internal val nav by lazy { DishNavigator(this) }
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
        val preselectedHost = if (savedInstanceState == null) intent.getStringExtra(EXTRA_PRESELECTED_HOST_ID) else null
        viewModel.loadOrFollow(slotId, preselectedHostId = preselectedHost)
        moonlightPinHost = MoonlightPinDialogHost(this, connectionsViewModel::cancelMoonlightPairing)
        observeActivityStreams()
        val host = ConfigureBindingsHost(this)
        binding.composeBindingEditor.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.composeBindingEditor.setContent {
            ConfigureBindingsComposeRoot(
                initialSlotId = slotId,
                host = host,
                themePreferenceStore = themePreferenceStore,
                deviceNameStore = deviceNameStore,
            )
        }
    }

    internal fun openPadArrange() = nav.toPadArrange(detailViewModel.padArrangeSkin())

    internal fun openGamepad(slotId: String) {
        val cid =
            mainViewModel.uiState.value.slots
                .firstOrNull { it.id == slotId }
                ?.boundConnectionId ?: return
        nav.toGamepad(connectionId = cid, skin = mainViewModel.gamepadSkinFor(slotId))
    }

    internal fun openTouchpad(slotId: String) {
        val mainUi = mainViewModel.uiState.value
        val cid = mainUi.slots.firstOrNull { it.id == slotId }?.boundConnectionId ?: return
        if (mainUi.pointerBySlot[slotId]?.touchpadOpenable != true) return
        nav.toTouchpad(connectionId = cid, slotId = slotId)
    }

    internal fun requestMicPermission() {
        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    internal fun finishWithSuccessToast(state: ApplyState.Finished) {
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

    companion object {
        const val EXTRA_SLOT_ID = "extra_slot_id"
        const val EXTRA_PRESELECTED_HOST_ID = "extra_preselected_host_id"
    }
}

@Stable
private class ConfigureBindingsHost(
    private val activity: ConfigureBindingsActivity,
) {
    val bindingViewModel: ConfigureBindingsViewModel get() = activity.viewModel
    val detailViewModel: ControllerDetailViewModel get() = activity.detailViewModel
    val mainViewModel: MainViewModel get() = activity.mainViewModel
    val connectionsViewModel: ConnectionsViewModel get() = activity.connectionsViewModel
    val hostFeatures: SatelliteHostFeaturesStore get() = activity.hostFeatures
    val submitSatellite =
        DishSuspendCallback<ParsedSatelliteAddress, CustomConnectionSubmitResult>(
            activity.connectionsViewModel::submitManualSatellite,
        )
    val submitMoonlight =
        DishSuspendCallback<ParsedHostPort, CustomConnectionSubmitResult>(
            activity.connectionsViewModel::submitManualMoonlight,
        )

    fun checkButtons(
        slotId: String,
        name: String,
    ) = activity.nav.toInputInspector(slotId, name)

    fun openSettings() = activity.nav.toSettings()

    fun manageConnections() = activity.nav.toConnections()

    fun openPadArrange() = activity.openPadArrange()

    fun openGamepad(slotId: String) = activity.openGamepad(slotId)

    fun openTouchpad(slotId: String) = activity.openTouchpad(slotId)

    fun requestMicPermission() = activity.requestMicPermission()

    fun finishedSuccess(state: ApplyState.Finished) = activity.finishWithSuccessToast(state)

    fun navigateBack() = activity.finish()
}

private enum class StandaloneBindingPane {
    EDIT_BINDING,
    CONTROLLER_SETTINGS,
    BUTTON_REMAP,
}

@Composable
private fun ConfigureBindingsComposeRoot(
    initialSlotId: String,
    host: ConfigureBindingsHost,
    themePreferenceStore: ThemePreferenceStore,
    deviceNameStore: DeviceNameStore,
) {
    val themeMode by themePreferenceStore.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val reduceMotion = remember(context) { isReduceMotionEnabled(context) }

    DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
        CompositionLocalProvider(LocalDishReduceMotion provides reduceMotion) {
            ConfigureBindingsContentLeaf(initialSlotId = initialSlotId, host = host)
            ConfigureBindingsPairingLeaf(
                connectionsViewModel = host.connectionsViewModel,
                deviceNameStore = deviceNameStore,
            )
        }
    }
}

@Composable
private fun ConfigureBindingsContentLeaf(
    initialSlotId: String,
    host: ConfigureBindingsHost,
) {
    val configState by host.bindingViewModel.ui.collectAsStateWithLifecycle()
    val applyState by host.bindingViewModel.applyState.collectAsStateWithLifecycle()
    val mainUi by host.mainViewModel.structuralUiState.collectAsStateWithLifecycle()
    val connUi by host.connectionsViewModel.ui.collectAsStateWithLifecycle()
    val features by host.hostFeatures.state.collectAsStateWithLifecycle()

    LaunchedEffect(applyState) {
        val finished = applyState as? ApplyState.Finished ?: return@LaunchedEffect
        if (finished.errorMessage == null) host.finishedSuccess(finished)
    }
    LaunchedEffect(host.bindingViewModel) {
        host.bindingViewModel.micPermissionRequests.collect { host.requestMicPermission() }
    }

    val activeSlotId = configState.snapshot?.slotId ?: initialSlotId
    val stores = collectSlotDetailStoreSnapshot(activeSlotId, host.detailViewModel)
    val context = LocalContext.current
    val rows = remember(mainUi) { controllerRowsFrom(mainUi) }
    val detailRow = remember(rows, activeSlotId) { rows.firstOrNull { it.slot.id == activeSlotId } }
    val hostMeta = remember(connUi) { hostDestinationMetaMap(connUi) }
    val rowFeatures = detailRow?.slot?.boundConnectionId?.let { features[it] }
    val editUi =
        remember(context, detailRow, host.bindingViewModel, configState, applyState, hostMeta, rowFeatures) {
            buildEditBindingUi(context, detailRow, host.bindingViewModel, configState, applyState, hostMeta, rowFeatures)
        }
    val detailUi = remember(detailRow, stores, host.detailViewModel) { detailRow?.let(host.detailViewModel::detailFor) }

    ConfigureBindingsPaneHost(
        editUi = editUi,
        detailUi = detailUi,
        detailRow = detailRow,
        stores = stores,
        host = host,
    )
}

@Composable
private fun ConfigureBindingsPaneHost(
    editUi: EditBindingUi?,
    detailUi: ControllerDetailUi?,
    detailRow: ControllerRow?,
    stores: SlotDetailStoreSnapshot,
    host: ConfigureBindingsHost,
) {
    var activePane by rememberSaveable { mutableStateOf(StandaloneBindingPane.EDIT_BINDING) }
    var showCustomConnectionSheet by rememberSaveable { mutableStateOf(false) }
    val safeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout).union(WindowInsets.ime)

    Box(modifier = Modifier.fillMaxSize().windowInsetsPadding(safeInsets)) {
        when (activePane) {
            StandaloneBindingPane.BUTTON_REMAP ->
                if (detailUi != null) {
                    ButtonRemapScreen(
                        controllerName = detailUi.name,
                        overrides = stores.remaps,
                        onSetMapping = { src, dst -> host.detailViewModel.setRemap(detailUi.slotId, src, dst) },
                        onResetAll = { host.detailViewModel.resetRemaps(detailUi.slotId) },
                        onBack = { activePane = StandaloneBindingPane.CONTROLLER_SETTINGS },
                    )
                }

            StandaloneBindingPane.CONTROLLER_SETTINGS ->
                if (detailUi != null) {
                    StandaloneControllerSettingsPane(
                        detailUi = detailUi,
                        detailRow = detailRow,
                        host = host,
                        onOpenBinding = { activePane = StandaloneBindingPane.EDIT_BINDING },
                        onOpenRemap = { activePane = StandaloneBindingPane.BUTTON_REMAP },
                    )
                }

            StandaloneBindingPane.EDIT_BINDING ->
                if (editUi != null) {
                    StandaloneEditBindingPane(
                        editUi = editUi,
                        detailRow = detailRow,
                        host = host,
                        onOpenControllerSettings = { activePane = StandaloneBindingPane.CONTROLLER_SETTINGS },
                        onOpenCustomConnection = { showCustomConnectionSheet = true },
                    )
                }
        }
        if (showCustomConnectionSheet) {
            AddByAddressModalSheet(
                onSubmitSatellite = host.submitSatellite,
                onSubmitMoonlight = host.submitMoonlight,
                onDismiss = { showCustomConnectionSheet = false },
            )
        }
    }
}

@Composable
private fun StandaloneEditBindingPane(
    editUi: EditBindingUi,
    detailRow: ControllerRow?,
    host: ConfigureBindingsHost,
    onOpenControllerSettings: () -> Unit,
    onOpenCustomConnection: () -> Unit,
) {
    val callbacks =
        remember(host, onOpenControllerSettings, onOpenCustomConnection) {
            EditBindingCallbacks(
                onOpenControllerSettings = { _ -> onOpenControllerSettings() },
                onManageConnections = host::manageConnections,
                onCustomConnection = onOpenCustomConnection,
                onRequestMicPermission = host::requestMicPermission,
                onOpenGamepad = host::openGamepad,
                onOpenTouchpad = host::openTouchpad,
                onUnbindConfirmed = { targetSlot -> unbindAndLeave(host.detailViewModel, targetSlot, host::navigateBack) },
            )
        }
    EditBindingScreen(
        ui = editUi,
        showBackButton = true,
        onBack = host::navigateBack,
        onIntent = { intent ->
            dispatchEditBindingIntent(editUi.slotId, intent, host.detailViewModel, host.bindingViewModel, callbacks)
        },
        batteryBadge = { ControllerBatteryLeaf(slotId = editUi.slotId, row = detailRow, main = host.mainViewModel) },
        telemetryFooter = { BindingRateLeaf(slotId = editUi.slotId, row = detailRow, main = host.mainViewModel) },
    )
}

@Composable
private fun StandaloneControllerSettingsPane(
    detailUi: ControllerDetailUi,
    detailRow: ControllerRow?,
    host: ConfigureBindingsHost,
    onOpenBinding: () -> Unit,
    onOpenRemap: () -> Unit,
) {
    val callbacks =
        remember(host, onOpenBinding, onOpenRemap) {
            ControllerDetailCallbacks(
                onOpenBinding = { _ -> onOpenBinding() },
                onOpenButtonRemap = { _ -> onOpenRemap() },
                onCheckButtons = host::checkButtons,
                onOpenSettings = host::openSettings,
                onRequestMicPermission = host::requestMicPermission,
                onOpenPadArrange = host::openPadArrange,
            )
        }
    ControllerDetailScreen(
        ui = detailUi,
        showBackButton = true,
        onBack = onOpenBinding,
        onIntent = { intent ->
            dispatchControllerDetailIntent(detailUi.slotId, detailUi.name, intent, host.detailViewModel, callbacks)
        },
        directPollBadge = {
            DirectPollRateLeaf(
                slotId = detailUi.slotId,
                usbDirectEnabled = detailUi.usbDirectEnabled,
                directVerified = detailUi.directVerified,
                fallbackPollHz = detailUi.directPollHz,
                binding = host.bindingViewModel,
            )
        },
        hardwareTelemetry = {
            ControllerRateLeaf(slotId = detailUi.slotId, row = detailRow, main = host.mainViewModel)
        },
    )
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

private fun unbindAndLeave(
    detailViewModel: ControllerDetailViewModel,
    slotId: String,
    onNavigateBack: () -> Unit,
) {
    detailViewModel.unbindWithUndo(slotId)
    onNavigateBack()
}
