// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.main

import android.content.Context
import android.content.res.ColorStateList
import android.hardware.SensorManager
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.core.view.MenuItemCompat
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.core.input.hidToXusb
import com.tinkernorth.dish.core.input.withMicMute
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.PadArrangement
import com.tinkernorth.dish.core.model.PadArrangementKey
import com.tinkernorth.dish.core.model.PadOrientation
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.model.gamepadSkinFromName
import com.tinkernorth.dish.core.model.padOrientationFor
import com.tinkernorth.dish.core.net.moonlight.BTN_TOUCHPAD
import com.tinkernorth.dish.databinding.ActivityGamepadOverlayBinding
import com.tinkernorth.dish.hotpath.overlay.ResendPacer
import com.tinkernorth.dish.hotpath.overlay.TouchpadReportBuffer
import com.tinkernorth.dish.hotpath.overlay.TouchpadState
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.sensor.MotionStreamState
import com.tinkernorth.dish.source.sensor.PhoneBatterySource
import com.tinkernorth.dish.source.sensor.PhoneMotionSource
import com.tinkernorth.dish.source.store.LastPadSkinStore
import com.tinkernorth.dish.source.store.MicMuteStore
import com.tinkernorth.dish.source.store.PadArrangementStore
import com.tinkernorth.dish.source.store.PadTitleBarStore
import com.tinkernorth.dish.source.store.VirtualPadFeedback
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.GamepadTouchView
import com.tinkernorth.dish.ui.common.PadFrame
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.paintConnectionMenuItem
import com.tinkernorth.dish.ui.common.setupDishToolbar
import com.tinkernorth.dish.ui.common.showConnectionDialog
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class GamepadOverlayActivity :
    BaseInputOverlayActivity(),
    GamepadTouchView.Listener {
    @Inject lateinit var btRegistry: BluetoothGamepadRegistry

    @Inject lateinit var virtualFeedback: com.tinkernorth.dish.source.store.VirtualPadFeedbackStore

    @Inject lateinit var micMute: MicMuteStore

    @Inject lateinit var padArrangements: PadArrangementStore

    @Inject lateinit var padTitleBar: PadTitleBarStore

    @Inject lateinit var lastPadSkin: LastPadSkinStore

    private class GamepadOverlayRuntime(
        val binding: ActivityGamepadOverlayBinding,
        val motionSource: PhoneMotionSource,
        val batterySource: PhoneBatterySource,
        val virtualMotionCounter: java.util.concurrent.atomic.AtomicLong,
    )

    private var runtime: GamepadOverlayRuntime? = null

    private val nav by lazy { DishNavigator(this) }

    private val skin: GamepadSkin by lazy { gamepadSkinFromName(intent.getStringExtra(EXTRA_GAMEPAD_SKIN)) }

    override fun rootView(): View = checkNotNull(runtime).binding.root

    override val resendIntervalNs: Long = BaseInputOverlayActivity.RESEND_INTERVAL_NS_DEFAULT

    // No floating mic chip here: the pad itself carries the mute pill (same state, same store),
    // and a chip over a full-screen control surface would sit on live pad controls and steal
    // their touches.
    override val showsMicChip: Boolean get() = false

    // @Volatile for main-thread write / resend-thread read.
    @Volatile private var lastReportedState: GamepadTouchView.GamepadState? = null

    @Volatile private var lastReportedTrackpad: TouchpadState? = null

    // The trackpad's wire frame, one per sending thread.
    private val uiTrackpadReport = TouchpadReportBuffer()
    private val resendTrackpadReport = TouchpadReportBuffer()

    // Mute is STATE on the wire, so every frame carries it, including the resend loop's: hence a
    // volatile snapshot rather than a store read on the send path.
    @Volatile private var micMuted = false

    // UI-thread only: the mute button is momentary and what it toggles is the state above, so
    // only the press edge counts. A held button must not chatter the mute at touch-sample rate.
    private var micMuteDown = false

    private var optionsMenu: Menu? = null
    private var motionDialog: AlertDialog? = null
    private val currentPaint = MutableStateFlow<OverlayMotionPaint?>(null)
    private val padOrientation = MutableStateFlow(PadOrientation.LANDSCAPE)
    private var currentMotionState: MotionIndicatorState? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val binding = ActivityGamepadOverlayBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        // Supplier re-reads live rotation on each start(); landscape may resolve to ROTATION_90 or ROTATION_270.
        val motionSource = PhoneMotionSource(sensorManager, rotationSupplier = ::currentRotation)
        val batterySource = PhoneBatterySource(applicationContext)
        val virtualMotionCounter = inputRateStore.motionCounterFor(VIRTUAL_SLOT_ID)
        val rt =
            GamepadOverlayRuntime(
                binding = binding,
                motionSource = motionSource,
                batterySource = batterySource,
                virtualMotionCounter = virtualMotionCounter,
            )
        runtime = rt
        installBaseScaffolding()

        binding.gamepadTouchView.listener = this
        binding.gamepadTouchView.skin = skin
        binding.gamepadTouchView.onPadFrame = ::onPadFrameChanged
        lastPadSkin.played(skin)
        setupDishToolbar(binding.overlayToolbar)
        binding.overlayToolbar.setTitle(R.string.overlay_title_gamepad)
        installRateReadout(
            slotId = VIRTUAL_SLOT_ID,
            motionOn = currentPaint.map(::paintMotionOn),
        ) { binding.overlayToolbar.subtitle = it }

        repaintFrom(currentMotionPaint(rt))

        observeMotionPaint(rt)
        observeVirtualFeedback()
        observeMicMute()
        observeArrangement()
        observeTitleBar()
    }

    private fun onPadFrameChanged(frame: PadFrame) {
        padOrientation.value = padOrientationFor(frame.width, frame.height, frame.density)
    }

    // As this style's controls were arranged for the current orientation bucket, followed live so
    // rotating or returning from the arranger updates the pad immediately.
    private fun observeArrangement() {
        val arrangements =
            combine(padArrangements.state, padOrientation) { all, orientation ->
                all[PadArrangementKey(skin, orientation)] ?: PadArrangement()
            }.distinctUntilChanged()
        observeWhileStarted(arrangements) { arrangement ->
            runtime?.binding?.gamepadTouchView?.arrangement = arrangement
        }
    }

    // Hidden, the title bar gives the pad its room; Settings brings it back.
    private fun observeTitleBar() {
        observeWhileStarted(padTitleBar.state) { shown -> runtime?.binding?.overlayToolbar?.isVisible = shown }
    }

    private fun hideTitleBar() {
        padTitleBar.setShown(false)
        notifications.info(
            title = getString(R.string.overlay_title_bar_hidden_title),
            body = getString(R.string.overlay_title_bar_hidden_body),
        )
    }

    private fun observeMotionPaint(rt: GamepadOverlayRuntime) {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    overlayMotionPaint(rt).collect { paint -> repaint(paint) }
                } finally {
                    // Stop on collector cancellation (STOP / activity destroy) so a backgrounded
                    // overlay never leaks sensor listeners.
                    rt.motionSource.stop()
                }
            }
        }
    }

    private fun overlayMotionPaint(rt: GamepadOverlayRuntime): Flow<OverlayMotionPaint> =
        combine(
            hub.connections.map { conns -> conns.firstOrNull { it.id == connectionId } },
            capabilityComposer.state.map { it[VIRTUAL_SLOT_ID] ?: SlotCapabilities.NONE },
            rt.motionSource.state,
        ) { summary, capability, sourceState -> OverlayMotionPaint(summary, capability, sourceState) }
            .distinctUntilChanged()

    private fun repaint(paint: OverlayMotionPaint) {
        applyMotionGate(paint.capability, paint.summary)
        repaintFrom(paint)
    }

    // Host-driven feedback painted onto the skin: lightbar colour, player LEDs, adaptive-trigger
    // accents.
    private fun observeVirtualFeedback() {
        observeWhileStarted(virtualFeedback.state) { fb -> showVirtualFeedback(fb) }
    }

    private fun showVirtualFeedback(fb: VirtualPadFeedback) {
        val touchView = runtime?.binding?.gamepadTouchView ?: return
        touchView.lightbarColor = fb.lightbarColor
        touchView.playerLedMask = fb.playerLedMask
        touchView.leftTriggerEffect = fb.leftTriggerEffect
        touchView.rightTriggerEffect = fb.rightTriggerEffect
        touchView.micMuteLedState = fb.micLedState
    }

    // The mute state itself, which is what rides the wire, gates capture, and owns the mute pill's
    // face. It lives in the store rather than in the view because the pad's own button (and the
    // app-wide mic chip) writes the same state, and because the microphone must keep obeying it
    // after the overlay is gone.
    private fun observeMicMute() {
        observeWhileStarted(micMute.state) { muted -> showMicMuted(muted[VIRTUAL_SLOT_ID]) }
    }

    private fun showMicMuted(muted: Boolean?) {
        val isMuted = muted ?: MicMuteStore.DEFAULT_MUTED
        micMuted = isMuted
        runtime?.binding?.gamepadTouchView?.micMuted = isMuted
    }

    // Resend-thread-only (single-threaded Handler dispatcher).
    private var lastResentSnapshot: GamepadTouchView.GamepadState? = null
    private var lastResentTrackpadSnapshot: TouchpadState? = null
    private val trackpadResendPacer = ResendPacer()

    /**
     * Resend-loop tick; pacing is [resendDue] (edge burst, then keepalive).
     * Fires only after the pad was touched once and only at a Connected
     * satellite. Bluetooth is excluded (BT-HID has its own polling
     * discipline and a bounded native dispatch queue). The trackpad stream
     * paces on its own [ResendPacer] so a gamepad edge never spends the
     * touch stream's burst, and vice versa.
     */
    override fun resendOneIfReady() {
        val summary = hub.summary(connectionId) ?: return
        if (summary.kind != ConnectionKind.SATELLITE) return
        if (!summary.live.isLiveLink()) return
        // The live state objects mutate on the UI thread: copy() is the
        // stable comparison base (a torn read just costs one extra burst).
        lastReportedState?.let { state ->
            val changed = state != lastResentSnapshot
            if (changed) lastResentSnapshot = state.copy()
            if (resendDue(changed)) sendSatelliteReport(state)
        }
        lastReportedTrackpad?.let { touch ->
            val changed = touch != lastResentTrackpadSnapshot
            if (changed) lastResentTrackpadSnapshot = touch.copy()
            if (trackpadResendPacer.resendDue(changed)) sendSatelliteTrackpadReport(touch, resendTrackpadReport)
        }
    }

    override fun onResume() {
        super.onResume()
        // Battery is unconditional: it has its own gating on the connection
        // kind inside the satellite send path, and the cost of a slow battery
        // poll is negligible.
        runtime?.batterySource?.start(lifecycleScope) { level, status ->
            telemetrySink()?.sendBattery(VIRTUAL_SLOT_ID, level, status)
        }
        // Motion gate + indicator repaint stay with the combine collector,
        // which repeatOnLifecycle re-subscribes on STARTED. Nothing to do here.
    }

    override fun onPause() {
        super.onPause()
        runtime?.batterySource?.stop()
    }

    /**
     * One coherent snapshot of the three inputs behind the toolbar indicators
     * and the gyro gate: a single combine, so a paint never mixes emissions
     * (three racing collectors could paint inconsistently during reconnects).
     */
    private data class OverlayMotionPaint(
        val summary: ConnectionSummary?,
        val capability: SlotCapabilities,
        val sourceState: MotionStreamState,
    )

    // Initial paint before the collector starts: the "no gyroscope" state must
    // be ready before onCreateOptionsMenu on phones with no IMU.
    private fun currentMotionPaint(rt: GamepadOverlayRuntime): OverlayMotionPaint =
        OverlayMotionPaint(
            summary = hub.summary(connectionId),
            capability = capabilityComposer.capabilityFor(VIRTUAL_SLOT_ID),
            sourceState = rt.motionSource.state.value,
        )

    // Start/stop the IMU listener only on an edge, so the sensor never runs while the slot is
    // ineligible for motion and never restarts while it is.
    private fun applyMotionGate(
        capability: SlotCapabilities,
        summary: ConnectionSummary?,
    ) {
        val motionSource = runtime?.motionSource ?: return
        val open = motionGateOpen(capability, summary)
        if (open && !motionSource.isStreaming) {
            motionSource.startPrimitive(::forwardVirtualMotion)
        } else if (!open && motionSource.isStreaming) {
            motionSource.stop()
        }
    }

    private fun forwardVirtualMotion(
        gyroX: Short,
        gyroY: Short,
        gyroZ: Short,
        accelX: Short,
        accelY: Short,
        accelZ: Short,
        deltaUs: Int,
    ) {
        runtime?.virtualMotionCounter?.incrementAndGet()
        telemetrySink()?.sendMotion(
            VIRTUAL_SLOT_ID,
            gyroX,
            gyroY,
            gyroZ,
            accelX,
            accelY,
            accelZ,
            deltaUs,
        )
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_gamepad_overlay, menu)
        optionsMenu = menu
        currentPaint.value?.let(::paintMenu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_connection_info -> {
                showConnectionDialog(currentPaint.value?.summary)
                true
            }
            R.id.action_motion_info -> {
                showMotionDialog()
                true
            }
            R.id.action_arrange_controls -> {
                nav.toPadArrange(skin)
                true
            }
            R.id.action_hide_title_bar -> {
                hideTitleBar()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun repaintFrom(paint: OverlayMotionPaint) {
        currentPaint.value = paint
        val touchView = runtime?.binding?.gamepadTouchView
        if (touchView != null) {
            touchView.trackpadMode = trackpadModeFor(paint.summary, paint.capability)
            // Slide-to-pull rails only for emulated types with analog triggers; a
            // Switch-typed pad keeps plain full-press rails.
            touchView.analogTriggers = paint.capability.typeOk(Feature.ANALOG_TRIGGERS)
        }
        paintMenu(paint)
    }

    // The click rides the button flags on every wire, so the zone is either the full touch
    // stream or nothing.
    private fun trackpadModeFor(
        summary: ConnectionSummary?,
        capability: SlotCapabilities,
    ): GamepadTouchView.TrackpadMode {
        val shown =
            trackpadShownFor(
                kind = summary?.kind,
                typeHasTouchpad = capability.typeOk(Feature.TOUCHPAD),
            ) { capabilityComposer.touchpadWireMode(VIRTUAL_SLOT_ID) }
        return if (shown) GamepadTouchView.TrackpadMode.TOUCH else GamepadTouchView.TrackpadMode.NONE
    }

    private fun paintMenu(paint: OverlayMotionPaint) {
        val menu = optionsMenu ?: return
        paintConnectionMenuItem(menu.findItem(R.id.action_connection_info), paint.summary)
        paintMotionMenuItem(menu.findItem(R.id.action_motion_info), paint)
    }

    private fun paintMotionMenuItem(
        item: MenuItem?,
        paint: OverlayMotionPaint,
    ) {
        val state = motionStateOf(paint)
        currentMotionState = state
        item ?: return
        val active = state == MotionIndicatorState.STREAMING
        item.setIcon(if (active) R.drawable.ic_overlay_motion else R.drawable.ic_overlay_motion_off)
        MenuItemCompat.setIconTintList(item, ColorStateList.valueOf(getColor(state.dotColorRes)))
    }

    private fun motionStateOf(paint: OverlayMotionPaint): MotionIndicatorState =
        motionIndicatorFor(paint.summary, paint.capability, paint.sourceState)

    private fun paintMotionOn(paint: OverlayMotionPaint?): Boolean = motionReadoutOn(paint?.let(::motionStateOf))

    override fun onDestroy() {
        motionDialog?.dismiss()
        motionDialog = null
        runtime = null
        super.onDestroy()
    }

    private fun showMotionDialog() {
        val state = currentMotionState ?: currentPaint.value?.let(::motionStateOf) ?: return
        val message =
            buildString {
                append(getString(state.labelRes))
                motionDetailRes(state)?.let { append("\n\n").append(getString(it)) }
            }
        motionDialog?.dismiss()
        motionDialog =
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.overlay_dialog_motion_title)
                .setMessage(message)
                .setPositiveButton(R.string.action_close, null)
                .setOnDismissListener { motionDialog = null }
                .show()
    }

    override fun onGamepadStateChanged(state: GamepadTouchView.GamepadState) {
        inputRateStore.recordScreenSample()
        applyMicMuteEdge(state)
        // Stored before the connection-status gate so input captured while
        // the session is still Linking is replayed by the resend loop the
        // moment it flips to Connected.
        lastReportedState = state
        val summary = hub.summary(connectionId) ?: return
        if (!summary.live.isLiveLink()) return
        when (summary.kind) {
            ConnectionKind.BLUETOOTH -> sendBluetoothReport(state)
            ConnectionKind.SATELLITE -> sendSatelliteReport(state)
            ConnectionKind.MOONLIGHT -> sendMoonlightReport(state)
        }
    }

    private fun sendBluetoothReport(state: GamepadTouchView.GamepadState) {
        btRegistry.dispatchHidReport(
            connectionId,
            state.buttons,
            state.hatSwitch,
            state.leftX,
            state.leftY,
            state.rightX,
            state.rightY,
            state.leftTrigger,
            state.rightTrigger,
        )
    }

    // Moonlight's low-16 button flags share XInput's bit layout, so the XUSB
    // wButtons map straight across; sticks (i16) and triggers (u8) match too.
    // The trackpad click has no XUSB bit and rides the wire's own high flag.
    private fun sendMoonlightReport(state: GamepadTouchView.GamepadState) {
        var buttons = hidToXusb(state.buttons, state.hatSwitch)
        if (state.buttons and GamepadTouchView.BTN_TOUCHPAD_CLICK != 0) {
            buttons = buttons or BTN_TOUCHPAD
        }
        val conn = moonlight.get(connectionId) ?: return
        val pad = conn.padFor(VIRTUAL_SLOT_ID) ?: return
        conn.sendControllerState(
            controllerNumber = pad.number,
            buttons = buttons,
            leftTrigger = state.leftTrigger,
            rightTrigger = state.rightTrigger,
            leftX = state.leftX.toInt(),
            leftY = state.leftY.toInt(),
            rightX = state.rightX.toInt(),
            rightY = state.rightY.toInt(),
        )
    }

    override fun onTrackpadStateChanged(state: TouchpadState) {
        inputRateStore.recordScreenSample()
        lastReportedTrackpad = state
        when (pointerRouteFor(hub.summary(connectionId))) {
            PointerRoute.SATELLITE -> sendSatelliteTrackpadReport(state, uiTrackpadReport)
            // Same frame, translated to CONTROLLER_TOUCH events by the connection;
            // the click stays on the pad report's button flags.
            PointerRoute.MOONLIGHT -> moonlight.get(connectionId)?.let { sendTrackpadReport(it, state, uiTrackpadReport) }
            PointerRoute.NONE -> Unit
        }
    }

    private fun sendSatelliteTrackpadReport(
        state: TouchpadState,
        buffer: TouchpadReportBuffer,
    ) {
        satellite.get(connectionId)?.let { sendTrackpadReport(it, state, buffer) }
    }

    // The virtual slot's telemetry destination: whichever manager holds this
    // connection id. Resolved per call so reconnects pick up fresh sessions.
    private fun telemetrySink(): com.tinkernorth.dish.source.connection.TelemetrySink? =
        satellite.get(connectionId) ?: moonlight.get(connectionId)

    private fun sendTrackpadReport(
        sink: com.tinkernorth.dish.source.connection.TelemetrySink,
        state: TouchpadState,
        buffer: TouchpadReportBuffer,
    ) {
        sink.sendTouchpad(VIRTUAL_SLOT_ID, buffer.reportOf(state, buttonPressed = state.buttonPressed))
    }

    /**
     * The on-screen mute button, on the way down only. It toggles the same per-slot mute a
     * Direct-claimed DualSense's own button toggles: capture stops (MicEngine gates on the store,
     * so muted means zero MSG_MIC_AUDIO leaves the device) and the pill's face repaints from the
     * store collector above, so the button acknowledges every press whatever the host does. The
     * host's lamp (MSG_MIC_LED) is a separate ring on the pill and deliberately not written here:
     * hosts that read the wire's held mute-state bit as a held button toggle their own mute out
     * of phase with ours, and a face that raced them looked dead in the field.
     */
    private fun applyMicMuteEdge(state: GamepadTouchView.GamepadState) {
        val down = state.buttons and GamepadTouchView.BTN_MIC_MUTE != 0
        val edge = pressEdge(wasDown = micMuteDown, isDown = down)
        micMuteDown = down
        if (edge != PressEdge.DOWN) return
        // The volatile snapshot is written here as well as in the collector so the very frame
        // that carried the press already carries the new state on the wire.
        micMuted = micMute.toggle(VIRTUAL_SLOT_ID)
    }

    // The touch view emits HID-layout button bits + a separate hat-switch; the
    // satellite path wants XUSB `wButtons` with the d-pad folded into the low nibble.
    // Mute is folded in as a held bit, not an edge: WBUTTON_MIC_MUTE carries the state, so
    // every frame says what it is, resends included.
    private fun sendSatelliteReport(state: GamepadTouchView.GamepadState) {
        val wButtons = withMicMute(hidToXusb(state.buttons, state.hatSwitch), micMuted)
        satellite.get(connectionId)?.sendReport(
            VIRTUAL_SLOT_ID,
            wButtons,
            state.leftTrigger,
            state.rightTrigger,
            state.leftX.toInt(),
            state.leftY.toInt(),
            state.rightX.toInt(),
            state.rightY.toInt(),
        )
    }

    companion object {
        // Companion members aren't inherited. Re-export keeps existing
        // qualified call sites compiling.
        const val EXTRA_CONNECTION_ID = BaseInputOverlayActivity.EXTRA_CONNECTION_ID
        const val EXTRA_GAMEPAD_SKIN = "extra_gamepad_skin"
    }
}
