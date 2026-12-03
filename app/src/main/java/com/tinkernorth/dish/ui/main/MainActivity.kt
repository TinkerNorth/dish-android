// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ConcatAdapter
import com.google.androidgamesdk.GameActivity
import com.tinkernorth.dish.DishApplication
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.AwayMeter
import com.tinkernorth.dish.composer.AwayNumbers
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.MicIndicatorCoordinator
import com.tinkernorth.dish.composer.PhysicalReachabilityComposer
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.core.model.DishNotification
import com.tinkernorth.dish.databinding.ActivityMainBinding
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.overlay.GamepadActivityHost
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.inputrate.FrameworkInputTimingStore
import com.tinkernorth.dish.source.lowpower.LowPowerSignal
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.store.OnboardingPreferenceStore
import com.tinkernorth.dish.source.system.BackgroundPlayLedger
import com.tinkernorth.dish.source.system.PERMISSION
import com.tinkernorth.dish.source.system.StoppedInBackground
import com.tinkernorth.dish.source.system.isGranted
import com.tinkernorth.dish.source.update.UpdateNotices
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.DishSpinnerDrawable
import com.tinkernorth.dish.ui.common.NotificationsOffers
import com.tinkernorth.dish.ui.common.StreamTileController
import com.tinkernorth.dish.ui.common.StreamTiles
import com.tinkernorth.dish.ui.common.applyDishActivityTransitions
import com.tinkernorth.dish.ui.common.applyDishSystemBars
import com.tinkernorth.dish.ui.common.attachGamepadHost
import com.tinkernorth.dish.ui.common.connectionErrorWords
import com.tinkernorth.dish.ui.common.dropReplayedFloatRequest
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.openExternalLink
import com.tinkernorth.dish.ui.common.takeFloatRequest
import com.tinkernorth.dish.ui.donate.attachDonatePill
import com.tinkernorth.dish.ui.donate.wireDonateButton
import com.tinkernorth.dish.ui.update.attachUpdatePill
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity :
    GameActivity(),
    SlotActionListener {
    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()
    private lateinit var controllerAdapter: ControllerAdapter

    @Inject lateinit var satellite: SatelliteConnectionManager

    @Inject lateinit var hub: ConnectionCoordinator

    @Inject lateinit var gamepadRegistry: PhysicalGamepadRegistry

    @Inject lateinit var usbGamepadManager: UsbGamepadManager

    @Inject lateinit var notifications: DishNotifications

    @Inject lateinit var lowPowerSignal: LowPowerSignal

    @Inject lateinit var micIndicator: MicIndicatorCoordinator

    @Inject lateinit var inputTiming: FrameworkInputTimingStore

    @Inject lateinit var reachability: PhysicalReachabilityComposer

    @Inject lateinit var capabilityComposer: CapabilityComposer

    @Inject lateinit var play: PlayComposer

    @Inject lateinit var streamTiles: StreamTiles

    @Inject lateinit var notificationsOffers: NotificationsOffers

    @Inject lateinit var backgroundPlayLedger: BackgroundPlayLedger

    @Inject lateinit var awayMeter: AwayMeter

    @Inject lateinit var onboarding: OnboardingPreferenceStore

    @Inject lateinit var updateNotices: UpdateNotices

    private lateinit var gamepadHost: GamepadActivityHost

    private lateinit var streamTile: StreamTileController

    private val nav by lazy { DishNavigator(this) }

    private val connectionsSpinner by lazy {
        DishSpinnerDrawable(this, resources.getDimensionPixelSize(R.dimen.icon_battery))
    }

    private var localNetworkRequested = false

    private val localNetworkPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission(), ::onLocalNetworkPermission)

    // A grant lets the remembered satellites reconnect; a refusal is said once, with the way
    // to the connections screen.
    private fun onLocalNetworkPermission(granted: Boolean) {
        if (granted) {
            hub.autoReconnectAll()
            return
        }
        notifications.warn(
            glyph = R.drawable.ic_satellite_off,
            title = getString(R.string.notif_local_network_title),
            body = getString(R.string.notif_local_network_body),
            action =
                DishNotification.Action(
                    label = getString(R.string.action_open),
                ) { nav.toConnections() },
            key = "local-network-permission",
        )
    }

    // Held by installSplashScreen()'s keep-on-screen gate; cleared either by the first
    // MainUiState render or the SPLASH_HOLD_MAX_MS fallback so a stalled ViewModel can't pin
    // the splash forever.
    @Volatile
    private var splashHoldUntilFirstRender = true

    override fun onCreate(savedInstanceState: Bundle?) {
        // Must run before super.onCreate so core-splashscreen can flip the
        // activity theme from Theme.App.Starting (declared in the manifest)
        // back to Theme.Dish (postSplashScreenTheme) before any content view
        // inflates against the wrong attrs. Same call also wires the system
        // splash window so the launcher icon stays on screen until the
        // keep-on-screen condition below releases it.
        val splash = installSplashScreen()
        splash.setKeepOnScreenCondition { splashHoldUntilFirstRender }
        super.onCreate(savedInstanceState)
        dropReplayedFloatRequest(intent, isRecreated = savedInstanceState != null)
        if (redirectedAwayFromTheDashboard()) return
        installDashboard()
    }

    // Either redirect releases the splash hold at once: this activity is finishing and the
    // screen it hands off to needs to draw itself.
    private fun redirectedAwayFromTheDashboard(): Boolean {
        val redirect =
            dashboardRedirect(
                nativeLoadFailed = DishApplication.nativeLoadFailed,
                welcomeCompleted = onboarding.state.value.welcomeCompleted,
            ) ?: return false
        splashHoldUntilFirstRender = false
        when (redirect) {
            DashboardRedirect.NATIVE_UNAVAILABLE -> nav.toNativeUnavailable()
            DashboardRedirect.SETUP -> nav.toSetupInput()
        }
        finish()
        return true
    }

    private fun installDashboard() {
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyPaneLayout(resources.configuration)
        gamepadHost = attachHost()
        streamTile = streamTiles.attach(this, binding.root)
        notificationsOffers.attach(this)
        applyDishSystemBars(binding.root)
        applyDishActivityTransitions()
        attachDonatePill()
        wireDonateButton()
        attachUpdatePill(updateNotices) { openExternalLink(it, notifications) }
        controllerAdapter = ControllerAdapter(this)
        setupUI()
        observeViewModel()
        // Fallback splash release: the happy path is updateUI()'s first emission.
        binding.root.postDelayed({ splashHoldUntilFirstRender = false }, SPLASH_HOLD_MAX_MS)
    }

    private fun attachHost() =
        attachGamepadHost(
            binding.root,
            play,
            gamepadRegistry,
            notifications,
            lowPowerSignal,
            micIndicator,
            inputTiming,
            reachability,
            capabilityComposer,
        )

    override fun onStop() {
        super.onStop()
        gamepadHost.cancelDimOnStop()
    }

    override fun onResume() {
        super.onResume()
        if (!DishApplication.nativeLoadFailed) {
            usbGamepadManager.reconcileForeground()
            ensureLocalNetworkForReconnect()
        }
        floatIfAsked()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    // The streaming notification's tile button opens this screen with the ask on its intent.
    private fun floatIfAsked() {
        if (!::streamTile.isInitialized || !takeFloatRequest(intent)) return
        streamTile.floatOnceDrawn()
    }

    // The reconnect observer runs off an Activity and can't prompt; ask here or Android 17 fails it silently.
    private fun ensureLocalNetworkForReconnect() {
        if (localNetworkRequested || isGranted(this)) return
        if (satellite.remembered().isEmpty()) return
        localNetworkRequested = true
        localNetworkPermissionLauncher.launch(PERMISSION)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::binding.isInitialized) applyPaneLayout(newConfig)
    }

    private fun applyPaneLayout(config: Configuration) {
        val panes = binding.llPanes ?: return
        val infoPane = binding.llInfoPane ?: return
        val controllersPane = binding.llControllersPane ?: return
        val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
        panes.orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        movePaneToFront(panes, controllersPane, landscape)
        weightPanes(infoPane, controllersPane, landscape)
    }

    // Controllers lead in landscape and follow in portrait, so the pane is re-parented rather
    // than laid out twice.
    private fun movePaneToFront(
        panes: LinearLayout,
        controllersPane: View,
        landscape: Boolean,
    ) {
        val controllersIndex = if (landscape) 0 else 1
        if (panes.indexOfChild(controllersPane) == controllersIndex) return
        panes.removeView(controllersPane)
        panes.addView(controllersPane, controllersIndex)
    }

    // Landscape splits the width 2:3; portrait gives the info pane its content height and lets
    // the controllers take the rest.
    private fun weightPanes(
        infoPane: View,
        controllersPane: View,
        landscape: Boolean,
    ) {
        infoPane.updateLayoutParams<LinearLayout.LayoutParams> {
            width = if (landscape) 0 else LinearLayout.LayoutParams.MATCH_PARENT
            height = LinearLayout.LayoutParams.WRAP_CONTENT
            weight = if (landscape) 2f else 0f
        }
        controllersPane.updateLayoutParams<LinearLayout.LayoutParams> {
            width = if (landscape) 0 else LinearLayout.LayoutParams.MATCH_PARENT
            height = if (landscape) LinearLayout.LayoutParams.MATCH_PARENT else 0
            weight = if (landscape) 3f else 1f
        }
    }

    private fun setupUI() {
        binding.sectionConnections.labelSection.setText(R.string.section_connections)
        binding.sectionControllers.labelSection.setText(R.string.section_controllers)
        binding.ivConnectionsLoading.setImageDrawable(connectionsSpinner)
        // The "Add a controller" invite rides after the controller list as a permanent
        // last row, so the route into setup never disappears.
        binding.rvControllers.adapter =
            ConcatAdapter(controllerAdapter, AddControllerAdapter { nav.toSetupInput() })
        binding.rvControllers.setHasFixedSize(true)
        (binding.rvControllers.itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)
            ?.supportsChangeAnimations = false
        binding.btnManageConnections.setOnClickListener { nav.toConnections() }
        binding.btnSettings.setOnClickListener { nav.toSettings() }
    }

    private fun observeViewModel() {
        observeWhileStarted(viewModel.uiState) { updateUI(it) }
        observeWhileStarted(backgroundPlayLedger.state) { tellOfAStopInTheBackground(it) }
        observeWhileStarted(awayMeter.state) { tellOfTheTimeAway(it) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.events.collect { handleEvent(it) } }
        }
    }

    // A process that died while Dish was streaming in the background is told once, on the next
    // screen a person sees, with the way to the settings that usually decide it.
    private fun tellOfAStopInTheBackground(stopped: StoppedInBackground?) {
        if (stopped == null) return
        notifications.warn(
            glyph = R.drawable.ic_satellite_off,
            title = getString(R.string.stopped_in_background_title),
            body = getString(stoppedInBackgroundBodyFor(stopped)),
            action = appSettingsAction().takeIf { offersAppSettingsFor(stopped) },
            key = "stopped-in-background",
        )
        backgroundPlayLedger.acknowledge()
    }

    // What Dish counted while it streamed off screen, told once when a person is back.
    private fun tellOfTheTimeAway(numbers: AwayNumbers?) {
        if (numbers == null) return
        notifications.info(
            glyph = R.drawable.ic_satellite_connected,
            title = resources.getQuantityString(R.plurals.away_title, numbers.minutes, numbers.minutes),
            body = awayLinesFor(numbers).joinToString(separator = "\n", transform = ::awayLineText).ifEmpty { null },
            key = "away-numbers",
            durationMs = DishNotification.DURATION_LONG,
        )
        awayMeter.acknowledge()
    }

    private fun awayLineText(line: AwayLine): String =
        when (line) {
            is AwayLine.Checks -> getString(R.string.away_checks, line.answered, line.sent)
            is AwayLine.Drops -> resources.getQuantityString(R.plurals.away_drops, line.count, line.count)
        }

    private fun appSettingsAction(): DishNotification.Action =
        DishNotification.Action(getString(R.string.stopped_in_background_action), ::openDishInSystemSettings)

    private fun openDishInSystemSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    private fun updateUI(s: MainUiState) {
        // First emission has been rendered: release the splash hold so the system splash exits
        // and MainActivity becomes interactive. Idempotent, since the postDelayed safety net may
        // also flip it.
        splashHoldUntilFirstRender = false
        renderConnectionsSummary(s)
        submitSlots(s)
    }

    private fun renderConnectionsSummary(s: MainUiState) {
        val checking = s.anyConnecting
        binding.ivConnectionsLoading.isVisible = checking
        if (checking) connectionsSpinner.start() else connectionsSpinner.stop()
        binding.tvConnectionsSummary.text = connectionsSummaryText(s)
    }

    private fun connectionsSummaryText(s: MainUiState): String =
        when (val summary = connectionsSummary(s.connections)) {
            ConnectionsSummary.TapToManage -> getString(R.string.status_tap_manage)
            is ConnectionsSummary.Remembered ->
                resources.getQuantityString(R.plurals.status_remembered, summary.totalCount, summary.totalCount)
            is ConnectionsSummary.ConnectedOf ->
                resources.getQuantityString(
                    R.plurals.status_connected_of,
                    summary.totalCount,
                    summary.liveCount,
                    summary.totalCount,
                )
        }

    private fun submitSlots(s: MainUiState) {
        controllerAdapter.submitSlots(
            s.slots,
            s.connections,
            s.motionCapabilities,
            s.pointerBySlot,
            s.pathCards,
            s.inputRates,
            s.screenPeakHz,
            s.hostCompat,
        )
    }

    private fun handleEvent(event: MainEvent) {
        when (event) {
            is MainEvent.ShowConnectionError ->
                notifications.warn(
                    title = connectionErrorWords(event.error, ContextStringLookup(this)).body,
                    glyph = R.drawable.ic_satellite_off,
                )
            is MainEvent.ShowPairingDialog ->
                notifications.warn(
                    glyph = R.drawable.ic_satellite_off,
                    title = getString(R.string.notif_pairing_needed_title),
                    body = getString(R.string.notif_pairing_needed_body, event.connectionId),
                    action =
                        DishNotification.Action(
                            label = getString(R.string.action_open),
                        ) { openConnectionsForPairing(event.connectionId) },
                    // Same-key replacement so repeat pair-required events for the same id don't stack.
                    key = "pair-required:${event.connectionId}",
                )
            MainEvent.ShowSteamBlePermissionNeeded -> showSteamBlePermissionNeeded()
        }
    }

    // The grant itself is the connections screen's, where the Bluetooth permission banner asks.
    private fun showSteamBlePermissionNeeded() {
        notifications.warn(
            glyph = R.drawable.ic_gamepad,
            title = getString(R.string.notif_steam_ble_permission_title),
            body = getString(R.string.notif_steam_ble_permission_body),
            action =
                DishNotification.Action(
                    label = getString(R.string.action_open),
                ) { nav.toConnections() },
            key = "steam-ble-permission",
        )
    }

    private fun openConnectionsForPairing(connectionId: String) {
        nav.toConnectionsForPairing(connectionId)
    }

    override fun onConfigure(slotId: String) {
        nav.toConfigureBindings(slotId)
    }

    override fun onManageDestinations() {
        nav.toConnections()
    }

    override fun onReconnect(slotId: String) {
        viewModel.reconnectHostOf(slotId)
    }

    override fun onUnbind(slotId: String) {
        viewModel.unbindSlot(slotId)
    }

    override fun onOpenTouchpad(slotId: String) {
        val state = viewModel.uiState.value
        val slot = state.slots.firstOrNull { it.id == slotId } ?: return
        val cid = slot.boundConnectionId ?: return
        if (state.pointerBySlot[slotId]?.touchpadOpenable != true) return
        nav.toTouchpad(connectionId = cid, slotId = slotId)
    }

    override fun onOpenMouse(slotId: String) {
        val state = viewModel.uiState.value
        val slot = state.slots.firstOrNull { it.id == slotId } ?: return
        val cid = slot.boundConnectionId ?: return
        if (state.pointerBySlot[slotId]?.mouseOpenable != true) return
        nav.toMouse(connectionId = cid, slotId = slotId)
    }

    override fun onSwitchToDirect(slotId: String) {
        viewModel.setInputPath(slotId, PathChoice.Direct)
    }

    override fun onSetupWired(slotId: String) {
        nav.toSetupUsb()
    }

    override fun onOpenGamepad(slotId: String) {
        val state = viewModel.uiState.value
        val slot = state.slots.firstOrNull { it.id == slotId } ?: return
        val cid =
            slot.boundConnectionId ?: run {
                notifications.info(
                    glyph = R.drawable.ic_gamepad,
                    title = getString(R.string.notif_bind_first_title),
                    key = "bind-first",
                )
                return
            }
        nav.toGamepad(connectionId = cid, skin = viewModel.gamepadSkinFor(slotId))
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = gamepadHost.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        gamepadHost.dispatchGenericMotionEvent(event) || super.dispatchGenericMotionEvent(event)

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean = gamepadHost.dispatchTouchEvent(ev) || super.dispatchTouchEvent(ev)

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        gamepadHost.onWindowFocusChanged(hasFocus)
    }

    private companion object {
        // Upper bound on how long the system splash is held past the
        // installSplashScreen() call, even if the first MainUiState never
        // arrives. Chosen for "feels like an intro, not a hang": long
        // enough that the splash is perceived on a healthy device, short
        // enough that a stalled cold boot doesn't trap the user.
        const val SPLASH_HOLD_MAX_MS = 1500L
    }
}
