// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.runtime

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.MoonlightServiceBody
import com.tinkernorth.dish.composer.moonlightServiceBodyFor
import com.tinkernorth.dish.di.MainDispatcher
import com.tinkernorth.dish.source.connection.moonlight.MoonlightConnectionManager
import com.tinkernorth.dish.source.notification.MOONLIGHT_CHANNEL
import com.tinkernorth.dish.source.notification.MOONLIGHT_NOTIFICATION_ID
import com.tinkernorth.dish.source.notification.openDishAsItWasLeft
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.plus
import javax.inject.Inject

/**
 * Keeps a Moonlight session alive for as long as a binding points at it.
 *
 * The satellite path's [StreamingService] is scoped to the app being in the
 * foreground, because there the phone IS the pad and a dark screen means nobody
 * is playing. A Moonlight session is the opposite: the binding owns a long-lived
 * stream to a PC, the user puts the phone down, and without a foreground service
 * the idle network restrictions cut the socket about forty seconds later and the
 * host times the session out. So this one follows the session, not the app: it
 * holds the partial wake lock the control pump needs to keep ticking with the
 * screen off, and the low-latency Wi-Fi lock the input packets need.
 */
@AndroidEntryPoint
class MoonlightSessionService : Service() {
    @Inject lateinit var moonlight: MoonlightConnectionManager

    @Inject lateinit var hub: ConnectionCoordinator

    @Inject lateinit var rumbleLifecycle: RumbleLifecycleController

    @Inject @MainDispatcher
    lateinit var main: CoroutineDispatcher

    @Inject lateinit var processScope: CoroutineScope

    private var observerJob: Job? = null
    private var locks: RadioWakeLockHolder? = null

    override fun onCreate() {
        super.onCreate()
        if (!startForegroundInitial()) return
        acquireLocks()
        observerJob =
            moonlight.sessionHostIds
                .onEach(::refresh)
                .launchIn(processScope + main)
    }

    // Android took the service's notification down when it was told to stop. One this posted since then
    // is nobody's, and nothing else would take it down.
    override fun onDestroy() {
        rumbleLifecycle.onMoonlightServiceStopped()
        observerJob?.cancel()
        observerJob = null
        notificationManager().cancel(MOONLIGHT_NOTIFICATION_ID)
        releaseLocks()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        rumbleLifecycle.onMoonlightServiceStopped()
        super.onTaskRemoved(rootIntent)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        // A repeat startForegroundService against a live service obliges another
        // startForeground call; here it just refreshes the notification.
        if (observerJob != null) startForegroundInitial()
        return START_NOT_STICKY
    }

    private fun startForegroundInitial(): Boolean = startInForeground(build(moonlight.sessionHostIds.value))

    private fun refresh(hostIds: Set<String>) {
        notificationManager().notify(MOONLIGHT_NOTIFICATION_ID, build(hostIds))
    }

    private fun notificationManager(): NotificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun bodyFor(hostIds: Set<String>): String {
        val primary = hostIds.firstOrNull()
        val label = primary?.let { hub.summary(it)?.label }
        val pads = primary?.let { moonlight.get(it)?.padCount } ?: 0
        return when (val body = moonlightServiceBodyFor(label, pads)) {
            MoonlightServiceBody.Idle -> getString(R.string.ml_service_body_idle)
            is MoonlightServiceBody.Starting -> getString(R.string.ml_service_body_starting, body.hostLabel)
            is MoonlightServiceBody.Pads ->
                resources.getQuantityString(R.plurals.ml_service_body, body.padCount, body.padCount, body.hostLabel)
        }
    }

    private fun build(hostIds: Set<String>): Notification {
        val openIntent = openDishAsItWasLeft(this, OPEN_REQUEST)
        val body = bodyFor(hostIds)
        return NotificationCompat
            .Builder(this, MOONLIGHT_CHANNEL)
            .setSmallIcon(R.drawable.ic_dish_connected)
            .setContentTitle(getString(R.string.ml_service_title))
            .setContentText(body)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun startInForeground(notification: Notification): Boolean {
        val candidates = moonlightForegroundTypesFor(Build.VERSION.SDK_INT)
        val started =
            tryStartMoonlightForeground(candidates) { fgsType ->
                declareMoonlightForeground(notification, fgsType)
            }
        if (!started) {
            stopSelf()
        }
        return started
    }

    private fun declareMoonlightForeground(
        notification: Notification,
        fgsType: Int,
    ): Boolean =
        try {
            ServiceCompat.startForeground(this, MOONLIGHT_NOTIFICATION_ID, notification, fgsType)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "foreground type ($fgsType) denied: ${e.message}")
            false
        } catch (e: IllegalStateException) {
            Log.w(TAG, "foreground start refused ($fgsType): ${e.message}")
            false
        }

    // The foreground service exempts the process from the idle network restrictions
    // that were killing the socket; the renewable wake lock keeps the control pump and
    // media pings alive past 6-hour marathon sessions once the screen is off.
    private fun acquireLocks() {
        locks = RadioWakeLockHolder(applicationContext, processScope, WAKE_LOCK_TAG, WIFI_LOCK_TAG).also(RadioWakeLockHolder::acquire)
    }

    private fun releaseLocks() {
        locks?.release()
        locks = null
    }

    companion object {
        private const val OPEN_REQUEST = 7
        private const val TAG = "MoonlightSessionService"
        private const val WAKE_LOCK_TAG = "Dish::MoonlightSession"
        private const val WIFI_LOCK_TAG = "Dish::MoonlightWifi"
    }
}

/**
 * Ordered foreground service types for [MoonlightSessionService] (AND-P0-4): prefers
 * `CONNECTED_DEVICE`, falling back to `MEDIA_PLAYBACK` on Android 14+ when `BLUETOOTH_CONNECT`
 * is denied rather than crashing with `SecurityException`.
 */
internal fun moonlightForegroundTypesFor(sdkInt: Int): List<Int> =
    if (sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        listOf(FOREGROUND_TYPE_CONNECTED_DEVICE, FOREGROUND_TYPE_MEDIA_PLAYBACK)
    } else {
        listOf(FOREGROUND_TYPE_NONE)
    }

internal inline fun tryStartMoonlightForeground(
    candidates: List<Int>,
    declare: (Int) -> Boolean,
): Boolean {
    for (candidate in candidates) {
        if (declare(candidate)) return true
    }
    return false
}
