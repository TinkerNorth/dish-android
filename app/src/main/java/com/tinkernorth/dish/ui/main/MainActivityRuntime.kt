// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PlayAutoBindUndoToken
import com.tinkernorth.dish.composer.PlayLayer
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.databinding.ActivityMainBinding
import com.tinkernorth.dish.hotpath.overlay.GamepadActivityHost
import com.tinkernorth.dish.source.connection.ConnectionError
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.FoldAwareSession
import com.tinkernorth.dish.ui.common.NotificationsAsk
import com.tinkernorth.dish.ui.common.StreamTileController
import com.tinkernorth.dish.ui.connections.BluetoothHostPairingFlow
import com.tinkernorth.dish.ui.kit.ShellModalRegistry
import com.tinkernorth.dish.ui.screens.AppLibraryNavigationEvent
import com.tinkernorth.dish.ui.screens.ContextShellPlatformBridge
import com.tinkernorth.dish.ui.screens.DishPlace
import com.tinkernorth.dish.ui.screens.MainShellActivityHooks
import com.tinkernorth.dish.ui.screens.MainShellChromeDeps
import com.tinkernorth.dish.ui.screens.MainShellComposeRoot
import com.tinkernorth.dish.ui.screens.MainShellComposeSources
import com.tinkernorth.dish.ui.screens.MainShellFeedDeps
import com.tinkernorth.dish.ui.screens.MainShellSessionViewModels
import com.tinkernorth.dish.ui.screens.MainShellViewModels
import com.tinkernorth.dish.ui.screens.ShellCommandDispatcher
import com.tinkernorth.dish.ui.screens.ShellHostServices
import com.tinkernorth.dish.ui.screens.ShellIntent
import com.tinkernorth.dish.ui.screens.ShellScreenServices
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal class MainShellRuntime(
    val dispatcher: ShellCommandDispatcher,
    val hostServices: ShellHostServices,
    val screenServices: ShellScreenServices,
    val eventRouter: MainActivityEventRouter,
)

internal class MainDashboardRuntime(
    val binding: ActivityMainBinding,
    val gamepadHost: GamepadActivityHost,
    val streamTile: StreamTileController,
    val notificationsAsk: NotificationsAsk,
    val shell: MainShellRuntime,
    val btPairingFlow: BluetoothHostPairingFlow,
    val foldAwareSession: FoldAwareSession,
)

internal class MainActivityInjectedDeps(
    val startup: MainStartupDeps,
    val chrome: MainSessionChromeDeps,
    val events: MainActivityEventDeps,
)

internal class MainActivityShellCallbacks(
    val hooks: MainShellActivityHooks,
    val openAppSettings: () -> Unit,
    val onFirstComposeFrame: () -> Unit,
    val isShellStarted: () -> Boolean,
    val onRequestMicPermission: () -> Unit,
)

internal class MainShellAssemblyRequest(
    val context: Context,
    val owner: LifecycleOwner,
    val deps: MainActivityInjectedDeps,
    val shellViewModels: MainShellViewModels,
    val sessionViewModels: MainShellSessionViewModels,
    val nav: DishNavigator,
    val snackbarHostState: SnackbarHostState,
    val shellModalRegistry: ShellModalRegistry,
    val callbacks: MainActivityShellCallbacks,
)

internal fun wireMainDashboardShell(
    runtime: MainDashboardRuntime,
    request: MainShellAssemblyRequest,
) {
    val sources =
        MainShellComposeSources(
            viewModels = request.shellViewModels,
            sessionVms = request.sessionViewModels,
            dispatcher = runtime.shell.dispatcher,
            hostServices = runtime.shell.hostServices,
            screenServices = runtime.shell.screenServices,
            feeds =
                MainShellFeedDeps(
                    play = request.deps.chrome.gamepad.play,
                    micIndicator = request.deps.events.micIndicator,
                    foregroundDiscovery = request.deps.startup.foregroundDiscovery,
                    blockerFeed = request.deps.chrome.blockerFeed,
                    hostFeatures = request.deps.chrome.hostFeatures,
                    updateNotices = request.deps.events.updateNotices,
                ),
            chrome =
                MainShellChromeDeps(
                    snackbarHostState = request.snackbarHostState,
                    gamepadHost = runtime.gamepadHost,
                    modalRegistry = request.shellModalRegistry,
                ),
        )
    val streamDeps =
        request.deps.chrome.streamSources
            .toStreamDeps()
    runtime.binding.composeMainShell.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
    runtime.binding.composeMainShell.setContent {
        MainShellComposeRoot(
            sources = sources,
            onFirstStateRendered = request.callbacks.onFirstComposeFrame,
            posture = runtime.foldAwareSession.posture,
            streamDeps = streamDeps,
        )
    }
    observeMainActivityStreams(runtime, request)
}

internal fun showMainSnackbarMessage(
    owner: LifecycleOwner,
    snackbarHostState: SnackbarHostState,
    message: String,
) {
    owner.lifecycleScope.launch {
        snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Short)
    }
}

internal fun showMainAutoBindUndoSnackbar(
    context: Context,
    owner: LifecycleOwner,
    snackbarHostState: SnackbarHostState,
    token: PlayAutoBindUndoToken,
    onUndo: (PlayAutoBindUndoToken) -> Unit,
) {
    val count = token.boundSlots.size
    if (count == 0) return
    val message =
        if (count == 1) {
            context.getString(R.string.dish_s_bound_to_s, token.boundSlots.first().name, token.pcName)
        } else {
            context.resources.getQuantityString(R.plurals.dish_n_controllers_bound_to_s, count, count, token.pcName)
        }
    owner.lifecycleScope.launch {
        val result =
            snackbarHostState.showSnackbar(
                message = message,
                actionLabel = context.getString(R.string.dish_undo),
                duration = SnackbarDuration.Short,
            )
        if (result == SnackbarResult.ActionPerformed) onUndo(token)
    }
}

internal fun createMainShellRuntime(request: MainShellAssemblyRequest): MainShellRuntime {
    val hostServices =
        ShellHostServices(
            satellite = request.deps.events.satellite,
            moonlight = request.deps.events.moonlight,
            btRegistry = request.deps.events.btRegistry,
            hub = request.deps.events.hub,
            notifications = request.deps.events.notifications,
            nav = request.nav,
            isTelevision = request.deps.startup.tvFormFactor.isTelevision,
            localNetworkNeedsPermission = request.deps.startup.foregroundDiscovery.localNetworkNeedsPermission,
        )
    val screenServices =
        ShellScreenServices(
            screenController = request.deps.startup.screenController,
            streamSettings = request.deps.chrome.streamSources.streamSettings,
            viewerDeviceSource = request.deps.startup.viewerDeviceSource,
        )
    val dispatcher =
        ShellCommandDispatcher(
            viewModels = request.shellViewModels,
            sessionVms = request.sessionViewModels,
            hostServices = hostServices,
            hooks = request.callbacks.hooks,
            platform = ContextShellPlatformBridge(request.context),
            screenServices = screenServices,
        )
    val feedback = MainActivityFeedbackSink(request, dispatcher)
    val router =
        MainActivityEventRouter(
            copy = ContextMainEventCopy(request.context),
            notifications = request.deps.events.notifications,
            sink = feedback,
            isTelevision = request.deps.startup.tvFormFactor.isTelevision,
            currentBindings = request.deps.events.hub.bindings::value,
            acknowledgeBackgroundStop = request.deps.events.backgroundPlayLedger::acknowledge,
            acknowledgeAwayNumbers = request.deps.events.awayMeter::acknowledge,
            dismissBindingApplyResult = request.shellViewModels.binding::dismissApplyResult,
        )
    return MainShellRuntime(dispatcher, hostServices, screenServices, router)
}

private fun observeMainActivityStreams(
    runtime: MainDashboardRuntime,
    request: MainShellAssemblyRequest,
) {
    val owner = request.owner
    val policy = request.deps.startup.tvFormFactor.policy
    val router = runtime.shell.eventRouter
    if (policy.supportsOledDim) {
        collectWhileStarted(owner, request.deps.chrome.gamepad.dimTimeoutStore.state, runtime.gamepadHost::setDimTimeout)
    }
    if (policy.startsBackgroundService) {
        collectWhileStarted(owner, request.deps.events.backgroundPlayLedger.state, router::handleBackgroundStop)
        collectWhileStarted(owner, request.deps.events.awayMeter.state, router::handleTimeAway)
    }
    collectWhileStarted(
        owner,
        request.sessionViewModels.nav.state
            .map { it.place == DishPlace.CONNECTIONS }
            .distinctUntilChanged(),
    ) { onConnectionsTab ->
        request.deps.startup.foregroundDiscovery.setMainActivityShellState(
            started = request.callbacks.isShellStarted(),
            onConnectionsTab = onConnectionsTab,
        )
    }
    if (policy.supportsBluetoothHosts) {
        collectWhileStarted(owner, request.deps.events.btRegistry.errors, router::handleBtRegistryError)
        collectWhileStarted(owner, request.shellViewModels.btPairing.events, runtime.btPairingFlow::handleEvent)
    }
    collectWhileStarted(owner, request.shellViewModels.main.events, router::handleMainEvent)
    collectWhileStarted(owner, request.deps.events.satellite.events, router::handleSatelliteEvent)
    if (policy.supportsMoonlight) {
        collectWhileStarted(owner, request.deps.events.moonlight.events, router::handleMoonlightEvent)
    }
    if (policy.forwardsControllers) {
        collectWhileStarted(owner, request.shellViewModels.binding.applyState, router::handleBindingApplyState)
        collectWhileStarted(owner, request.shellViewModels.binding.micPermissionRequests) {
            request.callbacks.onRequestMicPermission()
        }
    }
    request.sessionViewModels.playSheets?.let { playSheets ->
        collectWhileStarted(owner, playSheets.events, router::handlePlayDomainEvent)
        if (policy.supportsSoundAlone) {
            owner.lifecycleScope.launch {
                owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    request.deps.startup.screenController.screens.state
                        .collect(playSheets::flushSoundEndedMessagesWhileInView)
                }
            }
        }
    }
    request.sessionViewModels.appLibrary?.let { appLibrary ->
        collectWhileStarted(owner, appLibrary.navigationEvents) { event ->
            when (event) {
                is AppLibraryNavigationEvent.OpenPlaySurface ->
                    request.nav.toPlaySurface(connectionId = event.connectionId, initialLayer = event.initialLayer)
            }
        }
    }
}

private fun <T> collectWhileStarted(
    owner: LifecycleOwner,
    flow: Flow<T>,
    collector: (T) -> Unit,
) {
    owner.lifecycleScope.launch {
        owner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            flow.collect(collector)
        }
    }
}

internal fun padMainCountdownOverlay(
    view: View,
    insets: WindowInsetsCompat,
): WindowInsetsCompat {
    val bars = insets.getInsetsIgnoringVisibility(WindowInsetsCompat.Type.systemBars())
    val cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
    val edges = Insets.max(bars, cutout)
    view.updatePadding(left = edges.left, top = edges.top, right = edges.right, bottom = edges.bottom)
    return insets
}

internal class MainActivityFeedbackSink(
    private val request: MainShellAssemblyRequest,
    private val dispatcher: ShellCommandDispatcher,
) : MainUiFeedbackSink {
    override fun showSnackbar(message: String) = showMainSnackbarMessage(request.owner, request.snackbarHostState, message)

    override fun showAutoBindUndo(token: PlayAutoBindUndoToken) {
        val playSheets = request.sessionViewModels.playSheets ?: return
        showMainAutoBindUndoSnackbar(
            context = request.context,
            owner = request.owner,
            snackbarHostState = request.snackbarHostState,
            token = token,
            onUndo = playSheets::undoAutoBind,
        )
    }

    override fun openPlaySurface(
        connectionId: String,
        initialLayer: PlayLayer,
    ) = request.nav.toPlaySurface(connectionId = connectionId, initialLayer = initialLayer)

    override fun openPairing(server: DiscoveredServer) = request.sessionViewModels.pairing.openPairing(server)

    override fun openPairingById(connectionId: String) {
        if (!request.sessionViewModels.pairing.openPairingById(connectionId)) {
            dispatcher.handle(ShellIntent.SelectConnection(connectionId))
        }
    }

    override fun onPairingError(
        message: String,
        error: ConnectionError?,
    ) = request.sessionViewModels.pairing.onPairingError(message, error)

    override fun selectPlace(place: DishPlace) = dispatcher.handle(ShellIntent.SelectPlace(place))

    override fun openAppSettings() = request.callbacks.openAppSettings()
}

internal class FirstDrawObserver(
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
