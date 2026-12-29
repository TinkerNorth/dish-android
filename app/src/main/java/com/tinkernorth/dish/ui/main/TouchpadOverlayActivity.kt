// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.os.Bundle
import android.os.SystemClock
import android.view.Menu
import android.view.MenuItem
import android.view.View
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.databinding.ActivityTouchpadOverlayBinding
import com.tinkernorth.dish.hotpath.overlay.TouchpadReportBuffer
import com.tinkernorth.dish.hotpath.overlay.TouchpadState
import com.tinkernorth.dish.ui.common.TouchpadSurfaceView
import com.tinkernorth.dish.ui.common.installAdaptiveOverlaySplit
import com.tinkernorth.dish.ui.common.paintConnectionMenuItem
import com.tinkernorth.dish.ui.common.setupDishToolbar
import com.tinkernorth.dish.ui.common.showConnectionDialog
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

@AndroidEntryPoint
class TouchpadOverlayActivity : BaseInputOverlayActivity() {
    private var binding: ActivityTouchpadOverlayBinding? = null

    // Reusable latch for zero-allocation main-thread write / resend-thread read handoff.
    private val reportLatch = TouchpadReportLatch()

    // The wire frame, one per sending thread.
    private val uiReport = TouchpadReportBuffer()
    private val resendReport = TouchpadReportBuffer()

    @Volatile private var slotId: String = VIRTUAL_SLOT_ID
    private var clickHeld = false

    private var optionsMenu: Menu? = null
    private var currentSummary: ConnectionSummary? = null

    override fun rootView(): View = checkNotNull(binding).root

    override val resendIntervalNs: Long = BaseInputOverlayActivity.RESEND_INTERVAL_NS_DEFAULT

    override val guardSlotId: String get() = slotId

    override fun slotDeviceStates(): Flow<SlotDeviceState?> {
        val deviceId = slotId.toIntOrNull() ?: return flowOf(null)
        return gamepadRegistry.devices.map { devices ->
            val device = devices[deviceId] ?: return@map SlotDeviceState(present = false)
            SlotDeviceState(
                present = true,
                disconnectingSecLeft = device.disconnectingTimeLeftSec,
                transitioning = device.transitioning,
                needsReplug = device.needsReplug,
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val views = ActivityTouchpadOverlayBinding.inflate(layoutInflater)
        binding = views
        setContentView(views.root)
        slotId = intent.getStringExtra(EXTRA_SLOT_ID) ?: VIRTUAL_SLOT_ID
        installBaseScaffolding()

        setupDishToolbar(views.overlayToolbar)
        views.overlayToolbar.setTitle(R.string.overlay_title_touchpad)
        installRateReadout(
            slotId = slotId,
            motionOn = null,
        ) { views.overlayToolbar.subtitle = it }

        views.btnPadClick.onHeldChanged = ::onPadClickHeld
        views.touchpadMovePad.clickWhenTouched = false
        views.touchpadMovePad.label = getString(R.string.touchpad_pad_move_label)
        views.touchpadMovePad.hint = getString(R.string.touchpad_pad_move_hint)
        views.touchpadMovePad.listener = MovePadListener()
        installAdaptiveOverlaySplit(
            surfaceRoot = views.touchpadSurfaceRoot,
            controlsId = R.id.btnPadClick,
            padId = R.id.touchpadMovePad,
        )
    }

    override fun onDestroy() {
        binding = null
        super.onDestroy()
    }

    private inner class MovePadListener : TouchpadSurfaceView.Listener {
        override fun onTouchpadStateChanged(state: TouchpadState) {
            state.buttonPressed = clickHeld
            report(state)
        }
    }

    private fun onPadClickHeld(held: Boolean) {
        clickHeld = held
        report(reportLatch.latestClickFrame(buttonPressed = held, nowMs = SystemClock.uptimeMillis()))
    }

    private fun report(state: TouchpadState) {
        inputRateStore.recordScreenSample()
        reportLatch.record(state)
        when (pointerRouteFor(hub.summary(connectionId))) {
            PointerRoute.SATELLITE -> sendSatelliteTouchpadReport(state, uiReport)
            PointerRoute.MOONLIGHT -> moonlight.get(connectionId)?.let { sendTouchpadReport(it, state, uiReport) }
            PointerRoute.NONE -> Unit
        }
    }

    override fun resendOneIfReady() {
        if (!reportLatch.hasReported) return
        if (!pointerResendAllowed(hub.summary(connectionId))) return
        val changed = reportLatch.refreshResendSnapshot()
        if (!resendDue(changed)) return
        sendSatelliteTouchpadReport(reportLatch.resent, resendReport)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_touchpad_overlay, menu)
        optionsMenu = menu
        paintConnectionMenuItem(menu.findItem(R.id.action_connection_info), currentSummary)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_connection_info -> {
                showConnectionDialog(currentSummary)
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    override fun onConnectionSummaryChanged(summary: ConnectionSummary?) {
        currentSummary = summary
        paintConnectionMenuItem(optionsMenu?.findItem(R.id.action_connection_info), summary)
    }

    // Resolves connection by id each call so reconnects after alive-poll death pick up new session handle.
    private fun sendSatelliteTouchpadReport(
        state: TouchpadState,
        buffer: TouchpadReportBuffer,
    ) {
        satellite.get(connectionId)?.let { sendTouchpadReport(it, state, buffer) }
    }

    private fun sendTouchpadReport(
        sink: com.tinkernorth.dish.source.connection.TelemetrySink,
        state: TouchpadState,
        buffer: TouchpadReportBuffer,
    ) {
        sink.sendTouchpad(slotId, buffer.reportOf(state, buttonPressed = state.buttonPressed))
    }

    companion object {
        const val EXTRA_SLOT_ID = "extra_slot_id"
        const val EXTRA_CONNECTION_ID = BaseInputOverlayActivity.EXTRA_CONNECTION_ID
    }
}
