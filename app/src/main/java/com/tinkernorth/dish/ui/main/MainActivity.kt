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
import com.tinkernorth.dish.composer.PlayAutoBindUndoToken
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.databinding.ActivityMainBinding
import com.tinkernorth.dish.hotpath.overlay.GamepadActivityHost
import com.tinkernorth.dish.source.connection.ConnectionError
import com.tinkernorth.dish.source.system.PERMISSION
import com.tinkernorth.dish.source.system.requestPinPcShortcut
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.FoldAwareSession
import com.tinkernorth.dish.ui.common.NotificationsAsk
import com.tinkernorth.dish.ui.common.StreamTileController
import com.tinkernorth.dish.ui.common.applyDishActivityTransitions
import com.tinkernorth.dish.ui.common.attachGamepadHost
import com.tinkernorth.dish.ui.common.dropReplayedFloatRequest
import com.tinkernorth.dish.ui.common.enableDishEdgeToEdge
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.openExternalLink
import com.tinkernorth.dish.ui.common.shouldPreserveWindowFedPadsOnFocusLoss
import com.tinkernorth.dish.ui.common.takeFloatRequest
import com.tinkernorth.dish.ui.connections.BluetoothHostPairingFlow
import com.tinkernorth.dish.ui.connections.BluetoothHostPairingViewModel
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.kit.ShellModalRegistry
import com.tinkernorth.dish.ui.screens.AppLibraryEvent
import com.tinkernorth.dish.ui.screens.AppLibraryViewModel
import com.tinkernorth.dish.ui.screens.ContextShellPlatformBridge
import com.tinkernorth.dish.ui.screens.ControllerDetailViewModel
import com.tinkernorth.dish.ui.screens.DishPlace
import com.tinkernorth.dish.ui.screens.DishSettingsViewModel
import com.tinkernorth.dish.ui.screens.MainShellActivityHooks
import com.tinkernorth.dish.ui.screens.MainShellChromeDeps
import com.tinkernorth.dish.ui.screens.MainShellComposeRoot
import com.tinkernorth.dish.ui.screens.MainShellComposeSources
import com.tinkernorth.dish.ui.screens.MainShellFeedDeps
import com.tinkernorth.dish.ui.screens.MainShellNavigationViewModel
import com.tinkernorth.dish.ui.screens.MainShellSessionViewModels
import com.tinkernorth.dish.ui.screens.MainShellViewModels
import com.tinkernorth.dish.ui.screens.PlaySheetsViewModel
import com.tinkernorth.dish.ui.screens.SatellitePairingViewModel
import com.tinkernorth.dish.ui.screens.ShellCommandDispatcher
import com.tinkernorth.dish.ui.screens.ShellHostServices
import com.tinkernorth.dish.ui.screens.ShellIntent
import com.tinkernorth.dish.ui.screens.ShellScreenServices
import com.tinkernorth.dish.ui.screens.ShellSessionAction
import com.tinkernorth.dish.ui.screens.UnboundUndoToken
import com.tinkernorth.dish.ui.screens.buildDishKeyboardShortcutGroups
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
    private val pairingViewModel: SatellitePairingViewModel by viewModels()
    private val playSheetsViewModel: PlaySheetsViewModel by viewModels()
    private val appLibraryViewModel: AppLibraryViewModel by viewModels()

    @Inject lateinit var startupDeps: MainStartupDeps

    @Inject lateinit var chromeDeps: MainSessionChromeDeps

    @Inject lateinit var eventDeps: MainActivityEventDeps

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
    private val sessionViewModels by lazy {
        MainShellSessionViewModels(
            nav = shellNavViewModel,
            pairing = pairingViewModel,
            playSheets = playSheetsViewModel,
            appLibrary = appLibraryViewModel,
        )
    }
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
        registerForActivityResult(ActivityResultContracts.RequestPermission(), ::onMicPermissionResult)

    @Volatile
    private var splashHoldUntilFirstRender = true
    private val splashHandler = Handler(Looper.getMainLooper())
    private val releaseSplashHold = Runnable { splashHoldUntilFirstRender = false }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        splash.setKeepOnScreenCondition { splashHoldUntilFirstRender }
        super.onCreate(savedInstanceState)
        dropReplayedFloatRequest(intent, isRecreated = savedInstanceState != null)
        benchFixtureApplied = startupDeps.benchFixtureSeeder.applyFromIntentIfPresent(intent)
        if (redirectedAwayFromTheDashboard()) return
        installDashboard(isRecreated = savedInstanceState != null)
    }

    override fun onStart() {
        super.onStart()
        if (dashboard == null) return
        shellStarted = true
        startupDeps.viewerDeviceSource.observeDisplay(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display else null)
        startupDeps.foregroundDiscovery.setMainActivityShellState(
            started = true,
            onConnectionsTab = shellNavViewModel.state.value.place == DishPlace.CONNECTIONS,
        )
    }

    override fun onResume() {
        super.onResume()
        val rt = dashboard ?: return
        settingsViewModel.refreshNotificationState(rt.notificationsAsk.routeNow())
        detailViewModel.refreshMicPermission()
        bindingViewModel.refreshMicPermission()
        bindingViewModel.refreshMoonlight()
        btPairingViewModel.refreshEnvironment(rt.btPairingFlow.shouldShowBtRationale())
        if (!DishApplication.nativeLoadFailed && startupDeps.tvFormFactor.policy.forwardsControllers) {
            startupDeps.usbGamepadManager.reconcileForeground()
        }
        val wasMissingLocalNetwork = startupDeps.foregroundDiscovery.localNetworkNeedsPermission.value
        val nowGranted =
            startupDeps.foregroundDiscovery.refreshPermission(
                shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(this, PERMISSION),
            )
        if (wasMissingLocalNetwork && nowGranted && !benchFixtureApplied) {
            eventDeps.hub.autoReconnectAll()
        }
        startupDeps.screenController.refreshAllConnected()
        if (takeFloatRequest(intent)) rt.streamTile.floatOnceDrawn()
    }

    override fun onStop() {
        val rt = dashboard
        shellStarted = false
        if (rt != null) {
            startupDeps.foregroundDiscovery.setMainActivityShellState(started = false, onConnectionsTab = false)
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (startupDeps.benchFixtureSeeder.applyFromIntentIfPresent(intent)) {
            benchFixtureApplied = true
        }
        val dispatcher = dashboard?.shell?.dispatcher ?: return
        takeDishDeepLink(intent = intent, isRecreated = false)?.let(dispatcher::queuePendingDeepLink)
    }

    override fun onProvideKeyboardShortcuts(
        data: MutableList<KeyboardShortcutGroup>?,
        menu: Menu?,
        deviceId: Int,
    ) {
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
        data?.addAll(buildDishKeyboardShortcutGroups(this))
    }

    override fun performSessionAction(action: ShellSessionAction) {
        when (action) {
            ShellSessionAction.DimNow -> dashboard?.gamepadHost?.dimNow()
            ShellSessionAction.FloatTile -> dashboard?.streamTile?.float()
            ShellSessionAction.Background -> dashboard?.streamTile?.keepPlayingInTheBackground()
            ShellSessionAction.ToggleMicMute -> eventDeps.micIndicator.toggleAll()
            ShellSessionAction.RequestAddQsTile -> requestAddDishQuickSettingsTile(this)
            is ShellSessionAction.PinPcShortcut -> requestPinPcShortcut(this, action.connectionId, action.label, action.kind)
            is ShellSessionAction.ShowNotice -> showSnackbarMessage(getString(action.messageRes))
            is ShellSessionAction.OpenExternalUrl -> openExternalLink(action.url, eventDeps.notifications, title = action.title)
        }
    }

    override fun requestConnectionDiscovery(promptPermissionOnly: Boolean) {
        if (promptPermissionOnly || !startupDeps.foregroundDiscovery.scanNow()) {
            localNetworkPermissionLauncher.launch(PERMISSION)
        }
    }

    override fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }

    override fun addBluetoothHost() = btPairingViewModel.openSheet()

    override fun onBlockerAction(blockerId: String) {
        dashboard?.btPairingFlow?.handleBlockerAction(blockerId, chromeDeps.blockerFeed)
    }

    override fun turnOnNotifications() {
        dashboard?.notificationsAsk?.turnOn()
    }

    override fun requestMicPermission() {
        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
    }

    override fun pairMoonlight(host: MoonlightHost) = connectionsViewModel.pairMoonlight(host)

    override fun openExternalUrl(url: String) = openExternalLink(url, eventDeps.notifications)

    override fun showUnbindUndoToast(token: UnboundUndoToken) {
        lifecycleScope.launch {
            val result =
                snackbarHostState.showSnackbar(
                    message = getString(R.string.unbind_idle_toast),
                    actionLabel = getString(R.string.action_undo),
                    duration = SnackbarDuration.Short,
                )
            if (result == SnackbarResult.ActionPerformed) detailViewModel.undoUnbind(token)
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

    private fun redirectedAwayFromTheDashboard(): Boolean {
        val redirect =
            dashboardRedirect(
                nativeLoadFailed = DishApplication.nativeLoadFailed,
                welcomeCompleted = startupDeps.onboarding.state.value.welcomeCompleted,
                isTelevision = startupDeps.tvFormFactor.isTelevision,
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
        val notificationsAsk = chromeDeps.notificationsAsks.register(this)
        val btPairingFlow =
            BluetoothHostPairingFlow(
                activity = this,
                btPermissionState = chromeDeps.btPermissionState,
                onPermissionUpdated = btPairingViewModel::onPermissionResult,
                onDiscoverableUpdated = btPairingViewModel::onDiscoverableResult,
            )
        val binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Override GameActivity.onSetUpWindow()'s 16-bit RGB_565 default with 32-bit opaque RGBX_8888
        // (full 8-bit RGB fidelity while letting SurfaceFlinger skip wallpaper alpha-blending).
        window.setFormat(PixelFormat.RGBX_8888)
        val gp = chromeDeps.gamepad
        val gamepadHost =
            attachGamepadHost(
                binding.root,
                gp.play,
                gp.gamepadRegistry,
                eventDeps.notifications,
                gp.lowPowerDims,
                micIndicator = null,
                gp.inputTiming,
                gp.reachability,
                gp.capabilityComposer,
            ).also { host ->
                host.suppressStreamingPill()
                host.setSustainedPerformance(false)
            }
        val streamTile = gp.streamTiles.attach(this, binding.root)
        chromeDeps.notificationsOffers.attach(this)
        enableDishEdgeToEdge()
        ViewCompat.setOnApplyWindowInsetsListener(binding.lowPowerChipContainer, ::padMainCountdownOverlay)
        applyDishActivityTransitions()
        val shellRuntime = createShellRuntime()
        val runtime =
            MainDashboardRuntime(
                binding = binding,
                gamepadHost = gamepadHost,
                streamTile = streamTile,
                notificationsAsk = notificationsAsk,
                shell = shellRuntime,
                btPairingFlow = btPairingFlow,
                foldAwareSession = foldAwareSession,
            )
        dashboard = runtime
        installComposeShell(runtime)
        observeActivityStreams(runtime)
        takeDishDeepLink(intent = intent, isRecreated = isRecreated)?.let(shellRuntime.dispatcher::queuePendingDeepLink)
        splashHandler.postDelayed(releaseSplashHold, SPLASH_HOLD_MAX_MS)
    }

    private fun createShellRuntime(): MainShellRuntime {
        val hostServices =
            ShellHostServices(
                satellite = eventDeps.satellite,
                moonlight = eventDeps.moonlight,
                btRegistry = eventDeps.btRegistry,
                hub = eventDeps.hub,
                notifications = eventDeps.notifications,
                nav = nav,
                isTelevision = startupDeps.tvFormFactor.isTelevision,
                localNetworkNeedsPermission = startupDeps.foregroundDiscovery.localNetworkNeedsPermission,
            )
        val screenServices =
            ShellScreenServices(
                screenController = startupDeps.screenController,
                streamSettings = chromeDeps.streamSources.streamSettings,
                viewerDeviceSource = startupDeps.viewerDeviceSource,
            )
        val dispatcher =
            ShellCommandDispatcher(
                viewModels = shellViewModels,
                sessionVms = sessionViewModels,
                hostServices = hostServices,
                hooks = this,
                platform = ContextShellPlatformBridge(this),
                screenServices = screenServices,
            )
        return MainShellRuntime(dispatcher, hostServices, screenServices, createEventRouter(dispatcher))
    }

    private fun createEventRouter(dispatcher: ShellCommandDispatcher): MainActivityEventRouter =
        MainActivityEventRouter(
            copy = ContextMainEventCopy(this),
            notifications = eventDeps.notifications,
            sink =
                MainActivityFeedbackSink(
                    showSnackbarFn = ::showSnackbarMessage,
                    showUndoFn = ::showAutoBindUndoSnackbar,
                    openSettingsFn = ::openAppSettings,
                    nav = nav,
                    pairing = pairingViewModel,
                    dispatcher = dispatcher,
                ),
            isTelevision = startupDeps.tvFormFactor.isTelevision,
            currentBindings = eventDeps.hub.bindings::value,
            acknowledgeBackgroundStop = eventDeps.backgroundPlayLedger::acknowledge,
            acknowledgeAwayNumbers = eventDeps.awayMeter::acknowledge,
            dismissBindingApplyResult = bindingViewModel::dismissApplyResult,
        )

    private fun installComposeShell(runtime: MainDashboardRuntime) {
        val sources =
            MainShellComposeSources(
                viewModels = shellViewModels,
                sessionVms = sessionViewModels,
                dispatcher = runtime.shell.dispatcher,
                hostServices = runtime.shell.hostServices,
                screenServices = runtime.shell.screenServices,
                feeds =
                    MainShellFeedDeps(
                        play = chromeDeps.gamepad.play,
                        micIndicator = eventDeps.micIndicator,
                        foregroundDiscovery = startupDeps.foregroundDiscovery,
                        blockerFeed = chromeDeps.blockerFeed,
                        hostFeatures = chromeDeps.hostFeatures,
                        updateNotices = eventDeps.updateNotices,
                    ),
                chrome =
                    MainShellChromeDeps(
                        snackbarHostState = snackbarHostState,
                        gamepadHost = runtime.gamepadHost,
                        modalRegistry = shellModalRegistry,
                    ),
            )
        val streamDeps = chromeDeps.streamSources.toStreamDeps()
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

    private fun observeActivityStreams(runtime: MainDashboardRuntime) {
        val policy = startupDeps.tvFormFactor.policy
        val router = runtime.shell.eventRouter
        if (policy.supportsOledDim) {
            observeWhileStarted(chromeDeps.gamepad.dimTimeoutStore.state, runtime.gamepadHost::setDimTimeout)
        }
        if (policy.startsBackgroundService) {
            observeWhileStarted(eventDeps.backgroundPlayLedger.state, router::handleBackgroundStop)
            observeWhileStarted(eventDeps.awayMeter.state, router::handleTimeAway)
        }
        observeWhileStarted(
            shellNavViewModel.state.map { it.place == DishPlace.CONNECTIONS }.distinctUntilChanged(),
            ::onConnectionsTabChanged,
        )
        if (policy.supportsBluetoothHosts) {
            observeWhileStarted(eventDeps.btRegistry.errors, router::handleBtRegistryError)
        }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.events.collect(router::handleMainEvent) } }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { eventDeps.satellite.events.collect(router::handleSatelliteEvent) }
        }
        if (policy.supportsMoonlight) {
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) { eventDeps.moonlight.events.collect(router::handleMoonlightEvent) }
            }
        }
        if (policy.forwardsControllers) {
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) { bindingViewModel.applyState.collect(router::handleBindingApplyState) }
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
            repeatOnLifecycle(Lifecycle.State.STARTED) { playSheetsViewModel.events.collect(router::handlePlayDomainEvent) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { appLibraryViewModel.events.collect(::handleAppLibraryEvent) }
        }
        if (policy.supportsSoundAlone) {
            lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    startupDeps.screenController.screens.state
                        .collect(playSheetsViewModel::flushSoundEndedMessagesWhileInView)
                }
            }
        }
    }

    private fun handleAppLibraryEvent(event: AppLibraryEvent) {
        if (event is AppLibraryEvent.OpenPlaySurface) {
            nav.toPlaySurface(connectionId = event.connectionId, initialLayer = event.initialLayer)
        }
    }

    internal fun showSnackbarMessage(message: String) {
        lifecycleScope.launch {
            snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Short)
        }
    }

    internal fun showAutoBindUndoSnackbar(token: PlayAutoBindUndoToken) {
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
            if (result == SnackbarResult.ActionPerformed) playSheetsViewModel.undoAutoBind(token)
        }
    }

    private fun onMicPermissionResult(granted: Boolean) {
        if (granted || !granted) {
            detailViewModel.refreshMicPermission()
            bindingViewModel.refreshMicPermission()
        }
    }

    private fun onLocalNetworkPermission(granted: Boolean) {
        val shouldShowRationale = ActivityCompat.shouldShowRequestPermissionRationale(this, PERMISSION)
        startupDeps.foregroundDiscovery.onPermissionResult(granted = granted, shouldShowRationale = shouldShowRationale)
        if (granted) {
            eventDeps.hub.autoReconnectAll()
            return
        }
        dashboard?.shell?.eventRouter?.handleLocalNetworkPermissionDenied()
    }

    private fun onConnectionsTabChanged(onConnectionsTab: Boolean) {
        startupDeps.foregroundDiscovery.setMainActivityShellState(started = shellStarted, onConnectionsTab = onConnectionsTab)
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

    private companion object {
        const val TAG = "MainActivity"
        const val SPLASH_HOLD_MAX_MS = 1500L
    }
}

private class MainActivityFeedbackSink(
    private val showSnackbarFn: (String) -> Unit,
    private val showUndoFn: (PlayAutoBindUndoToken) -> Unit,
    private val openSettingsFn: () -> Unit,
    private val nav: DishNavigator,
    private val pairing: SatellitePairingViewModel,
    private val dispatcher: ShellCommandDispatcher,
) : MainUiFeedbackSink {
    override fun showSnackbar(message: String) = showSnackbarFn(message)

    override fun showAutoBindUndo(token: PlayAutoBindUndoToken) = showUndoFn(token)

    override fun openPlaySurface(
        connectionId: String,
        initialLayer: PlayLayer,
    ) = nav.toPlaySurface(connectionId = connectionId, initialLayer = initialLayer)

    override fun openPairing(server: DiscoveredServer) = pairing.openPairing(server)

    override fun openPairingById(connectionId: String) {
        if (!pairing.openPairingById(connectionId)) {
            dispatcher.handle(ShellIntent.SelectConnection(connectionId))
        }
    }

    override fun onPairingError(
        message: String,
        error: ConnectionError?,
    ) = pairing.onPairingError(message, error)

    override fun selectPlace(place: DishPlace) = dispatcher.handle(ShellIntent.SelectPlace(place))

    override fun openAppSettings() = openSettingsFn()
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

private class MainShellRuntime(
    val dispatcher: ShellCommandDispatcher,
    val hostServices: ShellHostServices,
    val screenServices: ShellScreenServices,
    val eventRouter: MainActivityEventRouter,
)

private class MainDashboardRuntime(
    val binding: ActivityMainBinding,
    val gamepadHost: GamepadActivityHost,
    val streamTile: StreamTileController,
    val notificationsAsk: NotificationsAsk,
    val shell: MainShellRuntime,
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
