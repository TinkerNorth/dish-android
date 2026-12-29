// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.hotpath.overlay

import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import android.os.SystemClock
import android.view.Choreographer
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.PhysicalReachabilityComposer
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.core.bestEffort
import com.tinkernorth.dish.core.jni.PhysicalSlotNative
import com.tinkernorth.dish.databinding.OverlayLowPowerChipBinding
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.windowFedPadIds
import com.tinkernorth.dish.source.inputrate.FrameworkInputTimingStore
import com.tinkernorth.dish.source.lowpower.LowPowerManager
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.store.DimTimeout
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

// rootView must include @layout/overlay_low_power_chip; the host binds it for the pre-dim countdown
// and the streaming pill. The dim itself is LowPowerDim's, which reads [lowPower].
class GamepadActivityHost(
    private val activity: AppCompatActivity,
    private val rootView: View,
    private val play: PlayComposer,
    private val gamepadRegistry: PhysicalGamepadRegistry,
    private val inputTiming: FrameworkInputTimingStore,
    reachability: PhysicalReachabilityComposer,
    capabilities: CapabilityComposer,
    private val isTelevision: Boolean = false,
) {
    private val window = activity.window

    // A framework pad's own touch surface, through pointer capture (see the class). Owned here
    // because it needs the same window this host reads gamepad events through.
    private val padTouchpad = PadTouchpadCapture(rootView, gamepadRegistry, reachability, capabilities, activity.lifecycleScope)
    private val lowPowerTouchGate = LowPowerTouchGate()
    private val lowPowerManager: LowPowerManager
    private val countdownBannerView: View
    private var notificationsAttachment: DishNotifications.Attachment? = null
    private var snackbarAnchorJob: Job? = null
    private var unbufferedJoystickRequested = false
    private var performanceHintsApplied = false
    private var useSustainedPerformance = false
    private var adpfSession: PerformanceHintManager.Session? = null
    private var adpfTargetDurationNs: Long = adpfTargetWorkDurationNsForFps(null)
    private var uiAdpfFrameLoopEnabled = true
    private var adpfFrameLoopActive = false
    private val adpfFrameCallback = AdpfUiFrameCallback(::onAdpfChoreographerFrame)
    private val screenHold = MutableStateFlow(false)
    private val pictureStill = MutableStateFlow(false)
    private var pictureTargetFps: Int? = null
    private var pictureTargetWidth: Int? = null
    private var pictureTargetHeight: Int? = null
    private var pictureTargetHdr10: Boolean = false
    private var dims = false

    init {
        val chip = OverlayLowPowerChipBinding.bind(rootView)
        countdownBannerView = chip.llCountdownBanner
        lowPowerManager =
            LowPowerManager(window).apply {
                views =
                    LowPowerManager.Views(
                        llCountdownBanner = chip.llCountdownBanner,
                        tvCountdownSeconds = chip.tvCountdownSeconds,
                        llStreamingHint = chip.llStreamingHint,
                    )
            }
    }

    val lowPower: StateFlow<LowPowerManager.State> get() = lowPowerManager.state

    /** Enables or disables steady sustained clocks; only full-screen play surfaces opt in (D-82). */
    fun setSustainedPerformance(enabled: Boolean) {
        useSustainedPerformance = enabled
    }

    /**
     * Delegates pointer-capture transitions on [rootView] to a unified host arbiter (e.g.
     * `PointerCaptureArbiter` on `PlaySurfaceActivity`) so DualSense touchpad capture and
     * hardware mouse capture never cancel each other.
     */
    fun setPointerCaptureArbiter(onChange: (() -> Unit)?) {
        padTouchpad.externalCaptureArbiter = onChange
    }

    /** Live DualSense/PS4 touchpad capture requirement for [PointerCaptureArbiter]. */
    fun padTouchpadNeedsCapture(): Boolean = padTouchpad.needsCapture()

    /**
     * Controls whether the UI-thread `Choreographer` ADPF frame loop runs while ADPF is active.
     * On `PlaySurfaceActivity` passive video-only streaming (`PlayControlMode.NONE`), native
     * `adpf_hint.h` on the picture thread already drives ADPF, so pausing the UI-thread loop avoids
     * idle 60–120 Hz main-thread wakeups.
     */
    fun setUiAdpfFrameLoopEnabled(enabled: Boolean) {
        if (uiAdpfFrameLoopEnabled == enabled) return
        uiAdpfFrameLoopEnabled = enabled
        if (enabled) startAdpfFrameLoop() else stopAdpfFrameLoop()
    }

    fun install(notifications: DishNotifications? = null) {
        padTouchpad.install()
        activity.lifecycle.addObserver(padTouchpad)
        if (isTelevision) {
            lowPowerManager.suppressStreamingHint()
        }
        observeScreenHold()
        if (notifications != null) attachNotifications(notifications)
    }

    private fun observeScreenHold() {
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(play.state, screenHold, pictureStill, ::screenPlanFor).collect(::applyScreenPlan)
            }
        }
    }

    private fun attachNotifications(notifications: DishNotifications) {
        val attachment = notifications.attach(activity, rootView)
        // Anchored above the countdown pill during the pre-dim window, so a banner does not draw
        // over "Low power in Ns".
        snackbarAnchorJob =
            lowPowerManager.state
                .onEach { state -> attachment.anchorView = anchorFor(state) }
                .launchIn(activity.lifecycleScope)
        notificationsAttachment = attachment
    }

    private fun anchorFor(state: LowPowerManager.State): View? = if (state == LowPowerManager.State.COUNTDOWN) countdownBannerView else null

    fun cancelDimOnStop() {
        lowPowerManager.cancel()
        performanceHintsApplied = false
        closeAdpfSession()
    }

    fun setDimTimeout(timeout: DimTimeout) {
        lowPowerManager.setInactivityDelayMs(timeout.delayMs)
    }

    fun dimNow() {
        if (isTelevision) return
        lowPowerManager.dimNow()
    }

    fun suppressStreamingPill() {
        lowPowerManager.suppressStreamingHint()
    }

    fun setScreenHold(active: Boolean) {
        screenHold.value = active
    }

    fun setPictureStill(still: Boolean) {
        pictureStill.value = still
    }

    fun setPictureTargetFps(fps: Int?) {
        setPictureTargetMode(width = pictureTargetWidth, height = pictureTargetHeight, fps = fps, hdr10 = pictureTargetHdr10)
    }

    fun setPictureTargetMode(
        width: Int?,
        height: Int?,
        fps: Int?,
        hdr10: Boolean,
    ) {
        val unchanged =
            pictureTargetWidth == width &&
                pictureTargetHeight == height &&
                pictureTargetFps == fps &&
                pictureTargetHdr10 == hdr10
        if (unchanged) return
        pictureTargetWidth = width
        pictureTargetHeight = height
        pictureTargetFps = fps
        pictureTargetHdr10 = hdr10
        updateAdpfTargetDuration(fps)
        if (performanceHintsApplied) applyDisplayModeHint()
    }

    fun clearPictureTargetMode() {
        pictureTargetWidth = null
        pictureTargetHeight = null
        pictureTargetFps = null
        pictureTargetHdr10 = false
        if (window.attributes.preferredDisplayModeId != 0) {
            window.attributes = window.attributes.apply { preferredDisplayModeId = 0 }
        }
    }

    fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!acceptsGamepadKey(event.source, event.deviceId, gamepadRegistry.knownPadIds())) return false
        if (inputTiming.enabled) inputTiming.record(event.deviceId, event.eventTime, SystemClock.uptimeMillis())
        PhysicalSlotNative.processGamepadKeyEvent(
            event.deviceId,
            event.source,
            event.action,
            event.keyCode,
        )
        return true
    }

    fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        // A captured touchpad's fingers come this way too (see PadTouchpadCapture) and are
        // the pad's, never a stick: taken first, before the joystick fold below could read
        // their coordinates as axes.
        if (padTouchpad.onGenericMotionEvent(event)) return true
        val isJoy = isJoystickEvent(event.source) { event.deviceId in gamepadRegistry.knownPadIds() }
        if (shouldRequestUnbufferedJoystick(isJoy, unbufferedJoystickRequested)) {
            unbufferedJoystickRequested = true
            requestUnbufferedJoystickDispatch(event)
        }
        if (isJoy && inputTiming.enabled) inputTiming.record(event.deviceId, event.eventTime, SystemClock.uptimeMillis())
        return isJoy && sendMotionToNative(event)
    }

    // The 250 Hz path. A private, monomorphic call that allocates nothing and reads each axis
    // straight off the event the framework already handed us: nothing here is copied or boxed.
    private fun sendMotionToNative(event: MotionEvent): Boolean =
        PhysicalSlotNative.processGamepadMotionEvent(
            event.deviceId,
            event.source,
            event.action,
            event.getAxisValue(MotionEvent.AXIS_X),
            event.getAxisValue(MotionEvent.AXIS_Y),
            event.getAxisValue(MotionEvent.AXIS_Z),
            event.getAxisValue(MotionEvent.AXIS_RZ),
            event.getAxisValue(MotionEvent.AXIS_RX),
            event.getAxisValue(MotionEvent.AXIS_RY),
            event.getAxisValue(MotionEvent.AXIS_HAT_X),
            event.getAxisValue(MotionEvent.AXIS_HAT_Y),
            event.getAxisValue(MotionEvent.AXIS_LTRIGGER),
            event.getAxisValue(MotionEvent.AXIS_RTRIGGER),
            event.getAxisValue(MotionEvent.AXIS_BRAKE),
            event.getAxisValue(MotionEvent.AXIS_GAS),
        )

    // Read overlayActive BEFORE notifying so a DOWN that dismisses the dim still wins the gate and consumes the rest of the gesture.
    fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val overlayActive = lowPowerManager.state.value == LowPowerManager.State.ACTIVE
        val consume = lowPowerTouchGate.onDispatch(ev.action, overlayActive)
        if (shouldResetInactivity(dims, ev.actionMasked)) {
            lowPowerManager.onUserInteraction()
        }
        return consume
    }

    fun onWindowFocusChanged(
        hasFocus: Boolean,
        preserveWindowFedPads: Boolean = false,
    ) {
        if (hasFocus || !preserveWindowFedPads) {
            padTouchpad.onWindowFocusChanged(hasFocus)
        }
        if (!hasFocus) {
            if (!preserveWindowFedPads) {
                releaseWindowFedPads()
            }
            return
        }
        if (performanceHintsApplied) return
        performanceHintsApplied = true
        applyPerformanceWindowHints()
    }

    // A pad the window feeds goes quiet with the window's focus, so what it held is let go: no
    // button stays down across a shade, a call or a tile. A Direct pad keeps reporting.
    private fun releaseWindowFedPads() {
        for (deviceId in windowFedPadIds(gamepadRegistry.devices.value.keys)) {
            PhysicalSlotNative.releasePhysicalReport(deviceId)
        }
    }

    private fun applyScreenPlan(plan: ScreenPlan) {
        val effective = effectiveScreenPlanFor(plan, isTelevision)
        dims = effective.dims
        if (effective.keepsScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        lowPowerManager.onLockStateChanged(effective.dims, effective.streaming)
    }

    // Joystick MotionEvents are vsync-batched by default; unbuffered dispatch delivers each sample as it lands.
    private fun requestUnbufferedJoystickDispatch(event: MotionEvent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            rootView.requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_JOYSTICK)
        } else {
            rootView.requestUnbufferedDispatch(event)
        }
    }

    private fun applyPerformanceWindowHints() {
        // Adopt ADPF PerformanceHintManager on API 31+ instead of setSustainedPerformanceMode(true),
        // which throttles/caps CPU & GPU clocks on many Android devices (D-101 [P0-A4]).
        if (useSustainedPerformance) startAdpfSession()
        applyDisplayModeHint()
    }

    private fun startAdpfSession() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || adpfSession != null) return
        val manager = activity.getSystemService(PerformanceHintManager::class.java) ?: return
        adpfTargetDurationNs = adpfTargetWorkDurationNsForFps(pictureTargetFps)
        adpfSession =
            runCatching {
                manager.createHintSession(intArrayOf(Process.myTid()), adpfTargetDurationNs)
            }.getOrNull()
        if (adpfSession != null) startAdpfFrameLoop()
    }

    private fun updateAdpfTargetDuration(fps: Int?) {
        val nextNs = adpfTargetWorkDurationNsForFps(fps)
        if (nextNs == adpfTargetDurationNs) return
        adpfTargetDurationNs = nextNs
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            bestEffort { adpfSession?.updateTargetWorkDuration(nextNs) }
        }
    }

    private fun startAdpfFrameLoop() {
        val canRun = useSustainedPerformance && uiAdpfFrameLoopEnabled && adpfSession != null
        if (adpfFrameLoopActive || !canRun) return
        adpfFrameLoopActive = true
        Choreographer.getInstance().postFrameCallback(adpfFrameCallback)
    }

    private fun stopAdpfFrameLoop() {
        if (!adpfFrameLoopActive) return
        adpfFrameLoopActive = false
        Choreographer.getInstance().removeFrameCallback(adpfFrameCallback)
    }

    private fun onAdpfChoreographerFrame(frameTimeNanos: Long) {
        if (!adpfFrameLoopActive) return
        val session = adpfSession
        if (session == null || !useSustainedPerformance) {
            adpfFrameLoopActive = false
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val workNs = computeAdpfWorkDurationNs(frameTimeNanos, System.nanoTime(), adpfTargetDurationNs)
            if (workNs > 0L) bestEffort { session.reportActualWorkDuration(workNs) }
        }
        Choreographer.getInstance().postFrameCallback(adpfFrameCallback)
    }

    private fun closeAdpfSession() {
        stopAdpfFrameLoop()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            bestEffort { adpfSession?.close() }
        }
        adpfSession = null
    }

    private fun applyDisplayModeHint() {
        val display = ContextCompat.getDisplayOrDefault(activity)
        val current = display.mode ?: return
        val modeId =
            preferredDisplayModeIdForFps(
                modes = display.supportedModes.map { it.toInfo() },
                current = current.toInfo(),
                targetFps = pictureTargetFps,
                targetWidth = pictureTargetWidth,
                targetHeight = pictureTargetHeight,
                preferHdr10 = pictureTargetHdr10,
                currentPreferredModeId = window.attributes.preferredDisplayModeId,
            )
        if (window.attributes.preferredDisplayModeId != modeId) {
            window.attributes = window.attributes.apply { preferredDisplayModeId = modeId }
        }
    }

    private fun Display.Mode.toInfo(): DisplayModeInfo {
        val hdr10 =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                Display.HdrCapabilities.HDR_TYPE_HDR10 in supportedHdrTypes ||
                    Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS in supportedHdrTypes
            } else {
                false
            }
        return DisplayModeInfo(modeId, physicalWidth, physicalHeight, refreshRate, hdr10 = hdr10)
    }
}

private class AdpfUiFrameCallback(
    private val onFrame: (Long) -> Unit,
) : Choreographer.FrameCallback {
    override fun doFrame(frameTimeNanos: Long) = onFrame(frameTimeNanos)
}
