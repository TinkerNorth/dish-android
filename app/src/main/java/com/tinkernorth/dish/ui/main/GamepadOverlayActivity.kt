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
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.PadArrangement
import com.tinkernorth.dish.core.model.PadArrangementKey
import com.tinkernorth.dish.core.model.PadOrientation
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.core.model.gamepadSkinFromName
import com.tinkernorth.dish.core.model.padOrientationFor
import com.tinkernorth.dish.databinding.ActivityGamepadOverlayBinding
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
import com.tinkernorth.dish.source.store.VirtualPadFeedbackStore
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

    @Inject lateinit var virtualFeedback: VirtualPadFeedbackStore

    @Inject lateinit var micMute: MicMuteStore

    @Inject lateinit var padArrangements: PadArrangementStore

    @Inject lateinit var padTitleBar: PadTitleBarStore

    @Inject lateinit var lastPadSkin: LastPadSkinStore

    private class GamepadOverlayRuntime(
        val binding: ActivityGamepadOverlayBinding,
        val motionSource: PhoneMotionSource,
        val batterySource: PhoneBatterySource,
        val sender: GamepadOverlayReportSender,
    )

    private var runtime: GamepadOverlayRuntime? = null
    private val nav by lazy { DishNavigator(this) }
    private val skin: GamepadSkin by lazy { gamepadSkinFromName(intent.getStringExtra(EXTRA_GAMEPAD_SKIN)) }

    override fun rootView(): View = checkNotNull(runtime).binding.root

    override val resendIntervalNs: Long = BaseInputOverlayActivity.RESEND_INTERVAL_NS_DEFAULT
    override val showsMicChip: Boolean get() = false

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
        val motionSource = PhoneMotionSource(sensorManager, rotationSupplier = ::currentRotation)
        val batterySource = PhoneBatterySource(applicationContext)
        val sender =
            GamepadOverlayReportSender(
                connectionIdProvider = ::connectionId,
                hub = hub,
                btRegistry = btRegistry,
                satellite = satellite,
                moonlight = moonlight,
                micMute = micMute,
                inputRateStore = inputRateStore,
                virtualMotionCounter = inputRateStore.motionCounterFor(VIRTUAL_SLOT_ID),
                resendDueFn = ::resendDue,
            )
        val rt = GamepadOverlayRuntime(binding, motionSource, batterySource, sender)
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

    override fun onResume() {
        super.onResume()
        val rt = runtime ?: return
        rt.batterySource.start(lifecycleScope, rt.sender::sendBattery)
    }

    override fun onPause() {
        super.onPause()
        runtime?.batterySource?.stop()
    }

    override fun onDestroy() {
        motionDialog?.dismiss()
        motionDialog = null
        runtime = null
        super.onDestroy()
    }

    override fun resendOneIfReady() {
        runtime?.sender?.resendOneIfReady()
    }

    override fun onGamepadStateChanged(state: GamepadTouchView.GamepadState) {
        runtime?.sender?.onGamepadStateChanged(state)
    }

    override fun onTrackpadStateChanged(state: TouchpadState) {
        runtime?.sender?.onTrackpadStateChanged(state)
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

    private fun onPadFrameChanged(frame: PadFrame) {
        padOrientation.value = padOrientationFor(frame.width, frame.height, frame.density)
    }

    private fun observeArrangement() {
        val arrangements =
            combine(padArrangements.state, padOrientation) { all, orientation ->
                all[PadArrangementKey(skin, orientation)] ?: PadArrangement()
            }.distinctUntilChanged()
        observeWhileStarted(arrangements) { arrangement ->
            runtime?.binding?.gamepadTouchView?.arrangement = arrangement
        }
    }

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
                    overlayMotionPaint(rt).collect(::repaint)
                } finally {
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

    private fun observeVirtualFeedback() {
        observeWhileStarted(virtualFeedback.state, ::showVirtualFeedback)
    }

    private fun showVirtualFeedback(fb: VirtualPadFeedback) {
        val touchView = runtime?.binding?.gamepadTouchView ?: return
        touchView.lightbarColor = fb.lightbarColor
        touchView.playerLedMask = fb.playerLedMask
        touchView.leftTriggerEffect = fb.leftTriggerEffect
        touchView.rightTriggerEffect = fb.rightTriggerEffect
        touchView.micMuteLedState = fb.micLedState
    }

    private fun observeMicMute() {
        observeWhileStarted(micMute.state) { muted -> showMicMuted(muted[VIRTUAL_SLOT_ID]) }
    }

    private fun showMicMuted(muted: Boolean?) {
        val rt = runtime ?: return
        rt.binding.gamepadTouchView.micMuted = rt.sender.syncMicMuted(muted)
    }

    private data class OverlayMotionPaint(
        val summary: ConnectionSummary?,
        val capability: SlotCapabilities,
        val sourceState: MotionStreamState,
    )

    private fun currentMotionPaint(rt: GamepadOverlayRuntime): OverlayMotionPaint =
        OverlayMotionPaint(
            summary = hub.summary(connectionId),
            capability = capabilityComposer.capabilityFor(VIRTUAL_SLOT_ID),
            sourceState = rt.motionSource.state.value,
        )

    private fun applyMotionGate(
        capability: SlotCapabilities,
        summary: ConnectionSummary?,
    ) {
        val rt = runtime ?: return
        val open = motionGateOpen(capability, summary)
        if (open && !rt.motionSource.isStreaming) {
            rt.motionSource.startPrimitive(rt.sender::forwardVirtualMotion)
        } else if (!open && rt.motionSource.isStreaming) {
            rt.motionSource.stop()
        }
    }

    private fun repaintFrom(paint: OverlayMotionPaint) {
        currentPaint.value = paint
        val touchView = runtime?.binding?.gamepadTouchView
        if (touchView != null) {
            val shown =
                trackpadShownFor(
                    kind = paint.summary?.kind,
                    typeHasTouchpad = paint.capability.typeOk(Feature.TOUCHPAD),
                ) { capabilityComposer.touchpadWireMode(VIRTUAL_SLOT_ID) }
            touchView.trackpadMode = if (shown) GamepadTouchView.TrackpadMode.TOUCH else GamepadTouchView.TrackpadMode.NONE
            touchView.analogTriggers = paint.capability.typeOk(Feature.ANALOG_TRIGGERS)
        }
        paintMenu(paint)
    }

    private fun paintMenu(paint: OverlayMotionPaint) {
        val menu = optionsMenu ?: return
        paintConnectionMenuItem(menu.findItem(R.id.action_connection_info), paint.summary)
        val state = motionStateOf(paint)
        currentMotionState = state
        val item = menu.findItem(R.id.action_motion_info) ?: return
        val active = state == MotionIndicatorState.STREAMING
        item.setIcon(if (active) R.drawable.ic_overlay_motion else R.drawable.ic_overlay_motion_off)
        MenuItemCompat.setIconTintList(item, ColorStateList.valueOf(getColor(state.dotColorRes)))
    }

    private fun motionStateOf(paint: OverlayMotionPaint): MotionIndicatorState =
        motionIndicatorFor(paint.summary, paint.capability, paint.sourceState)

    private fun paintMotionOn(paint: OverlayMotionPaint?): Boolean = motionReadoutOn(paint?.let(::motionStateOf))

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

    companion object {
        const val EXTRA_CONNECTION_ID = BaseInputOverlayActivity.EXTRA_CONNECTION_ID
        const val EXTRA_GAMEPAD_SKIN = "extra_gamepad_skin"
    }
}
