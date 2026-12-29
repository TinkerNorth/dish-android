// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.setup

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.app.ActivityCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.LinkTier
import com.tinkernorth.dish.composer.linkTierFor
import com.tinkernorth.dish.databinding.ActivitySetupConnectionBinding
import com.tinkernorth.dish.databinding.SetupChoiceRowBinding
import com.tinkernorth.dish.runtime.ForegroundDiscoveryCoordinator
import com.tinkernorth.dish.source.connection.ManualSatelliteConnectResult
import com.tinkernorth.dish.source.connection.moonlight.MoonlightManualAddResult
import com.tinkernorth.dish.source.store.OnboardingPreferenceStore
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.source.system.PERMISSION
import com.tinkernorth.dish.source.system.isGranted
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.connectionErrorWords
import com.tinkernorth.dish.ui.common.moonlightErrorText
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.paintTierBadge
import com.tinkernorth.dish.ui.common.setupDishToolbar
import com.tinkernorth.dish.ui.common.toSetupBluetoothHost
import com.tinkernorth.dish.ui.common.toSetupConfigure
import com.tinkernorth.dish.ui.connections.MoonlightPinDialogHost
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishSuspendCallback
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.main.ContextStringLookup
import com.tinkernorth.dish.ui.main.chipTextRes
import com.tinkernorth.dish.ui.main.compatPillParts
import com.tinkernorth.dish.ui.screens.AddHostTargetKind
import com.tinkernorth.dish.ui.screens.CustomConnectionSubmitResult
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject

@AndroidEntryPoint
class SetupConnectionActivity : BaseGamepadHostActivity() {
    @Inject lateinit var onboarding: OnboardingPreferenceStore

    @Inject lateinit var foregroundDiscovery: ForegroundDiscoveryCoordinator

    @Inject lateinit var themePreferenceStore: ThemePreferenceStore

    private var views: ActivitySetupConnectionBinding? = null
    private val viewModel: SetupConnectionViewModel by viewModels()
    private val nav by lazy { DishNavigator(this) }

    private val customConnectionKind = MutableStateFlow<AddHostTargetKind?>(null)
    private val satelliteHostRows = MutableStateFlow<DishList<SetupListCardUi>>(emptyDishList())
    private val moonlightHostRows = MutableStateFlow<DishList<SetupListCardUi>>(emptyDishList())
    private var setupStarted = false
    private var lastSyncedStarted: Boolean? = null
    private var lastSyncedDestinationActive: Boolean? = null

    private data class ConnectionRenderState(
        val state: SetupConnectionViewModel.State,
        val fgActive: Boolean,
    )

    private val inputType: String by lazy { intent.getStringExtra(EXTRA_INPUT_TYPE) ?: INPUT_ONSCREEN }
    private val slotId: String by lazy { intent.getStringExtra(EXTRA_SLOT_ID).orEmpty() }

    private val pairing by lazy { SetupConnectionPairingHost(this, viewModel) }
    private val moonlightPinHost by lazy { MoonlightPinDialogHost(this, viewModel::cancelMoonlightPairing) }
    private var localNetworkDeniedDialog: AlertDialog? = null
    private var setupErrorDialog: AlertDialog? = null
    private var onLocalNetworkGranted: (() -> Unit)? = null

    private val localNetworkPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission(), ::onLocalNetworkPermission)

    private fun onLocalNetworkPermission(granted: Boolean) {
        val shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(this, PERMISSION)
        foregroundDiscovery.onPermissionResult(granted = granted, shouldShowRationale = shouldShowRationale)
        val resume = onLocalNetworkGranted
        onLocalNetworkGranted = null
        if (granted) {
            localNetworkDeniedDialog?.dismiss()
            localNetworkDeniedDialog = null
            resume?.invoke()
            return
        }
        showLocalNetworkDeniedDialog(resume)
    }

    private fun showLocalNetworkDeniedDialog(pendingResume: (() -> Unit)?) {
        localNetworkDeniedDialog?.dismiss()
        val permanentlyDenied = foregroundDiscovery.localNetworkDenied.value
        val messageRes =
            if (permanentlyDenied) R.string.local_network_denied_body else R.string.setup_conn_local_network_denied
        val positiveRes =
            if (permanentlyDenied) R.string.local_network_open_settings else R.string.setup_error_retry
        localNetworkDeniedDialog =
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.local_network_primer_title)
                .setMessage(messageRes)
                .setPositiveButton(positiveRes) { _, _ -> onLocalNetworkDeniedPositive(permanentlyDenied, pendingResume) }
                .setNeutralButton(R.string.dish_custom_connection) { _, _ -> openCustomConnectionSheet() }
                .setNegativeButton(R.string.dish_cancel, null)
                .setOnDismissListener { localNetworkDeniedDialog = null }
                .show()
    }

    private fun onLocalNetworkDeniedPositive(
        permanentlyDenied: Boolean,
        pendingResume: (() -> Unit)?,
    ) {
        if (permanentlyDenied) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        } else {
            withLocalNetwork(pendingResume ?: ::rescanIfNotActive)
        }
    }

    private fun rescanIfNotActive() {
        if (!foregroundDiscovery.foregroundDiscoveryActive.value) viewModel.rescanAll()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString(KEY_CUSTOM_CONNECTION_KIND)?.let { name ->
            customConnectionKind.value = AddHostTargetKind.entries.firstOrNull { it.name == name }
        }
        val binding = setScaffoldContent(ActivitySetupConnectionBinding::inflate)
        views = binding
        setupDishToolbar(binding.toolbar)
        wireSetupSkip(binding.toolbar, onboarding, nav)
        binding.toolbar.setNavigationOnClickListener { handleBack() }
        binding.breadcrumb.applyStep(SETUP_STEP_DESTINATION)

        bindDestinationChoices(binding)
        binding.btnBack.setOnClickListener { handleBack() }
        binding.btnRescan.setOnClickListener { handleRescanClick() }
        binding.btnGetSatellite.setOnClickListener { openExternalUrl(getString(R.string.url_github)) }
        binding.btnCustomConnection.setOnClickListener { openCustomConnectionSheet() }
        installSetupCardList(binding.hostList, satelliteHostRows, themePreferenceStore, viewModel::onHostTapped)
        installSetupCardList(binding.moonlightList, moonlightHostRows, themePreferenceStore, viewModel::onMoonlightHostTapped)
        installCustomConnectionSheet(binding)
        onBackPressedDispatcher.addCallback(this) { handleBack() }
        observe()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        customConnectionKind.value?.let { outState.putString(KEY_CUSTOM_CONNECTION_KIND, it.name) }
    }

    override fun onStart() {
        super.onStart()
        setupStarted = true
        syncForegroundSetupState()
    }

    override fun onResume() {
        super.onResume()
        val shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(this, PERMISSION)
        if (foregroundDiscovery.refreshPermission(shouldShowRationale)) {
            localNetworkDeniedDialog?.dismiss()
            localNetworkDeniedDialog = null
        }
    }

    override fun onStop() {
        setupStarted = false
        syncForegroundSetupState(destinationActive = false)
        super.onStop()
    }

    override fun onDestroy() {
        pairing.close()
        moonlightPinHost.dismiss()
        localNetworkDeniedDialog?.dismiss()
        localNetworkDeniedDialog = null
        setupErrorDialog?.dismiss()
        setupErrorDialog = null
        views = null
        super.onDestroy()
    }

    private fun bindDestinationChoices(binding: ActivitySetupConnectionBinding) {
        bindChoice(
            binding.cardSatellite,
            R.drawable.ic_satellite,
            R.string.setup_conn_satellite_title,
            R.string.setup_conn_satellite_body,
            linkTierFor(ConnectionKind.SATELLITE),
        ) {
            withLocalNetwork {
                viewModel.chooseSatellite(triggerScan = false)
                syncForegroundSetupState()
                if (!foregroundDiscovery.foregroundDiscoveryActive.value) viewModel.startDiscovery()
            }
        }
        bindChoice(
            binding.cardMoonlight,
            R.drawable.ic_pc_monitor,
            R.string.ml_dest_section,
            R.string.setup_conn_moonlight_body,
            linkTierFor(ConnectionKind.MOONLIGHT),
        ) {
            withLocalNetwork {
                viewModel.chooseMoonlight(triggerScan = false)
                syncForegroundSetupState()
                if (!foregroundDiscovery.foregroundDiscoveryActive.value) viewModel.startMoonlightDiscovery()
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            bindChoice(
                binding.cardBluetoothHost,
                R.drawable.ic_bluetooth,
                R.string.setup_conn_bt_host_title,
                R.string.setup_conn_bt_host_body,
                linkTierFor(ConnectionKind.BLUETOOTH),
            ) { nav.toSetupBluetoothHost(inputType, slotId) }
        } else {
            binding.cardBluetoothHost.root.visibility = View.GONE
        }
    }

    private fun handleRescanClick() {
        if (isGranted(this)) viewModel.rescanAll() else withLocalNetwork(::rescanIfNotActive)
    }

    private fun installCustomConnectionSheet(binding: ActivitySetupConnectionBinding) {
        val submitSatellite = DishSuspendCallback(::submitManualSatellite)
        val submitMoonlight = DishSuspendCallback(::submitManualMoonlight)
        binding.composeSetupSheet.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.composeSetupSheet.setContent {
            SetupCustomConnectionSheetHost(
                customConnectionKind = customConnectionKind,
                themePreferenceStore = themePreferenceStore,
                onSubmitSatellite = submitSatellite,
                onSubmitMoonlight = submitMoonlight,
                onDismiss = ::dismissCustomConnectionSheet,
            )
        }
    }

    private suspend fun submitManualSatellite(address: ParsedSatelliteAddress): CustomConnectionSubmitResult =
        when (val result = viewModel.connectManualSatellite(address)) {
            is ManualSatelliteConnectResult.Connected,
            is ManualSatelliteConnectResult.PairingRequired,
            -> CustomConnectionSubmitResult.Done
            is ManualSatelliteConnectResult.Failed ->
                CustomConnectionSubmitResult.Error(connectionErrorWords(result.error, ContextStringLookup(this)).body)
        }

    private suspend fun submitManualMoonlight(hostPort: ParsedHostPort): CustomConnectionSubmitResult =
        when (val result = viewModel.connectManualMoonlight(hostPort)) {
            is MoonlightManualAddResult.Added -> CustomConnectionSubmitResult.Done
            is MoonlightManualAddResult.Failed ->
                CustomConnectionSubmitResult.Error(moonlightErrorText(result.error, ContextStringLookup(this)))
        }

    private fun dismissCustomConnectionSheet() {
        customConnectionKind.value = null
    }

    private fun openCustomConnectionSheet() {
        customConnectionKind.value =
            if (viewModel.state.value.step == SetupConnectionViewModel.Step.MOONLIGHT) {
                AddHostTargetKind.MOONLIGHT
            } else {
                AddHostTargetKind.SATELLITE
            }
    }

    private fun syncForegroundSetupState(destinationActive: Boolean = viewModel.state.value.step != SetupConnectionViewModel.Step.PATH) {
        if (lastSyncedStarted == setupStarted && lastSyncedDestinationActive == destinationActive) return
        lastSyncedStarted = setupStarted
        lastSyncedDestinationActive = destinationActive
        foregroundDiscovery.setSetupConnectionState(started = setupStarted, destinationActive = destinationActive)
    }

    private fun observe() {
        val renderFlow =
            combine(viewModel.state, foregroundDiscovery.foregroundDiscoveryActive, ::ConnectionRenderState)
                .distinctUntilChanged()
        observeWhileStarted(renderFlow, ::render)
        observeWhileStarted(viewModel.moonlightPin, moonlightPinHost::render)
        observeWhileStarted(viewModel.events, ::onEvent)
    }

    private fun onEvent(event: SetupConnectionViewModel.Event) {
        when (event) {
            is SetupConnectionViewModel.Event.ShowPairing -> pairing.show(event.server)
            is SetupConnectionViewModel.Event.Connected -> {
                pairing.dismiss()
                nav.toSetupConfigure(slotId, event.hostId)
            }
            is SetupConnectionViewModel.Event.Error ->
                onConnectionError(connectionErrorWords(event.error, ContextStringLookup(this)).body, isMoonlight = false)
            is SetupConnectionViewModel.Event.MoonlightFailure ->
                onConnectionError(moonlightErrorText(event.error, ContextStringLookup(this)), isMoonlight = true)
        }
    }

    private fun render(input: ConnectionRenderState) {
        val binding = views ?: return
        val state = input.state
        val onSatellite = state.step == SetupConnectionViewModel.Step.SATELLITE
        val onMoonlight = state.step == SetupConnectionViewModel.Step.MOONLIGHT
        syncForegroundSetupState(destinationActive = onSatellite || onMoonlight)
        val scanning = input.fgActive || if (onMoonlight) state.moonlightScanning else state.scanning
        binding.loader.visibility = if ((onSatellite || onMoonlight) && scanning) View.VISIBLE else View.INVISIBLE
        binding.groupPath.visibility = visibleIf(!onSatellite && !onMoonlight)
        binding.groupSatellite.visibility = visibleIf(onSatellite)
        binding.groupMoonlight.visibility = visibleIf(onMoonlight)
        binding.btnCustomConnection.visibility = View.VISIBLE
        binding.btnRescan.visibility = visibleIf(onSatellite || onMoonlight)
        binding.tvTitle.setText(
            when {
                onSatellite -> R.string.setup_conn_satellite_pick_title
                onMoonlight -> R.string.ml_dest_section
                else -> R.string.setup_conn_path_title
            },
        )
        if (onSatellite) renderHosts(binding, state, scanning)
        if (onMoonlight) renderMoonlightHosts(binding, state, scanning)
    }

    private fun renderMoonlightHosts(
        binding: ActivitySetupConnectionBinding,
        state: SetupConnectionViewModel.State,
        scanning: Boolean,
    ) {
        binding.tvMoonlightEyebrow.setText(
            if (state.moonlightHosts.isEmpty()) R.string.connections_looking_for_network else R.string.setup_conn_scanning_eyebrow,
        )
        binding.tvMoonlightEyebrow.visibility = visibleIf(scanning || state.moonlightHosts.isNotEmpty())
        binding.groupNoMoonlight.visibility = visibleIf(state.moonlightHosts.isEmpty())
        moonlightHostRows.value =
            state.moonlightHosts
                .map { host ->
                    SetupListCardUi(
                        id = host.id,
                        iconRes = R.drawable.ic_pc_monitor,
                        title = host.name.ifBlank { getString(R.string.setup_conn_host_unnamed) },
                        subtitle = getString(host.trust.chipTextRes()),
                    )
                }.toDishList()
    }

    private fun renderHosts(
        binding: ActivitySetupConnectionBinding,
        state: SetupConnectionViewModel.State,
        scanning: Boolean,
    ) {
        binding.tvScanEyebrow.setText(
            if (state.hosts.isEmpty()) R.string.connections_looking_for_network else R.string.setup_conn_scanning_eyebrow,
        )
        binding.tvScanEyebrow.visibility = visibleIf(scanning || state.hosts.isNotEmpty())
        binding.groupGetSatellite.visibility = visibleIf(state.hosts.isEmpty())
        satelliteHostRows.value =
            state.hosts
                .map { host ->
                    SetupListCardUi(
                        id = host.id,
                        iconRes = R.drawable.ic_satellite,
                        title = host.name.ifBlank { getString(R.string.setup_conn_host_unnamed) },
                        subtitle = getString(hostStatusRes(host.link)),
                        badge = compatPillParts(host.compat)?.first?.let(::getString),
                        badgeTone = DishTone.WARNING,
                    )
                }.toDishList()
    }

    private fun onConnectionError(
        message: String,
        isMoonlight: Boolean,
    ) {
        if (!isMoonlight && pairing.showError(message)) return
        setupErrorDialog?.dismiss()
        val retry = if (isMoonlight) ::retryMoonlightDiscovery else ::retrySatelliteDiscovery
        setupErrorDialog = showSetupError(this, nav, onboarding, message, retry)
    }

    private fun retrySatelliteDiscovery() = withLocalNetwork(viewModel::startDiscovery)

    private fun retryMoonlightDiscovery() = withLocalNetwork(viewModel::startMoonlightDiscovery)

    private fun withLocalNetwork(action: () -> Unit) {
        if (isGranted(this)) {
            action()
            return
        }
        onLocalNetworkGranted = action
        localNetworkPermissionLauncher.launch(PERMISSION)
    }

    private fun handleBack() {
        if (!viewModel.back()) finish()
    }

    private companion object {
        const val KEY_CUSTOM_CONNECTION_KIND = "setup_custom_connection_kind"
    }
}

private fun bindChoice(
    row: SetupChoiceRowBinding,
    @DrawableRes icon: Int,
    @StringRes title: Int,
    @StringRes body: Int,
    tier: LinkTier,
    onClick: () -> Unit,
) {
    row.choiceIcon.setImageResource(icon)
    row.choiceTitle.setText(title)
    row.choiceBody.setText(body)
    row.choiceBadge.visibility = View.VISIBLE
    row.choiceBadge.paintTierBadge(tier)
    row.choiceCard.setOnClickListener { onClick() }
}

private fun visibleIf(condition: Boolean): Int = if (condition) View.VISIBLE else View.GONE
