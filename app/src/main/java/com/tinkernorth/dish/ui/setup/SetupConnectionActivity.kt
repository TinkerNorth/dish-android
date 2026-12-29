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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ForegroundDiscoveryCoordinator
import com.tinkernorth.dish.composer.LinkTier
import com.tinkernorth.dish.composer.linkTierFor
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.databinding.ActivitySetupConnectionBinding
import com.tinkernorth.dish.databinding.SetupChoiceRowBinding
import com.tinkernorth.dish.databinding.SetupHostRowBinding
import com.tinkernorth.dish.source.connection.ManualSatelliteConnectResult
import com.tinkernorth.dish.source.connection.generatePin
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
import com.tinkernorth.dish.ui.connections.MoonlightPinDialogHost
import com.tinkernorth.dish.ui.connections.PairPinDialog
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.connections.pairSubtitleRes
import com.tinkernorth.dish.ui.kit.DishSuspendCallback
import com.tinkernorth.dish.ui.main.ContextStringLookup
import com.tinkernorth.dish.ui.main.bindCompat
import com.tinkernorth.dish.ui.main.chipTextRes
import com.tinkernorth.dish.ui.screens.AddByAddressModalSheet
import com.tinkernorth.dish.ui.screens.AddHostTargetKind
import com.tinkernorth.dish.ui.screens.CustomConnectionSubmitResult
import com.tinkernorth.dish.ui.screens.resolveDarkTheme
import com.tinkernorth.dish.ui.theme.DishTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import javax.inject.Inject

// Stage 3 destination. 3A picks the path (Satellite stays here, Bluetooth host
// branches off); 3B lists/scans/reconnects satellites; 3C reuses PairPinDialog
// for PIN entry + reverse approval. On a satellite reaching Connected/Unstable
// the flow hands off to the configure step with the host id as the connection id.
@AndroidEntryPoint
class SetupConnectionActivity : BaseGamepadHostActivity() {
    @Inject lateinit var onboarding: OnboardingPreferenceStore

    @Inject lateinit var foregroundDiscovery: ForegroundDiscoveryCoordinator

    @Inject lateinit var themePreferenceStore: ThemePreferenceStore

    private lateinit var binding: ActivitySetupConnectionBinding
    private val viewModel: SetupConnectionViewModel by viewModels()
    private val nav by lazy { DishNavigator(this) }

    private val customConnectionKind = MutableStateFlow<AddHostTargetKind?>(null)
    private var setupStarted = false
    private var lastSyncedStarted: Boolean? = null
    private var lastSyncedDestinationActive: Boolean? = null
    private var lastRenderedHosts: List<SetupConnectionViewModel.Host>? = null
    private var lastRenderedMoonlightHosts: List<SetupConnectionViewModel.MoonlightRow>? = null

    private data class ConnectionRenderState(
        val state: SetupConnectionViewModel.State,
        val fgActive: Boolean,
    )

    private val inputType: String by lazy {
        intent.getStringExtra(EXTRA_INPUT_TYPE) ?: INPUT_ONSCREEN
    }
    private val slotId: String by lazy { intent.getStringExtra(EXTRA_SLOT_ID).orEmpty() }

    // Reused PIN dialog state, mirroring ConnectionsActivity: the manager drives
    // setBusy/setAwaitingApproval/showError around the in-flight pair call, and
    // a host reaching Connected dismisses it via the Connected event.
    private val pairing = SetupPairing()
    private val moonlightPinHost by lazy { MoonlightPinDialogHost(this, viewModel::cancelMoonlightPairing) }
    private var localNetworkDeniedDialog: AlertDialog? = null
    private var setupErrorDialog: AlertDialog? = null

    private var onLocalNetworkGranted: (() -> Unit)? = null

    private val localNetworkPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission(), ::onLocalNetworkPermission)

    // A refusal keeps the action the user was after and still lets them bypass LAN scan via
    // Open Settings or Custom connection.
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
                .setPositiveButton(positiveRes) { _, _ ->
                    onLocalNetworkDeniedPositive(permanentlyDenied, pendingResume)
                }.setNeutralButton(R.string.dish_custom_connection) { _, _ ->
                    openCustomConnectionSheet()
                }.setNegativeButton(R.string.dish_cancel, null)
                .setOnDismissListener { localNetworkDeniedDialog = null }
                .show()
    }

    private fun onLocalNetworkDeniedPositive(
        permanentlyDenied: Boolean,
        pendingResume: (() -> Unit)?,
    ) {
        if (permanentlyDenied) {
            openAppDetailsSettings()
        } else {
            withLocalNetwork(pendingResume ?: ::rescanIfNotActive)
        }
    }

    private fun openAppDetailsSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    private fun rescanIfNotActive() {
        if (!foregroundDiscovery.foregroundDiscoveryActive.value) viewModel.rescanAll()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.getString(KEY_CUSTOM_CONNECTION_KIND)?.let { name ->
            customConnectionKind.value = AddHostTargetKind.entries.firstOrNull { it.name == name }
        }
        binding = setScaffoldContent(ActivitySetupConnectionBinding::inflate)
        setupDishToolbar(binding.toolbar)
        wireSetupSkip(binding.toolbar, onboarding, nav)
        binding.toolbar.setNavigationOnClickListener { handleBack() }
        binding.breadcrumb.applyStep(SETUP_STEP_DESTINATION)

        bindDestinationChoices()
        wireFooterButtons()
        installCustomConnectionSheet()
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

    // Ordered best link first, which is the same order the connections screen lists them in.
    private fun bindDestinationChoices() {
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

    private fun wireFooterButtons() {
        binding.btnBack.setOnClickListener { handleBack() }
        binding.btnRescan.setOnClickListener { handleRescanClick() }
        binding.btnGetSatellite.setOnClickListener { openGitHub() }
        binding.btnCustomConnection.setOnClickListener { openCustomConnectionSheet() }
    }

    private fun handleRescanClick() {
        if (isGranted(this)) {
            viewModel.rescanAll()
        } else {
            withLocalNetwork(::rescanIfNotActive)
        }
    }

    private fun installCustomConnectionSheet() {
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

    private fun syncForegroundSetupState(destinationActive: Boolean = isDestinationStepActive()) {
        if (lastSyncedStarted == setupStarted && lastSyncedDestinationActive == destinationActive) return
        lastSyncedStarted = setupStarted
        lastSyncedDestinationActive = destinationActive
        foregroundDiscovery.setSetupConnectionState(
            started = setupStarted,
            destinationActive = destinationActive,
        )
    }

    private fun isDestinationStepActive(): Boolean = viewModel.state.value.step != SetupConnectionViewModel.Step.PATH

    override fun onDestroy() {
        pairing.close()
        moonlightPinHost.dismiss()
        localNetworkDeniedDialog?.dismiss()
        localNetworkDeniedDialog = null
        setupErrorDialog?.dismiss()
        setupErrorDialog = null
        super.onDestroy()
    }

    private fun observe() {
        val renderFlow =
            combine(
                viewModel.state,
                foregroundDiscovery.foregroundDiscoveryActive,
                ::ConnectionRenderState,
            ).distinctUntilChanged()
        observeWhileStarted(renderFlow, ::render)
        observeWhileStarted(viewModel.moonlightPin, moonlightPinHost::render)
        observeWhileStarted(viewModel.events, ::onEvent)
    }

    private fun onEvent(event: SetupConnectionViewModel.Event) {
        when (event) {
            is SetupConnectionViewModel.Event.ShowPairing -> pairing.show(event.server)
            is SetupConnectionViewModel.Event.Connected -> onConnected(event.hostId)
            is SetupConnectionViewModel.Event.Error ->
                onConnectionError(connectionErrorWords(event.error, ContextStringLookup(this)).body, isMoonlight = false)
            is SetupConnectionViewModel.Event.MoonlightFailure ->
                onConnectionError(moonlightErrorText(event.error, ContextStringLookup(this)), isMoonlight = true)
        }
    }

    private fun render(input: ConnectionRenderState) {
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
        if (onSatellite) renderHosts(state, scanning)
        if (onMoonlight) renderMoonlightHosts(state, scanning)
    }

    // The row says which of the three trust words applies and never a live link: a
    // Moonlight host has no way to tell us it is up, and the binding is what starts a session.
    private fun renderMoonlightHosts(
        state: SetupConnectionViewModel.State,
        scanning: Boolean,
    ) {
        binding.tvMoonlightEyebrow.setText(
            if (state.moonlightHosts.isEmpty()) R.string.connections_looking_for_network else R.string.setup_conn_scanning_eyebrow,
        )
        binding.tvMoonlightEyebrow.visibility = visibleIf(scanning || state.moonlightHosts.isNotEmpty())
        binding.groupNoMoonlight.visibility = visibleIf(state.moonlightHosts.isEmpty())
        if (state.moonlightHosts == lastRenderedMoonlightHosts) return
        lastRenderedMoonlightHosts = state.moonlightHosts

        val list = binding.moonlightList
        list.removeAllViews()
        state.moonlightHosts.forEach { host ->
            val row = SetupHostRowBinding.inflate(layoutInflater, list, false)
            row.hostName.text = host.name.ifBlank { getString(R.string.setup_conn_host_unnamed) }
            row.hostStatus.setText(host.trust.chipTextRes())
            row.hostCard.setOnClickListener { viewModel.onMoonlightHostTapped(host.id) }
            list.addView(row.root)
        }
    }

    private fun renderHosts(
        state: SetupConnectionViewModel.State,
        scanning: Boolean,
    ) {
        binding.tvScanEyebrow.setText(
            if (state.hosts.isEmpty()) R.string.connections_looking_for_network else R.string.setup_conn_scanning_eyebrow,
        )
        binding.tvScanEyebrow.visibility = visibleIf(scanning || state.hosts.isNotEmpty())
        binding.groupGetSatellite.visibility = visibleIf(state.hosts.isEmpty())
        if (state.hosts == lastRenderedHosts) return
        lastRenderedHosts = state.hosts

        val list = binding.hostList
        list.removeAllViews()
        state.hosts.forEach { host ->
            val row = SetupHostRowBinding.inflate(layoutInflater, list, false)
            row.hostName.text = host.name.ifBlank { getString(R.string.setup_conn_host_unnamed) }
            row.hostStatus.setText(hostStatusRes(host.link))
            row.hostUpdatePill.bindCompat(host.compat)
            row.hostCard.setOnClickListener { viewModel.onHostTapped(host.id) }
            list.addView(row.root)
        }
    }

    private fun onConnected(hostId: String) {
        pairing.dismiss()
        nav.toSetupConfigure(slotId, hostId)
    }

    // 3C: reuse the connections-screen PIN dialog verbatim. Path A is type the
    // satellite's PIN; Path B shows this dish's PIN for the operator to accept,
    // sent immediately on open so no extra tap is needed.
    // The PIN exchange: one dialog at a time and the server it belongs to, kept together so the
    // Activity does not carry either. Path A is typing the satellite's PIN; path B shows this
    // dish's PIN for the operator to accept.
    private inner class SetupPairing {
        private var dialog: PairPinDialog? = null
        private var server: DiscoveredServer? = null
        private var activeClientPin: String? = null

        fun show(target: DiscoveredServer) {
            dialog?.dismiss()
            server = target
            val clientPin = generatePin()
            activeClientPin = clientPin
            val built = build(target, clientPin)
            dialog = built
            built.show()
            built.setAwaitingApproval(true)
            viewModel.requestApproval(target, clientPin)
        }

        fun dismiss() {
            dialog?.dismiss()
        }

        fun close() {
            val target = server
            dialog?.setOnDismissListener(null)
            dialog?.dismiss()
            dialog = null
            server = null
            activeClientPin = null
            target?.let(viewModel::cancelPairing)
        }

        /** Answers whether a pairing was in flight to take the error, keeping the typed PIN. */
        fun showError(message: String): Boolean {
            val live = dialog ?: return false
            if (server == null) return false
            live.setBusy(false)
            live.setAwaitingApproval(false)
            live.showError(message)
            return true
        }

        private fun build(
            target: DiscoveredServer,
            clientPin: String,
        ): PairPinDialog =
            PairPinDialog(
                this@SetupConnectionActivity,
                clientPin = clientPin,
                onRequestApproval = ::requestApprovalAgain,
                onCancel = ::cancelActivePairing,
            ) { pin -> submitServerPin(target, pin) }
                .apply {
                    dishTitle = getString(R.string.pair_dialog_title)
                    dishSubtitle = subtitleFor(target)
                    setOnDismissListener { forget(this) }
                }

        private fun cancelActivePairing() {
            val current = dialog ?: return
            forget(current)
        }

        private fun requestApprovalAgain() {
            val target = server ?: return
            val clientPin = activeClientPin ?: return
            dialog?.setAwaitingApproval(true)
            dialog?.showError(null)
            viewModel.requestApproval(target, clientPin)
        }

        private fun submitServerPin(
            target: DiscoveredServer,
            pin: String,
        ) {
            dialog?.setBusy(true)
            dialog?.showError(null)
            viewModel.pairWithPin(target, pin)
        }

        private fun subtitleFor(target: DiscoveredServer): String = getString(pairSubtitleRes(target.name), target.name)

        // Only the dialog still on screen may clear the fields; a late dismiss from a replaced one
        // must not wipe the new attempt.
        private fun forget(dismissed: PairPinDialog) {
            if (dialog !== dismissed) return
            val target = server
            dialog = null
            server = null
            activeClientPin = null
            target?.let(viewModel::cancelPairing)
        }
    }

    // A failure while a pair dialog is open keeps the typed PIN and routes the
    // message through the dialog; otherwise surface the generic error sheet.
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

    private fun openGitHub() {
        openExternalUrl(getString(R.string.url_github))
    }

    // Request before scanning: a pre-grant blocked scan would shadow the real one via the single-flight guard.
    private fun withLocalNetwork(action: () -> Unit) {
        if (isGranted(this)) {
            action()
            return
        }
        onLocalNetworkGranted = action
        localNetworkPermissionLauncher.launch(PERMISSION)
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

    private fun handleBack() {
        if (!viewModel.back()) finish()
    }

    private fun visibleIf(condition: Boolean): Int = if (condition) View.VISIBLE else View.GONE

    private companion object {
        const val KEY_CUSTOM_CONNECTION_KIND = "setup_custom_connection_kind"
    }
}

@Composable
private fun SetupCustomConnectionSheetHost(
    customConnectionKind: StateFlow<AddHostTargetKind?>,
    themePreferenceStore: ThemePreferenceStore,
    onSubmitSatellite: DishSuspendCallback<ParsedSatelliteAddress, CustomConnectionSubmitResult>,
    onSubmitMoonlight: DishSuspendCallback<ParsedHostPort, CustomConnectionSubmitResult>,
    onDismiss: () -> Unit,
) {
    val kind by customConnectionKind.collectAsStateWithLifecycle()
    val themeMode by themePreferenceStore.state.collectAsStateWithLifecycle()
    val sheetKind = kind ?: return
    DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
        AddByAddressModalSheet(
            initialKind = sheetKind,
            onSubmitSatellite = onSubmitSatellite,
            onSubmitMoonlight = onSubmitMoonlight,
            onDismiss = onDismiss,
        )
    }
}
