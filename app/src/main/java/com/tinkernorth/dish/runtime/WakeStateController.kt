// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.runtime

import android.content.Context
import android.os.Build
import androidx.lifecycle.LifecycleOwner
import com.tinkernorth.dish.architecture.abstracts.AbstractController
import com.tinkernorth.dish.composer.WakeState
import com.tinkernorth.dish.composer.WakeStateComposer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class WakeStateController
    @Inject
    constructor(
        @ApplicationContext context: Context,
        private val composer: WakeStateComposer,
        scope: CoroutineScope,
    ) : AbstractController<WakeState>(scope) {
        private val locks = RadioWakeLockHolder(context, scope, WAKE_LOCK_TAG, WIFI_LOCK_TAG)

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
                locks.release()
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
                if (awake) locks.acquire() else locks.release()
            }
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
