// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.runtime

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import androidx.lifecycle.LifecycleOwner
import com.tinkernorth.dish.architecture.abstracts.AbstractController
import com.tinkernorth.dish.composer.WakeState
import com.tinkernorth.dish.composer.WakeStateComposer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WakeStateController
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val composer: WakeStateComposer,
        private val scope: CoroutineScope,
    ) : AbstractController<WakeState>(scope) {
        private val powerManager =
            context.getSystemService(Context.POWER_SERVICE) as PowerManager

        private val wifiManager =
            context.getSystemService(Context.WIFI_SERVICE) as WifiManager

        private val _streamingSlotCount = MutableStateFlow(0)
        val streamingSlotCount: StateFlow<Int> = _streamingSlotCount.asStateFlow()

        // A PC's picture or sound on this device, which holds wake/Wi-Fi locks with no pad at all.
        private val _isViewing = MutableStateFlow(false)
        val isViewing: StateFlow<Boolean> = _isViewing.asStateFlow()

        // Sound taken alone without a picture on this device: starts the mediaPlayback FGS.
        private val _isPlayingSoundAlone = MutableStateFlow(false)
        val isPlayingSoundAlone: StateFlow<Boolean> = _isPlayingSoundAlone.asStateFlow()

        private val _shouldKeepScreenOn = MutableStateFlow(false)
        val shouldKeepScreenOn: StateFlow<Boolean> = _shouldKeepScreenOn.asStateFlow()

        private val lock = Any()
        private var wakeLock: PowerManager.WakeLock? = null
        private var wifiLocks: List<WifiManager.WifiLock> = emptyList()
        private var renewal: Job? = null
        private var awake = false
        private var stopped = false

        override fun upstream(): Flow<WakeState> = composer.state

        // Re-arm the stopped guard under [lock] before the base launches the collector.
        override fun onStarting() {
            synchronized(lock) { stopped = false }
        }

        override fun onStop(owner: LifecycleOwner) {
            synchronized(lock) {
                stopped = true
                awake = false
                release()
            }
            cancelCollection()
            _streamingSlotCount.value = 0
            _isViewing.value = false
            _isPlayingSoundAlone.value = false
            _shouldKeepScreenOn.value = false
        }

        override fun apply(value: WakeState) {
            synchronized(lock) {
                if (stopped) return
                _streamingSlotCount.value = value.streamingSlotCount
                _isViewing.value = value.isViewing
                _isPlayingSoundAlone.value = value.isPlayingSoundAlone
                _shouldKeepScreenOn.value = value.shouldKeepScreenOn
                if (value.keepsAwake == awake) return
                awake = value.keepsAwake
                if (awake) acquire() else release()
            }
        }

        // Call under [lock] only.
        private fun acquire() {
            if (wakeLock?.isHeld == true) return
            wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply(::holdRenewably)
            // Keep the radio out of Wi-Fi power-save so input/rumble packets aren't delayed by PSM wakeups.
            wifiLocks = wifiLockModes(Build.VERSION.SDK_INT).map(::heldWifiLock)
            renewal = scope.launch { renewWhileAwake() }
        }

        // Not reference counted, so a later acquire replaces the timeout instead of stacking on it.
        private fun holdRenewably(held: PowerManager.WakeLock) {
            held.setReferenceCounted(false)
            held.acquire(WAKE_LOCK_TIMEOUT_MS)
        }

        private fun heldWifiLock(mode: Int): WifiManager.WifiLock = wifiManager.createWifiLock(mode, WIFI_LOCK_TAG).apply { acquire() }

        // The timeout is the OS's safety net should this process hang; while it is healthy the
        // lock is renewed well inside it, so a long session has no cliff to fall off.
        private suspend fun renewWhileAwake() {
            while (true) {
                delay(WAKE_LOCK_RENEW_MS)
                synchronized(lock) { wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS) }
            }
        }

        // Call under [lock] only.
        private fun release() {
            renewal?.cancel()
            renewal = null
            wakeLock?.let { if (it.isHeld) it.release() }
            wakeLock = null
            wifiLocks.forEach { if (it.isHeld) it.release() }
            wifiLocks = emptyList()
        }

        private companion object {
            const val WAKE_LOCK_TAG = "Dish::ControllerStream"
            const val WIFI_LOCK_TAG = "Dish::ControllerWifi"
        }
    }

internal const val WAKE_LOCK_RENEW_MS = 5L * 60L * 1000L
internal const val WAKE_LOCK_TIMEOUT_MS = 2L * WAKE_LOCK_RENEW_MS

// The value of WifiManager.WIFI_MODE_FULL_HIGH_PERF: the only full lock mode API 24-28 accept.
// The platform constant is deprecated from API 34, where every full lock is low latency anyway,
// and javac inlines it as this literal in either spelling.
internal const val WIFI_MODE_FULL_HIGH_PERF_LEGACY = 3

// The value of WifiManager.WIFI_MODE_FULL_LOW_LATENCY (API 29), a literal for the same reason: lint
// cannot read an sdkInt parameter as the API gate the platform constant needs.
internal const val WIFI_MODE_FULL_LOW_LATENCY_Q = 4

// Low latency disables Wi-Fi power-save for real-time traffic, but only with the screen on and
// Dish in front. From API 29 to 33 a high-performance lock held beside it covers the rest: the
// screen off, or Dish playing from the background. API 34 folded that lock into the low-latency
// one, and below 29 it is the only full lock there is.
internal fun wifiLockModes(sdkInt: Int): List<Int> =
    when {
        sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> listOf(WIFI_MODE_FULL_LOW_LATENCY_Q)
        sdkInt >= Build.VERSION_CODES.Q -> listOf(WIFI_MODE_FULL_LOW_LATENCY_Q, WIFI_MODE_FULL_HIGH_PERF_LEGACY)
        else -> listOf(WIFI_MODE_FULL_HIGH_PERF_LEGACY)
    }
