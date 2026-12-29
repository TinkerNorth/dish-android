// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.content.pm.ActivityInfo
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.view.View
import androidx.activity.addCallback
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.core.model.DishNotification
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.databinding.OverlayLinkGuardBinding
import com.tinkernorth.dish.hotpath.overlay.ResendPacer
import com.tinkernorth.dish.hotpath.overlay.resendDeadlineFor
import com.tinkernorth.dish.runtime.ForegroundDiscoveryCoordinator
import com.tinkernorth.dish.source.connection.ConnectionEvent
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.inputrate.InputRateStore
import com.tinkernorth.dish.source.system.NetworkStateObserver
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.connectionErrorWords
import com.tinkernorth.dish.ui.common.installFoldAwareContent
import com.tinkernorth.dish.ui.common.installImmersiveFrame
import com.tinkernorth.dish.ui.theme.applyDishRoleOverlay
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject

abstract class BaseInputOverlayActivity : BaseGamepadHostActivity() {
    @Inject lateinit var hub: ConnectionCoordinator

    @Inject lateinit var satellite: SatelliteConnectionManager

    @Inject lateinit var moonlight: com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager

    @Inject lateinit var inputRateStore: InputRateStore

    @Inject lateinit var networkState: NetworkStateObserver

    @Inject lateinit var foregroundDiscovery: ForegroundDiscoveryCoordinator

    protected var connectionId: String = ""

    // Dedicated URGENT_AUDIO thread so edge-burst resends aren't jittered by the shared Default pool.
    // Started lazily in onCreate() and quit in onDestroy() so instantiation never leaks a live thread.
    private var resendThread: HandlerThread? = null
    private var resendDispatcher: CoroutineDispatcher? = null

    // Resend-thread-only (single-threaded Handler dispatcher).
    private val resendPacer = ResendPacer()

    protected abstract fun rootView(): View

    protected abstract val resendIntervalNs: Long

    protected abstract fun resendOneIfReady()

    protected fun resendDue(changed: Boolean): Boolean = resendPacer.resendDue(changed)

    protected open fun onConnectionSummaryChanged(summary: ConnectionSummary?) = Unit

    protected open fun onConnectionEvent(event: ConnectionEvent) = Unit

    // Play surfaces hold steady clocks so frame/input pacing doesn't drift over a long session (D-82).
    override val useSustainedPerformance: Boolean get() = true

    // The slot this overlay drives; the link guard watches its binding and its controller.
    protected open val guardSlotId: String get() = VIRTUAL_SLOT_ID

    // False for Protocol 5 session-scoped mouse overlays that operate with 0 bound controllers.
    protected open val requiresBoundSlot: Boolean get() = true

    // NAV-AND-09: standalone overlays require a second Back press within 1.5 s to prevent accidental exits.
    protected open val usesDoubleBackGuard: Boolean get() = true

    private var lastOverlayBackAtMs: Long = 0L

    // Physical-controller presence behind the slot; null for slots with no controller.
    protected open fun slotDeviceStates(): Flow<SlotDeviceState?> = flowOf(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val thread = HandlerThread("dish-resend", Process.THREAD_PRIORITY_URGENT_AUDIO).also { it.start() }
        resendThread = thread
        resendDispatcher = Handler(thread.looper).asCoroutineDispatcher()
        applyDishRoleOverlay(this)
        // D-73: play surfaces adapt across compact landscape, regular landscape, and upright
        // portrait metrics rather than hard-locking orientation.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER
    }

    protected open fun installImmersiveInsets(root: View) {
        installImmersiveFrame(root)
    }

    protected fun installBaseScaffolding() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        installGamepadHost(rootView())
        installImmersiveInsets(rootView())

        connectionId = intent.getStringExtra(EXTRA_CONNECTION_ID).orEmpty()

        installFoldAwareContent(rootView())
        if (usesDoubleBackGuard) {
            onBackPressedDispatcher.addCallback(this) { handleGuardedOverlayBack() }
        }
        observeConnectionSummary()
        observeSatelliteEvents()
        startResendLoop()
        installLinkGuard()
    }

    private fun observeConnectionSummary() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                hub.connections
                    .map { conns -> conns.firstOrNull { it.id == connectionId } }
                    .distinctUntilChanged()
                    .collect { onConnectionSummaryChanged(it) }
            }
        }
    }

    private fun observeSatelliteEvents() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                satellite.events.collect(::handleConnectionEvent)
            }
        }
    }

    private fun startResendLoop() {
        val dispatcher = resendDispatcher ?: return
        lifecycleScope.launch(dispatcher) {
            repeatOnLifecycle(Lifecycle.State.STARTED) { runResendLoop() }
        }
    }

    private fun installLinkGuard() {
        val guardRoot = rootView().findViewById<View>(R.id.linkGuard) ?: return
        val binder =
            OverlayLinkGuardBinder(
                context = this,
                scope = lifecycleScope,
                binding = OverlayLinkGuardBinding.bind(guardRoot),
                reconnectAction = ::reconnectGuardedConnection,
                closeAction = ::finish,
            )
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                linkGuardUi().collectLatest(binder::renderAfterGrace)
            }
        }
    }

    private fun reconnectGuardedConnection() {
        hub.reconnectForThePerson(connectionId)
    }

    private fun linkGuardUi(): Flow<OverlayGuardUi> =
        combine(
            hub.connections.map { conns -> conns.firstOrNull { it.id == connectionId } },
            hub.bindings.map { it[guardSlotId] },
            slotDeviceStates(),
            networkState.state,
        ) { summary, bound, device, network ->
            overlayGuardFor(summary, bound, connectionId, device, network, requiresBoundSlot = requiresBoundSlot)
        }.distinctUntilChanged()

    private suspend fun runResendLoop() {
        var nextTickNs = System.nanoTime() + resendIntervalNs
        while (currentCoroutineContext().isActive) {
            val now = System.nanoTime()
            nextTickNs = resendDeadlineFor(nextTickNs, now, resendIntervalNs)
            val waitNs = nextTickNs - now
            if (waitNs > 0) {
                val waitMs = waitNs / NS_PER_MS
                if (waitMs > 0) delay(waitMs)
            }
            nextTickNs += resendIntervalNs
            resendOneIfReady()
        }
    }

    protected fun handleConnectionEvent(event: ConnectionEvent) {
        onConnectionEvent(event)
        when (event) {
            is ConnectionEvent.Error ->
                notifications.error(
                    title = connectionErrorWords(event.error, ContextStringLookup(this)).body,
                    glyph = R.drawable.ic_satellite_off,
                )
            is ConnectionEvent.PairingRequired ->
                notifications.warn(
                    glyph = R.drawable.ic_satellite_off,
                    title = getString(R.string.notif_pairing_needed_title),
                    body =
                        getString(
                            R.string.notif_pairing_needed_body,
                            event.server.name.ifEmpty { event.server.ip },
                        ),
                    action =
                        DishNotification.Action(
                            label = getString(R.string.action_open),
                        ) { finish() },
                )
        }
    }

    // The store owns the trackers and the low-power freeze, so the readout survives activity
    // recreation and re-entry shows the last measurements. A null motionOn means the screen
    // has no motion line.
    protected fun installRateReadout(
        slotId: String,
        motionOn: Flow<Boolean>?,
        apply: (String) -> Unit,
    ) {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    inputRateStore.state,
                    motionOn ?: flowOf(false),
                ) { rates, on ->
                    rateReadout(
                        screenPeakHz = rates.screenPeakHz,
                        gyroHz = rates.slots[slotId]?.gyroHz ?: 0,
                        hasMotion = motionOn != null,
                        motionOn = on,
                    )
                }.distinctUntilChanged().map { formatOverlayRateReadout(this@BaseInputOverlayActivity, it) }.collect { apply(it) }
            }
        }
    }

    protected fun currentRotation(): Int = ContextCompat.getDisplayOrDefault(this).rotation

    private fun handleGuardedOverlayBack() {
        val nowMs = SystemClock.uptimeMillis()
        if (shouldExitOverlayOnBack(lastOverlayBackAtMs, nowMs)) {
            finish()
        } else {
            lastOverlayBackAtMs = nowMs
            notifications.info(
                title = getString(R.string.overlay_back_again_to_leave),
                glyph = R.drawable.ic_gamepad,
                key = "overlay-double-back",
            )
        }
    }

    override fun onStart() {
        super.onStart()
        foregroundDiscovery.setInPlayOverlay(true)
    }

    override fun onStop() {
        foregroundDiscovery.setInPlayOverlay(false)
        super.onStop()
    }

    override fun onDestroy() {
        super.onDestroy()
        resendThread?.quitSafely()
        resendThread = null
        resendDispatcher = null
    }

    companion object {
        const val EXTRA_CONNECTION_ID = "extra_connection_id"

        private const val NS_PER_MS = 1_000_000L

        // Tick = the resend SCHEDULER granularity (burst spacing + worst-case
        // single-loss heal time), not a send rate. Real input is event-driven
        // at the full touch sampling rate and never waits on this clock.
        const val RESEND_INTERVAL_MS_DEFAULT = 50L
        const val RESEND_INTERVAL_NS_DEFAULT = RESEND_INTERVAL_MS_DEFAULT * NS_PER_MS

        const val LINK_GUARD_GRACE_MS = 1500L
        const val DOUBLE_BACK_WINDOW_MS = 1500L
        const val GUARD_AUTO_CLOSE_SEC = 8
    }
}

internal fun shouldExitOverlayOnBack(
    lastBackMs: Long,
    nowMs: Long,
    windowMs: Long = BaseInputOverlayActivity.DOUBLE_BACK_WINDOW_MS,
): Boolean = lastBackMs > 0L && (nowMs - lastBackMs) in 0L..windowMs
