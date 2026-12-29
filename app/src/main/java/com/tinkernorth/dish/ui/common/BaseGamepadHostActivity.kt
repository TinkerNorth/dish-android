// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.common

import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.viewbinding.ViewBinding
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.MicIndicatorCoordinator
import com.tinkernorth.dish.composer.PhysicalReachabilityComposer
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.databinding.ScreenScaffoldBinding
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.overlay.GamepadActivityHost
import com.tinkernorth.dish.source.inputrate.FrameworkInputTimingStore
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.store.DimTimeoutStore
import javax.inject.Inject

// The rootView passed to installGamepadHost must include @layout/overlay_low_power_chip,
// @layout/overlay_mic_chip and @layout/overlay_stream_tile; setScaffoldContent provides them
// via @layout/screen_scaffold so standard screens carry no chrome of their own.
abstract class BaseGamepadHostActivity : AppCompatActivity() {
    @Inject lateinit var gamepadRegistry: PhysicalGamepadRegistry

    @Inject lateinit var notifications: DishNotifications

    @Inject lateinit var lowPowerDims: LowPowerDims

    @Inject lateinit var micIndicator: MicIndicatorCoordinator

    @Inject lateinit var inputTiming: FrameworkInputTimingStore

    @Inject lateinit var reachability: PhysicalReachabilityComposer

    @Inject lateinit var capabilityComposer: CapabilityComposer

    @Inject lateinit var play: PlayComposer

    @Inject lateinit var streamTiles: StreamTiles

    @Inject lateinit var notificationsOffers: NotificationsOffers

    @Inject lateinit var dimTimeoutStore: DimTimeoutStore

    private var gamepadHost: GamepadActivityHost? = null

    // The app-wide mic chip rides the same scaffolding as the low-power chrome, so a hot (or
    // muted) microphone is visible and reachable on every screen. Only the gamepad overlay opts
    // out: its pad already carries the mute pill, and a floating tap target over a full-screen
    // control surface would steal pad touches.
    protected open val showsMicChip: Boolean get() = true

    protected open val showsStreamingPill: Boolean get() = true

    protected open val holdsScreenAwake: Boolean get() = false

    protected open val useSustainedPerformance: Boolean get() = false

    protected fun installGamepadHost(rootView: View) {
        gamepadHost =
            attachGamepadHost(
                rootView,
                play,
                gamepadRegistry,
                notifications,
                lowPowerDims,
                if (showsMicChip) micIndicator else null,
                inputTiming,
                reachability,
                capabilityComposer,
            ).also { host ->
                if (!showsStreamingPill) host.suppressStreamingPill()
                host.setScreenHold(holdsScreenAwake)
                host.setSustainedPerformance(useSustainedPerformance)
                observeWhileStarted(dimTimeoutStore.state, host::setDimTimeout)
            }
        streamTiles.attach(this, rootView)
        notificationsOffers.attach(this)
    }

    protected fun triggerDimNow() {
        gamepadHost?.dimNow()
    }

    protected fun setPictureStill(still: Boolean) {
        gamepadHost?.setPictureStill(still)
    }

    protected fun setPictureTargetFps(fps: Int?) {
        gamepadHost?.setPictureTargetFps(fps)
    }

    protected fun setPictureTargetMode(
        width: Int?,
        height: Int?,
        fps: Int?,
        hdr10: Boolean,
    ) {
        gamepadHost?.setPictureTargetMode(width, height, fps, hdr10)
    }

    protected fun clearPictureTargetMode() {
        gamepadHost?.clearPictureTargetMode()
    }

    protected fun setPointerCaptureArbiter(onChange: (() -> Unit)?) {
        gamepadHost?.setPointerCaptureArbiter(onChange)
    }

    protected fun padTouchpadNeedsCapture(): Boolean = gamepadHost?.padTouchpadNeedsCapture() == true

    protected fun setUiAdpfFrameLoopEnabled(enabled: Boolean) {
        gamepadHost?.setUiAdpfFrameLoopEnabled(enabled)
    }

    protected fun openExternalUrl(url: String) = openExternalLink(url, notifications)

    protected fun openExternalUrl(
        url: String,
        title: String,
    ) = openExternalLink(url, notifications, title = title)

    protected fun <B : ViewBinding> setScaffoldContent(inflate: (LayoutInflater, ViewGroup, Boolean) -> B): B {
        val scaffold = ScreenScaffoldBinding.inflate(layoutInflater)
        setContentView(scaffold.root)
        val content = inflate(layoutInflater, scaffold.screenContent, true)
        installGamepadHost(scaffold.root)
        applyDishSystemBars(scaffold.root)
        applyDishActivityTransitions()
        return content
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = gamepadHost?.dispatchKeyEvent(event) == true || super.dispatchKeyEvent(event)

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean =
        gamepadHost?.dispatchGenericMotionEvent(event) == true || super.dispatchGenericMotionEvent(event)

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean = gamepadHost?.dispatchTouchEvent(ev) == true || super.dispatchTouchEvent(ev)

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        gamepadHost?.onWindowFocusChanged(hasFocus)
    }

    override fun onStop() {
        super.onStop()
        gamepadHost?.cancelDimOnStop()
    }
}
