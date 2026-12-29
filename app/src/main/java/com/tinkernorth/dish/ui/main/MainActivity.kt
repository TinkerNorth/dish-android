// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.Manifest
import android.content.Intent
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.app.ActivityCompat
import androidx.core.graphics.Insets
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.androidgamesdk.GameActivity
import com.tinkernorth.dish.DishApplication
import com.tinkernorth.dish.R
import com.tinkernorth.dish.bench.BenchFixtureSeeder
import com.tinkernorth.dish.composer.AwayMeter
import com.tinkernorth.dish.composer.AwayNumbers
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ForegroundDiscoveryCoordinator
import com.tinkernorth.dish.composer.MicIndicatorCoordinator
import com.tinkernorth.dish.composer.PhysicalReachabilityComposer
import com.tinkernorth.dish.composer.PlayAutoBindUndoToken
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.composer.PlayDomainEvent
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.composer.initialPlayLayerFor
import com.tinkernorth.dish.core.model.DishNotification
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.databinding.ActivityMainBinding
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.overlay.GamepadActivityHost
import com.tinkernorth.dish.repository.AppArtRepository
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.ConnectionEvent
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.connection.SatelliteScreenApi
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionEvent
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.connection.resolveServerById
import com.tinkernorth.dish.source.inputrate.FrameworkInputTimingStore
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ViewerDeviceSource
import com.tinkernorth.dish.source.store.DimTimeoutStore
import com.tinkernorth.dish.source.store.MoonlightHostFactsStore
import com.tinkernorth.dish.source.store.OnboardingPreferenceStore
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.source.store.StreamSettingsRepository
import com.tinkernorth.dish.source.system.BackgroundPlayLedger
import com.tinkernorth.dish.source.system.BluetoothPermissionStateObserver
import com.tinkernorth.dish.source.system.PERMISSION
import com.tinkernorth.dish.source.system.StoppedInBackground
import com.tinkernorth.dish.source.system.TvFormFactor
import com.tinkernorth.dish.source.system.requestPinPcShortcut
import com.tinkernorth.dish.source.update.UpdateNotices
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import com.tinkernorth.dish.ui.common.AppArtLoader
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.FoldAwareSession
import com.tinkernorth.dish.ui.common.LowPowerDims
import com.tinkernorth.dish.ui.common.NotificationsAsk
import com.tinkernorth.dish.ui.common.NotificationsAsks
import com.tinkernorth.dish.ui.common.NotificationsOffers
import com.tinkernorth.dish.ui.common.StreamTileController
import com.tinkernorth.dish.ui.common.StreamTiles
import com.tinkernorth.dish.ui.common.applyDishActivityTransitions
import com.tinkernorth.dish.ui.common.attachGamepadHost
import com.tinkernorth.dish.ui.common.connectionErrorWords
import com.tinkernorth.dish.ui.common.dropReplayedFloatRequest
import com.tinkernorth.dish.ui.common.enableDishEdgeToEdge
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.openExternalLink
import com.tinkernorth.dish.ui.common.shouldPreserveWindowFedPadsOnFocusLoss
import com.tinkernorth.dish.ui.common.takeFloatRequest
import com.tinkernorth.dish.ui.connections.BluetoothHostPairingFlow
import com.tinkernorth.dish.ui.connections.BluetoothHostPairingViewModel
import com.tinkernorth.dish.ui.connections.ConnectionsBlockerFeed
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.connections.postMoonlightEventNotification
import com.tinkernorth.dish.ui.kit.ShellModalRegistry
import com.tinkernorth.dish.ui.screens.ControllerDetailViewModel
import com.tinkernorth.dish.ui.screens.DishPlace
import com.tinkernorth.dish.ui.screens.DishSettingsViewModel
import com.tinkernorth.dish.ui.screens.MainShellActivityHooks
import com.tinkernorth.dish.ui.screens.MainShellChromeDeps
import com.tinkernorth.dish.ui.screens.MainShellComposeRoot
import com.tinkernorth.dish.ui.screens.MainShellComposeSources
import com.tinkernorth.dish.ui.screens.MainShellController
import com.tinkernorth.dish.ui.screens.MainShellDeps
import com.tinkernorth.dish.ui.screens.MainShellNavigationViewModel
import com.tinkernorth.dish.ui.screens.MainShellStreamDeps
import com.tinkernorth.dish.ui.screens.MainShellViewModels
import com.tinkernorth.dish.ui.screens.PlaySheetsViewModel
import com.tinkernorth.dish.ui.screens.ShellSessionAction
import com.tinkernorth.dish.ui.screens.UnboundUndoToken
import com.tinkernorth.dish.ui.screens.buildDishKeyboardShortcutGroups
import com.tinkernorth.dish.ui.screens.formatPlayNotice
import com.tinkernorth.dish.ui.screens.soundEndedStringRes
import com.tinkernorth.dish.ui.system.requestAddDishQuickSettingsTile
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity :
    GameActivity(),
    MainShellActivityHooks {
    private var dashboard: MainDashboardRuntime? = null
    private val viewModel: MainViewModel by viewModels()
    private val connectionsViewModel: ConnectionsViewModel by viewModels()
    private val btPairingViewModel: BluetoothHostPairingViewModel by viewModels()
    private val bindingViewModel: ConfigureBindingsViewModel by viewModels()
    private val detailViewModel: ControllerDetailViewModel by viewModels()
    private val settingsViewModel: DishSettingsViewModel by viewModels()
    private val shellNavViewModel: MainShellNavigationViewModel by viewModels()
    private val playSheetsViewModel: PlaySheetsViewModel by viewModels()

    private val shellViewModels by lazy {
        MainShellViewModels(
            main = viewModel,
            connections = connectionsViewModel,
            detail = detailViewModel,
            settings = settingsViewModel,
            binding = bindingViewModel,
            btPairing = btPairingViewModel,
        )
    }

    @Inject lateinit var satellite: SatelliteConnectionManager

    @Inject lateinit var moonlight: MoonlightConnectionManager

    @Inject lateinit var hub: ConnectionCoordinator

    @Inject lateinit var gamepadRegistry: PhysicalGamepadRegistry

    @Inject lateinit var usbGamepadManager: UsbGamepadManager

    @Inject lateinit var notifications: DishNotifications

    @Inject lateinit var lowPowerDims: LowPowerDims

    @Inject lateinit var dimTimeoutStore: DimTimeoutStore

    @Inject lateinit var micIndicator: MicIndicatorCoordinator

    @Inject lateinit var inputTiming: FrameworkInputTimingStore

    @Inject lateinit var reachability: PhysicalReachabilityComposer

    @Inject lateinit var capabilityComposer: CapabilityComposer

    @Inject lateinit var play: PlayComposer

    @Inject lateinit var streamTiles: StreamTiles

    @Inject lateinit var notificationsOffers: NotificationsOffers

    @Inject lateinit var notificationsAsks: NotificationsAsks

    @Inject lateinit var backgroundPlayLedger: BackgroundPlayLedger

    @Inject lateinit var awayMeter: AwayMeter

    @Inject lateinit var onboarding: OnboardingPreferenceStore

    @Inject lateinit var updateNotices: UpdateNotices

    @Inject lateinit var hostFeatures: SatelliteHostFeaturesStore

    @Inject lateinit var foregroundDiscovery: ForegroundDiscoveryCoordinator

    @Inject lateinit var blockerFeed: ConnectionsBlockerFeed

    @Inject lateinit var btRegistry: BluetoothGamepadRegistry

    @Inject lateinit var btPermissionState: BluetoothPermissionStateObserver

    @Inject lateinit var benchFixtureSeeder: BenchFixtureSeeder

    @Inject lateinit var screenController: ScreenController

    @Inject lateinit var tvFormFactor: TvFormFactor

    @Inject lateinit var streamSettingsRepository: StreamSettingsRepository

    @Inject lateinit var viewerDeviceSource: ViewerDeviceSource

    @Inject lateinit var appArtRepository: AppArtRepository

    @Inject lateinit var satelliteScreenApi: SatelliteScreenApi

    @Inject lateinit var moonlightHostFacts: MoonlightHostFactsStore

    private val nav by lazy { DishNavigator(this) }
    private val snackbarHostState = SnackbarHostState()
    private val shellModalRegistry = ShellModalRegistry()
    private var shellStarted = false
    private var benchFixtureApplied = false
    private var fullyDrawnReported = false
    private var firstDrawObserver: FirstDrawObserver? = null
    private val postFirstDrawRunnable = Runnable(::onPostFirstDraw)

    private val localNetworkPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission(), ::onLocalNetworkPermission)

    private val micPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { onMicPermissionResult() }

    private fun onMicPermissionResult() {
        detailViewModel.refreshMicPermission()
        bindingViewModel.refreshMicPermission()
    }

    @Volatile
    private var splashHoldUntilFirstRender = true
    private val splashHandler = Handler(Looper.getMainLooper())
    private val releaseSplashHold = Runnable { splashHoldUntilFirstRender = false }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        splash.setKeepOnScreenCondition { splashHoldUntilFirstRender }
        super.onCreate(savedInstanceState)
        dropReplayedFloatRequest(intent, isRecreated = savedInstanceState != null)
        benchFixtureApplied = benchFixtureSeeder.applyFromIntentIfPresent(intent)
        if (redirectedAwayFromTheDashboard()) return
        installDashboard(isRecreated = savedInstanceState != null)
    }

    private fun redirectedAwayFromTheDashboard(): Boolean {
        val redirect =
            dashboardRedirect(
                nativeLoadFailed = DishApplication.nativeLoadFailed,
                welcomeCompleted = onboarding.state.value.welcomeCompleted,
                isTelevision = tvFormFactor.isTelevision,
            ) ?: return false
        splashHoldUntilFirstRender = false
        when (redirect) {
            DashboardRedirect.NATIVE_UNAVAILABLE -> nav.toNativeUnavailable()
            DashboardRedirect.SETUP -> nav.toSetupInput()
        }
        finish()
        return true
    }

    private fun installDashboard(isRecreated: Boolean) {
        val foldAwareSession = FoldAwareSession(this, this)
        val notificationsAsk = notificationsAsks.register(this)
        val btPairingFlow =
            BluetoothHostPairingFlow(
                activity = this,
                btPermissionState = btPermissionState,
                onPermissionUpdated = btPairingViewModel::onPermissionResult,
                onDiscoverableUpdated = btPairingViewModel::onDiscoverableResult,
            )
        val binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Override GameActivity.onSetUpWindow()'s 16-bit RGB_565 default with 32-bit opaque RGBX_8888
        // (full 8-bit RGB fidelity while letting SurfaceFlinger skip wallpaper alpha-blending).
        window.setFormat(PixelFormat.RGBX_8888)
        val gamepadHost =
            attachHost(binding.root).also { host ->
                host.suppressStreamingPill()
                host.setSustainedPerformance(false)
            }
        val streamTile = streamTiles.attach(this, binding.root)
        notificationsOffers.attach(this)
        enableDishEdgeToEdge()
        ViewCompat.setOnApplyWindowInsetsListener(binding.lowPowerChipContainer, ::padMainCountdownOverlay)
        applyDishActivityTransitions()
        val shellController = createMainShellController()
        val runtime =
            MainDashboardRuntime(
                binding = binding,
                gamepadHost = gamepadHost,
                streamTile = streamTile,
                notificationsAsk = notificationsAsk,
                shellController = shellController,
                btPairingFlow = btPairingFlow,
                foldAwareSession = foldAwareSession,
            )
        dashboard = runtime
        installComposeShell(runtime)
        observeActivityStreams(runtime)
        takeDishDeepLink(intent = intent, isRecreated = isRecreated)?.let(shellController::queuePendingDeepLink)
        splashHandler.postDelayed(releaseSplashHold, SPLASH_HOLD_MAX_MS)
    }

    private fun createMainShellController(): MainShellController =
        MainShellController(
            deps =
                MainShellDeps(
                    context = this,
                    viewModels = shellViewModels,
                    satellite = satellite,
                    moonlight = moonlight,
                    btRegistry = btRegistry,
                    hub = hub,
                    notifications = notifications,
                    nav = nav,
                    localNetworkNeedsPermission = foregroundDiscovery.localNetworkNeedsPermission,
                ),
            navViewModel = shellNavViewModel,
            hooks = this,
            playSheets = playSheetsViewModel,
            screenController = screenController,
            streamSettings = streamSettingsRepository,
            viewerDeviceSource = viewerDeviceSource,
        )

    private fun installComposeShell(runtime: MainDashboardRuntime) {
        val sources =
            MainShellComposeSources(
                viewModels = shellViewModels,
                controller = runtime.shellController,
                play = play,
                micIndicator = micIndicator,
                foregroundDiscovery = foregroundDiscovery,
                blockerFeed = blockerFeed,
                hostFeatures = hostFeatures,
                updateNotices = updateNotices,
                chrome =
                    MainShellChromeDeps(
                        snackbarHostState = snackbarHostState,
                        gamepadHost = runtime.gamepadHost,
                        modalRegistry = shellModalRegistry,
                    ),
            )
        val streamDeps =
            MainShellStreamDeps(
                streamSettings = streamSettingsRepository,
                viewerDeviceSource = viewerDeviceSource,
                appArtLoader = AppArtLoader(appArtRepository),
                satelliteScreenApi = satelliteScreenApi,
                moonlightHostFacts = moonlightHostFacts,
            )
        runtime.binding.composeMainShell.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        runtime.binding.composeMainShell.setContent {
            MainShellComposeRoot(
                sources = sources,
                onFirstStateRendered = ::onFirstComposeFrame,
                posture = runtime.foldAwareSession.posture,
                streamDeps = streamDeps,
            )
        }
    }

    private fun onFirstComposeFrame() {
        splashHoldUntilFirstRender = false
        splashHandler.removeCallbacks(releaseSplashHold)
        if (fullyDrawnReported || firstDrawObserver != null) return
        firstDrawObserver = FirstDrawObserver(window.decorView, postFirstDrawRunnable).also(FirstDrawObserver::attach)
    }

    private fun onPostFirstDraw() {
        firstDrawObserver?.detach()
        firstDrawObserver = null
        if (fullyDrawnReported || isDestroyed || isFinishing) return
        fullyDrawnReported = true
        try {
            reportFullyDrawn()
        } catch (e: SecurityException) {
            Log.w(TAG, "Unable to report activity fully drawn", e)
        }
        (application as? DishApplication)?.onFirstFrameDrawn()
    }

    // DishSessionBar owns the live microphone indicator on MainActivity, so suppress the legacy
    // floating XML mic chip here to prevent collisions with Compose chrome.
    private fun attachHost(root: View) =
        attachGamepadHost(
            root,
            play,
            gamepadRegistry,
            notifications,
            lowPowerDims,
            micIndicator = null,
            inputTiming,
            reachability,
            capabilityComposer,
        )

    private fun observeActivityStreams(runtime: MainDashboardRuntime) {
        val policy = tvFormFactor.policy
        if (policy.supportsOledDim) {
            observeWhileStarted(dimTimeoutStore.state, runtime.gamepadHost::setDimTimeout)
        }
        if (policy.startsBackgroundService) {
            observeWhileStarted(backgroundPlayLedger.state, ::tellOfAStopInTheBackground)
            observeWhileStarted(awayMeter.state, ::tellOfTheTimeAway)
        }
        observeWhileStarted(
            shellNavViewModel.state.map { it.place == DishPlace.CONNECTIONS }.distinctUntilChanged(),
            ::onConnectionsTabChanged,
        )
        if (policy.supportsBluetoothHosts) {
            observeWhileStarted(btRegistry.errors, ::showBtRegistryError)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.events.collect(::handleMainEvent) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { satellite.events.collect(::handleSatelliteEvent) }
        }
        if (policy.supportsMoonlight) {
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) { moonlight.events.collect(::handleMoonlightEvent) }
            }
        }
        if (policy.forwardsControllers) {
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) { bindingViewModel.applyState.collect(::handleBindingApplyState) }
            }
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) { bindingViewModel.micPermissionRequests.collect { requestMicPermission() } }
            }
        }
        if (policy.supportsBluetoothHosts) {
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) { btPairingViewModel.events.collect(runtime.btPairingFlow::handleEvent) }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { playSheetsViewModel.events.collect(::handlePlayDomainEvent) }
        }
        if (policy.supportsSoundAlone) {
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    screenController.screens.state.collect(playSheetsViewModel::flushSoundEndedMessagesWhileInView)
                }
            }
        }
    }

    private fun handlePlayDomainEvent(event: PlayDomainEvent) {
        when (event) {
            is PlayDomainEvent.OpenPlaySurface ->
                nav.toPlaySurface(
                    connectionId = event.connectionId,
                    initialLayer =
                        if (tvFormFactor.isTelevision) {
                            PlayLayer.NONE
                        } else {
                            initialPlayLayerFor(event.connectionId, hub.bindings.value)
                        },
                )
            is PlayDomainEvent.AutoBoundControllers -> showAutoBindUndoSnackbar(event.token)
            PlayDomainEvent.ShowSoundFailed -> showNoticeSnackbar(R.string.dish_couldn_t_play_the_sound)
            is PlayDomainEvent.ShowSoundEnded ->
                if (!tvFormFactor.isTelevision) showNoticeSnackbar(soundEndedStringRes(event.message))
            is PlayDomainEvent.ShowNotice -> {
                val message = formatPlayNotice(this, event.notice)
                lifecycleScope.launch { snackbarHostState.showSnackbar(message) }
            }
        }
    }

    private fun showAutoBindUndoSnackbar(token: PlayAutoBindUndoToken) {
        val count = token.boundSlots.size
        if (count == 0) return
        val message =
            if (count == 1) {
                getString(R.string.dish_s_bound_to_s, token.boundSlots.first().name, token.pcName)
            } else {
                resources.getQuantityString(R.plurals.dish_n_controllers_bound_to_s, count, count, token.pcName)
            }
        lifecycleScope.launch {
            val result =
                snackbarHostState.showSnackbar(
                    message = message,
                    actionLabel = getString(R.string.dish_undo),
                    duration = SnackbarDuration.Short,
                )
            if (result == SnackbarResult.ActionPerformed) {
                playSheetsViewModel.undoAutoBind(token)
            }
        }
    }

    private fun onConnectionsTabChanged(onConnectionsTab: Boolean) {
        foregroundDiscovery.setMainActivityShellState(
            started = shellStarted,
            onConnectionsTab = onConnectionsTab,
        )
    }

    private fun handleMoonlightEvent(event: MoonlightConnectionEvent) = postMoonlightEventNotification(this, notifications, event)

    private fun handleBindingApplyState(state: ApplyState) {
        val finished = state as? ApplyState.Finished ?: return
        if (finished.errorMessage != null) return
        bindingViewModel.dismissApplyResult()
        val warning = finished.warningMessage
        if (warning != null) {
            notifications.postDeferred(
                severity = DishNotification.Severity.WARN,
                title = getString(R.string.binding_apply_warn_title),
                body = warning,
            )
        } else {
            lifecycleScope.launch {
                snackbarHostState.showSnackbar(
                    message = getString(R.string.binding_apply_success_detail, finished.controllerName, finished.hostName),
                    duration = SnackbarDuration.Short,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (dashboard == null) return
        shellStarted = true
        viewerDeviceSource.observeDisplay(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else null)
        foregroundDiscovery.setMainActivityShellState(
            started = true,
            onConnectionsTab = shellNavViewModel.state.value.place == DishPlace.CONNECTIONS,
        )
    }

    override fun onStop() {
        val rt = dashboard
        shellStarted = false
        if (rt != null) {
            foregroundDiscovery.setMainActivityShellState(started = false, onConnectionsTab = false)
            playSheetsViewModel.onAppLeftForeground()
        }
        super.onStop()
        rt?.gamepadHost?.cancelDimOnStop()
    }

    override fun onDestroy() {
        splashHandler.removeCallbacks(releaseSplashHold)
        firstDrawObserver?.detach()
        firstDrawObserver = null
        dashboard = null
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        val rt = dashboard ?: return
        settingsViewModel.refreshNotificationState(rt.notificationsAsk.routeNow())
        detailViewModel.refreshMicPermission()
        bindingViewModel.refreshMicPermission()
        bindingViewModel.refreshMoonlight()
        btPairingViewModel.refreshEnvironment(rt.btPairingFlow.shouldShowBtRationale())
        if (!DishApplication.nativeLoadFailed && tvFormFactor.policy.forwardsControllers) {
            usbGamepadManager.reconcileForeground()
        }
        val wasMissingLocalNetwork = foregroundDiscovery.localNetworkNeedsPermission.value
        val nowGranted =
            foregroundDiscovery.refreshPermission(
                shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(this, PERMISSION),
            )
        if (wasMissingLocalNetwork && nowGranted && !benchFixtureApplied) {
            hub.autoReconnectAll()
        }
        screenController.refreshAllConnected()
        floatIfAsked(rt)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (benchFixtureSeeder.applyFromIntentIfPresent(intent)) {
            benchFixtureApplied = true
        }
        val controller = dashboard?.shellController ?: return
        takeDishDeepLink(intent = intent, isRecreated = false)?.let(controller::queuePendingDeepLink)
    }

    override fun onProvideKeyboardShortcuts(
        data: MutableList<KeyboardShortcutGroup>?,
        menu: Menu?,
        deviceId: Int,
    ) {
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
        data?.addAll(buildDishKeyboardShortcutGroups(this))
    }

    private fun floatIfAsked(runtime: MainDashboardRuntime) {
        if (!takeFloatRequest(intent)) return
        runtime.streamTile.floatOnceDrawn()
    }

    private fun onLocalNetworkPermission(granted: Boolean) {
        val shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(this, PERMISSION)
        foregroundDiscovery.onPermissionResult(granted = granted, shouldShowRationale = shouldShowRationale)
        if (granted) {
            hub.autoReconnectAll()
            return
        }
        notifications.warn(
            glyph = R.drawable.ic_satellite_off,
            title = getString(R.string.notif_local_network_title),
            body = getString(R.string.notif_local_network_body),
            action = DishNotification.Action(label = getString(R.string.action_open_settings), ::openDishInSystemSettings),
            key = "local-network-permission",
        )
    }

    private fun handleMainEvent(event: MainEvent) {
        val shell = dashboard?.shellController ?: return
        when (event) {
            is MainEvent.ShowConnectionError -> {
                val words = connectionErrorWords(event.error, ContextStringLookup(this))
                shell.onPairingError(words.body, event.error)
                notifications.warn(title = words.body, glyph = R.drawable.ic_satellite_off)
            }
            is MainEvent.ShowPairingDialog -> openPairingForId(shell, event.connectionId)
            MainEvent.ShowSteamBlePermissionNeeded -> showSteamBlePermissionNeeded()
        }
    }

    private fun handleSatelliteEvent(event: ConnectionEvent) {
        val shell = dashboard?.shellController ?: return
        when (event) {
            is ConnectionEvent.PairingRequired -> shell.openPairing(event.server)
            is ConnectionEvent.Error ->
                shell.onPairingError(connectionErrorWords(event.error, ContextStringLookup(this)).body, event.error)
        }
    }

    private fun openPairingForId(
        shell: MainShellController,
        connectionId: String,
    ) {
        val server = satellite.resolveServerById(connectionId)
        if (server != null) {
            shell.openPairing(server)
            return
        }
        shell.handle(
            com.tinkernorth.dish.ui.screens.ShellIntent
                .SelectConnection(connectionId),
        )
    }

    private fun showSteamBlePermissionNeeded() {
        notifications.warn(
            glyph = R.drawable.ic_gamepad,
            title = getString(R.string.notif_steam_ble_permission_title),
            body = getString(R.string.notif_steam_ble_permission_body),
            action =
                DishNotification.Action(label = getString(R.string.action_open)) {
                    dashboard?.shellController?.handle(
                        com.tinkernorth.dish.ui.screens.ShellIntent
                            .SelectPlace(DishPlace.CONNECTIONS),
                    )
                },
            key = "steam-ble-permission",
        )
    }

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

    private fun showBtRegistryError(msg: String) {
        notifications.error(title = getString(R.string.dish_bluetooth), body = msg, glyph = R.drawable.ic_bluetooth_off)
    }

    private fun openDishInSystemSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    override fun performSessionAction(action: ShellSessionAction) {
        when (action) {
            ShellSessionAction.DimNow -> dashboard?.gamepadHost?.dimNow()
            ShellSessionAction.FloatTile -> dashboard?.streamTile?.float()
            ShellSessionAction.Background -> dashboard?.streamTile?.keepPlayingInTheBackground()
            ShellSessionAction.ToggleMicMute -> micIndicator.toggleAll()
            ShellSessionAction.RequestAddQsTile -> requestAddDishQuickSettingsTile(this)
            is ShellSessionAction.PinPcShortcut -> requestPinPcShortcut(this, action.connectionId, action.label, action.kind)
            is ShellSessionAction.ShowNotice -> showNoticeSnackbar(action.messageRes)
            is ShellSessionAction.OpenExternalUrl -> openExternalLink(action.url, notifications, title = action.title)
        }
    }

    private fun showNoticeSnackbar(
        @StringRes messageRes: Int,
    ) {
        lifecycleScope.launch {
            snackbarHostState.showSnackbar(
                message = getString(messageRes),
                duration = SnackbarDuration.Short,
            )
        }
    }

    override fun requestConnectionDiscovery(promptPermissionOnly: Boolean) {
        if (promptPermissionOnly || !foregroundDiscovery.scanNow()) {
            localNetworkPermissionLauncher.launch(PERMISSION)
        }
    }

    override fun openAppSettings() = openDishInSystemSettings()

    override fun addBluetoothHost() = btPairingViewModel.openSheet()

    override fun onBlockerAction(blockerId: String) {
        dashboard?.btPairingFlow?.handleBlockerAction(blockerId, blockerFeed)
    }

    override fun turnOnNotifications() {
        dashboard?.notificationsAsk?.turnOn()
    }

    override fun requestMicPermission() {
        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    override fun pairMoonlight(host: MoonlightHost) = connectionsViewModel.pairMoonlight(host)

    override fun openExternalUrl(url: String) = openExternalLink(url, notifications)

    override fun showUnbindUndoToast(token: UnboundUndoToken) {
        lifecycleScope.launch {
            val result =
                snackbarHostState.showSnackbar(
                    message = getString(R.string.unbind_idle_toast),
                    actionLabel = getString(R.string.action_undo),
                    duration = SnackbarDuration.Short,
                )
            if (result == SnackbarResult.ActionPerformed) {
                detailViewModel.undoUnbind(token)
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        dashboard?.gamepadHost?.dispatchKeyEvent(event) == true || super.dispatchKeyEvent(event)

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        dashboard?.gamepadHost?.dispatchGenericMotionEvent(event) == true || super.dispatchGenericMotionEvent(event)

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean =
        dashboard?.gamepadHost?.dispatchTouchEvent(ev) == true || super.dispatchTouchEvent(ev)

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        val host = dashboard?.gamepadHost ?: return
        val preservePads =
            shouldPreserveWindowFedPadsOnFocusLoss(
                hasFocus = hasFocus,
                hasActiveOwnModal = shellModalRegistry.hasActiveModal(),
                isActivityResumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
            )
        host.onWindowFocusChanged(hasFocus = hasFocus, preserveWindowFedPads = preservePads)
    }

    private companion object {
        const val TAG = "MainActivity"
        const val SPLASH_HOLD_MAX_MS = 1500L
    }
}

private fun padMainCountdownOverlay(
    view: View,
    insets: WindowInsetsCompat,
): WindowInsetsCompat {
    val bars = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars())
    val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
    val edges = Insets.max(bars, cutout)
    view.updatePadding(left = edges.left, top = edges.top, right = edges.right, bottom = edges.bottom)
    return insets
}

private class MainDashboardRuntime(
    val binding: ActivityMainBinding,
    val gamepadHost: GamepadActivityHost,
    val streamTile: StreamTileController,
    val notificationsAsk: NotificationsAsk,
    val shellController: MainShellController,
    val btPairingFlow: BluetoothHostPairingFlow,
    val foldAwareSession: FoldAwareSession,
)

private class FirstDrawObserver(
    private val decorView: View,
    private val postDrawRunnable: Runnable,
) : ViewTreeObserver.OnDrawListener {
    private var scheduled = false

    fun attach() {
        decorView.viewTreeObserver.addOnDrawListener(this)
        decorView.postInvalidateOnAnimation()
    }

    fun detach() {
        decorView.removeCallbacks(postDrawRunnable)
        val tree = decorView.viewTreeObserver
        if (tree.isAlive) {
            tree.removeOnDrawListener(this)
        }
    }

    override fun onDraw() {
        if (scheduled) return
        scheduled = true
        decorView.post(postDrawRunnable)
    }
}
