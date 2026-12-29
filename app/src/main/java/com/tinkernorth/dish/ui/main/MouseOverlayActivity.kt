// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.os.Bundle
import android.os.SystemClock
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.LinearLayout
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.view.isVisible
import com.google.android.material.appbar.MaterialToolbar
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.databinding.ActivityMouseOverlayBasicBinding
import com.tinkernorth.dish.databinding.ActivityMouseOverlayBinding
import com.tinkernorth.dish.hotpath.overlay.TouchpadReportBuffer
import com.tinkernorth.dish.hotpath.overlay.TouchpadState
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnection
import com.tinkernorth.dish.source.store.MouseSurfaceStore
import com.tinkernorth.dish.source.store.PointerRefusedStore
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import com.tinkernorth.dish.ui.common.HoldButtonView
import com.tinkernorth.dish.ui.common.ScrollStripView
import com.tinkernorth.dish.ui.common.TouchpadSurfaceView
import com.tinkernorth.dish.ui.common.installAdaptiveOverlaySplit
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.paintConnectionMenuItem
import com.tinkernorth.dish.ui.common.setupDishToolbar
import com.tinkernorth.dish.ui.common.showConnectionDialog
import com.tinkernorth.dish.ui.common.updateExtendedMouseButtonsLayout
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import javax.inject.Inject

@AndroidEntryPoint
class MouseOverlayActivity : BaseInputOverlayActivity() {
    @Inject lateinit var mouseSurfaceStore: MouseSurfaceStore

    @Inject lateinit var hostFeaturesStore: SatelliteHostFeaturesStore

    @Inject lateinit var pointerRefusedStore: PointerRefusedStore

    // The two layouts share every view but the extended column; which one inflates is
    // decided by what the satellite advertised, so the screen never shows a right
    // button or a scroll wheel the receiver would ignore.
    private class MouseViews(
        val root: View,
        val surfaceRoot: ConstraintLayout,
        val buttons: LinearLayout,
        val toolbar: MaterialToolbar,
        val uipiBanner: View,
        val left: HoldButtonView,
        val movePad: TouchpadSurfaceView,
        val right: HoldButtonView?,
        val strip: ScrollStripView?,
    )

    private var views: MouseViews? = null

    // Main-thread write per frame / resend-thread read per tick, with nothing allocated on either.
    private val reportLatch = MouseReportLatch()

    // The satellite's wire frame, one per sending thread.
    private val uiReport = TouchpadReportBuffer()
    private val resendReport = TouchpadReportBuffer()

    private var slotId: String = VIRTUAL_SLOT_ID
    private var leftHeld = false
    private var rightHeld = false
    private var middleHeld = false
    private val releaseMiddleClickRunnable = Runnable(::releaseMiddleClick)

    // UI-thread only: what the Moonlight host was last told, and the finger anchor the
    // relative moves accumulate against.
    private val mouseMover = MoonlightMouseMover()
    private var moonlightMouseSink: MoonlightConnectionMouseSink? = null

    private var optionsMenu: Menu? = null
    private var currentSummary: ConnectionSummary? = null

    override fun rootView(): View = checkNotNull(views).root

    override val resendIntervalNs: Long = BaseInputOverlayActivity.RESEND_INTERVAL_NS_DEFAULT

    override val guardSlotId: String get() = slotId

    override val requiresBoundSlot: Boolean get() = slotId != SLOT_SESSION_POINTER

    private val isSessionScopedPointer: Boolean get() = slotId == SLOT_SESSION_POINTER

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
        slotId = intent.getStringExtra(EXTRA_SLOT_ID) ?: VIRTUAL_SLOT_ID
        val hostId = intent.getStringExtra(EXTRA_CONNECTION_ID).orEmpty()
        // Moonlight carries buttons and scroll natively; a satellite only past the
        // pointer-frame protocol version does. The store holds the live negotiated
        // version (session open writes it), so this read follows the real session.
        val extended =
            hub.summary(hostId)?.kind == ConnectionKind.MOONLIGHT ||
                hostFeaturesStore.featuresFor(hostId)?.extendedMouse == true
        val bound = inflateFor(extended)
        views = bound
        setContentView(bound.root)
        installBaseScaffolding()

        setupDishToolbar(bound.toolbar)
        bound.toolbar.setTitle(R.string.overlay_title_mouse)
        installRateReadout(
            slotId = slotId,
            motionOn = null,
        ) { bound.toolbar.subtitle = it }

        wireMouseButtons(bound)
        wireMovePad(bound)
        installAdaptiveOverlaySplit(
            surfaceRoot = bound.surfaceRoot,
            controlsId = R.id.mouseButtons,
            padId = R.id.mouseMovePad,
            onModeChanged = ::applyMouseButtonOrientation,
        )
        observePointerRefused()
    }

    override fun onDestroy() {
        views = null
        super.onDestroy()
    }

    private fun applyMouseButtonOrientation(upright: Boolean) {
        val bound = views ?: return
        val right = bound.right ?: return
        val strip = bound.strip ?: return
        updateExtendedMouseButtonsLayout(bound.buttons, bound.left, strip, right, upright)
    }

    private fun observePointerRefused() {
        observeWhileStarted(pointerRefusedStore.state, ::renderPointerRefused)
    }

    private fun renderPointerRefused(refusedHandles: Set<Int>) {
        val handle = satellite.get(connectionId)?.handle ?: -1
        views?.uipiBanner?.isVisible = handle > 0 && handle in refusedHandles
    }

    private inner class MovePadListener : TouchpadSurfaceView.Listener {
        override fun onTouchpadStateChanged(state: TouchpadState) {
            report(state)
        }
    }

    private fun setLeftHeld(held: Boolean) {
        leftHeld = held
        report(latestFingers())
    }

    private fun setRightHeld(held: Boolean) {
        rightHeld = held
        report(latestFingers())
    }

    private fun scrollBy(notches: Int) {
        report(latestFingers(), scrollNotches = notches)
    }

    private fun wireMouseButtons(bound: MouseViews) {
        bound.left.onHeldChanged = ::setLeftHeld
        bound.right?.onHeldChanged = ::setRightHeld
        bound.strip?.onScroll = ::scrollBy
        bound.strip?.onMiddleTap = ::pulseMiddleClick
    }

    private fun wireMovePad(bound: MouseViews) {
        bound.movePad.clickWhenTouched = false
        bound.movePad.label = getString(R.string.touchpad_pad_move_label)
        bound.movePad.hint = getString(R.string.touchpad_pad_move_hint)
        bound.movePad.listener = MovePadListener()
    }

    private fun inflateFor(extended: Boolean): MouseViews =
        if (extended) {
            val b = ActivityMouseOverlayBinding.inflate(layoutInflater)
            MouseViews(
                root = b.root,
                surfaceRoot = b.mouseSurfaceRoot,
                buttons = b.mouseButtons,
                toolbar = b.overlayToolbar,
                uipiBanner = b.mouseUipiBanner,
                left = b.btnMouseLeft,
                movePad = b.mouseMovePad,
                right = b.btnMouseRight,
                strip = b.scrollStrip,
            )
        } else {
            val b = ActivityMouseOverlayBasicBinding.inflate(layoutInflater)
            MouseViews(
                root = b.root,
                surfaceRoot = b.mouseSurfaceRoot,
                buttons = b.mouseButtons,
                toolbar = b.overlayToolbar,
                uipiBanner = b.mouseUipiBanner,
                left = b.btnMouseLeft,
                movePad = b.mouseMovePad,
                right = null,
                strip = null,
            )
        }

    // The store flips this slot's wire routing to mouse for exactly as long as the
    // surface is on screen; the descriptor converge rides the store's emission.
    override fun onStart() {
        super.onStart()
        mouseSurfaceStore.setOpen(mouseSurfaceKey(), true)
    }

    override fun onStop() {
        views?.root?.removeCallbacks(releaseMiddleClickRunnable)
        middleHeld = false
        super.onStop()
        mouseSurfaceStore.setOpen(mouseSurfaceKey(), false)
        releaseMoonlightButtons()
    }

    private fun mouseSurfaceKey(): String = if (isSessionScopedPointer) connectionId else slotId

    private fun releaseMoonlightButtons() {
        val conn = moonlight.get(connectionId) ?: return
        mouseMover.releaseButtons(moonlightMouseSinkOn(conn))
    }

    private fun latestFingers(): TouchpadState = reportLatch.latestFingersAt(SystemClock.uptimeMillis())

    // A middle tap replays as a short press-and-release so the edge survives frame pacing.
    private fun pulseMiddleClick() {
        middleHeld = true
        report(latestFingers())
        views?.root?.removeCallbacks(releaseMiddleClickRunnable)
        views?.root?.postDelayed(releaseMiddleClickRunnable, MIDDLE_CLICK_PULSE_MS)
    }

    private fun releaseMiddleClick() {
        middleHeld = false
        report(latestFingers())
    }

    private fun report(
        fingers: TouchpadState,
        scrollNotches: Int = 0,
    ) {
        inputRateStore.recordScreenSample()
        reportLatch.record(fingers, leftHeld, rightHeld, middleHeld)
        when (pointerRouteFor(hub.summary(connectionId))) {
            PointerRoute.SATELLITE -> sendMouseReport(uiReport, fingers, leftHeld, rightHeld, middleHeld, scrollNotches)
            PointerRoute.MOONLIGHT -> sendMoonlightMouse(fingers, scrollNotches)
            PointerRoute.NONE -> Unit
        }
    }

    // Scroll is an event, never state, so a resend always carries zero scroll.
    override fun resendOneIfReady() {
        if (!reportLatch.hasReported) return
        if (!pointerResendAllowed(hub.summary(connectionId))) return
        val changed = reportLatch.refreshResendSnapshot()
        if (!resendDue(changed)) return
        sendMouseReport(
            resendReport,
            reportLatch.resentFingers,
            reportLatch.resentLeftHeld,
            reportLatch.resentRightHeld,
            reportLatch.resentMiddleHeld,
            scrollNotches = 0,
        )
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

    // The mover only learns of a frame the host will hear about: with no connection the
    // held buttons stay unsent, so the next live frame carries their edges.
    private fun sendMoonlightMouse(
        fingers: TouchpadState,
        scrollNotches: Int,
    ) {
        val conn = moonlight.get(connectionId) ?: return
        mouseMover.onFrame(moonlightMouseSinkOn(conn), fingers, scrollNotches, leftHeld, rightHeld, middleHeld)
    }

    private fun moonlightMouseSinkOn(conn: MoonlightConnection): MoonlightConnectionMouseSink {
        val sink = moonlightMouseSinkFor(moonlightMouseSink, conn)
        moonlightMouseSink = sink
        return sink
    }

    private fun sendMouseReport(
        buffer: TouchpadReportBuffer,
        fingers: TouchpadState,
        left: Boolean,
        right: Boolean,
        middle: Boolean,
        scrollNotches: Int,
    ) {
        val scroll = wheelDeltaFor(scrollNotches).toShort()
        val report =
            buffer.reportOf(fingers, buttonPressed = left, rightPressed = right, middlePressed = middle, scrollDelta = scroll)
        val conn = satellite.get(connectionId) ?: return
        if (isSessionScopedPointer) {
            conn.sendPointer(report)
        } else {
            conn.sendTouchpad(slotId, report)
        }
    }

    companion object {
        const val EXTRA_SLOT_ID = "extra_slot_id"
        const val EXTRA_CONNECTION_ID = BaseInputOverlayActivity.EXTRA_CONNECTION_ID
        const val SLOT_SESSION_POINTER = "__session_pointer__"

        private const val MIDDLE_CLICK_PULSE_MS = 70L
    }
}
