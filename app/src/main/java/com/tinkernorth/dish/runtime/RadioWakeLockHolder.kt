// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.runtime

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class RadioWakeLockHolder(
    private val context: Context,
    private val scope: CoroutineScope,
    private val wakeTag: String,
    private val wifiTag: String,
) {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLocks: List<WifiManager.WifiLock> = emptyList()
    private var renewal: Job? = null

    @Synchronized
    fun acquire() {
        if (wakeLock?.isHeld == true) return
        val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wifi = context.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, wakeTag).apply { setReferenceCounted(false) }
        wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS)
        wifiLocks = wifiLockModes(Build.VERSION.SDK_INT).map { wifi.createWifiLock(it, wifiTag).apply(WifiManager.WifiLock::acquire) }
        renewal = scope.launch { renewLoop() }
    }

    @Synchronized
    fun release() {
        renewal?.cancel()
        renewal = null
        wakeLock?.takeIf(PowerManager.WakeLock::isHeld)?.release()
        wakeLock = null
        wifiLocks.forEach { if (it.isHeld) it.release() }
        wifiLocks = emptyList()
    }

    private suspend fun renewLoop() {
        while (true) {
            delay(WAKE_LOCK_RENEW_MS)
            synchronized(this) { wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS) }
        }
    }
}
