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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.core.app.ActivityCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.ViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.androidgamesdk.GameActivity
import com.tinkernorth.dish.DishApplication
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.databinding.ActivityMainBinding
import com.tinkernorth.dish.source.screen.refreshAllConnected
import com.tinkernorth.dish.source.system.PERMISSION
import com.tinkernorth.dish.source.system.requestPinPcShortcut
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.FoldAwareSession
import com.tinkernorth.dish.ui.common.applyDishActivityTransitions
import com.tinkernorth.dish.ui.common.attachGamepadHost
import com.tinkernorth.dish.ui.common.dropReplayedFloatRequest
import com.tinkernorth.dish.ui.common.enableDishEdgeToEdge
import com.tinkernorth.dish.ui.common.openExternalLink
import com.tinkernorth.dish.ui.common.shouldPreserveWindowFedPadsOnFocusLoss
import com.tinkernorth.dish.ui.common.takeFloatRequest
import com.tinkernorth.dish.ui.connections.BluetoothHostPairingFlow
import com.tinkernorth.dish.ui.connections.BluetoothHostPairingViewModel
import com.tinkernorth.dish.ui.connections.ConnectionsViewModel
import com.tinkernorth.dish.ui.kit.ShellModalRegistry
import com.tinkernorth.dish.ui.screens.AppLibraryViewModel
import com.tinkernorth.dish.ui.screens.ControllerDetailViewModel
import com.tinkernorth.dish.ui.screens.DishPlace
import com.tinkernorth.dish.ui.screens.DishSettingsViewModel
import com.tinkernorth.dish.ui.screens.MainShellActivityHooks
import com.tinkernorth.dish.ui.screens.MainShellNavigationViewModel
import com.tinkernorth.dish.ui.screens.MainShellSessionViewModels
import com.tinkernorth.dish.ui.screens.MainShellViewModels
import com.tinkernorth.dish.ui.screens.PlaySheetsViewModel
import com.tinkernorth.dish.ui.screens.SatellitePairingViewModel
import com.tinkernorth.dish.ui.screens.ShellSessionAction
import com.tinkernorth.dish.ui.screens.UnboundUndoToken
import com.tinkernorth.dish.ui.screens.buildDishKeyboardShortcutGroups
import com.tinkernorth.dish.ui.system.requestAddDishQuickSettingsTile
import dagger.hilt.android.AndroidEntryPoint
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
            is ShellSessionAction.ShowNotice -> showMainSnackbarMessage(this, snackbarHostState, getString(action.messageRes))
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
        val binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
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
        val request = buildAssemblyRequest()
        val shellRuntime = createMainShellRuntime(request)
        val runtime =
            MainDashboardRuntime(
                binding = binding,
                gamepadHost = gamepadHost,
                streamTile = streamTile,
                notificationsAsk = chromeDeps.notificationsAsks.register(this),
                shell = shellRuntime,
                btPairingFlow =
                    BluetoothHostPairingFlow(
                        activity = this,
                        btPermissionState = chromeDeps.btPermissionState,
                        onPermissionUpdated = btPairingViewModel::onPermissionResult,
                        onDiscoverableUpdated = btPairingViewModel::onDiscoverableResult,
                    ),
                foldAwareSession = FoldAwareSession(this, this),
            )
        dashboard = runtime
        wireMainDashboardShell(runtime, request)
        takeDishDeepLink(intent = intent, isRecreated = isRecreated)?.let(shellRuntime.dispatcher::queuePendingDeepLink)
        splashHandler.postDelayed(releaseSplashHold, SPLASH_HOLD_MAX_MS)
    }

    private fun buildAssemblyRequest(): MainShellAssemblyRequest =
        MainShellAssemblyRequest(
            context = this,
            owner = this,
            deps = MainActivityInjectedDeps(startup = startupDeps, chrome = chromeDeps, events = eventDeps),
            shellViewModels = shellViewModels,
            sessionViewModels = sessionViewModels,
            nav = nav,
            snackbarHostState = snackbarHostState,
            shellModalRegistry = shellModalRegistry,
            callbacks =
                MainActivityShellCallbacks(
                    hooks = this,
                    openAppSettings = ::openAppSettings,
                    onFirstComposeFrame = ::onFirstComposeFrame,
                    isShellStarted = ::shellStarted,
                    onRequestMicPermission = ::requestMicPermission,
                ),
        )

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
