// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.composer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.tinkernorth.dish.DishApplication
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.audio.MicCapturePlan
import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.audio.micIndicatorStateOf
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.system.TileSupport
import com.tinkernorth.dish.source.system.tileSupportFor
import com.tinkernorth.dish.source.usb.UsbController
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import com.tinkernorth.dish.source.usb.UsbUnitKey
import com.tinkernorth.dish.source.usb.directClaimCount
import com.tinkernorth.dish.ui.common.EXTRA_FLOAT_TILE
import com.tinkernorth.dish.ui.main.MainActivity
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import javax.inject.Inject

@AndroidEntryPoint
class StreamingService : Service() {
    @Inject lateinit var play: PlayComposer

    @Inject lateinit var streaming: StreamingLifecycle

    @Inject lateinit var hub: ConnectionCoordinator

    @Inject lateinit var satellite: SatelliteConnectionManager

    @Inject lateinit var btRegistry: BluetoothGamepadRegistry

    @Inject lateinit var usbGamepadManager: UsbGamepadManager

    @Inject lateinit var micCapture: MicCaptureComposer

    @Inject lateinit var micIndicator: MicIndicatorCoordinator

    @Inject lateinit var liveness: StreamingServiceLiveness

    @Inject lateinit var crashReporting: CrashReportingController

    private var observerJob: Job? = null

    // The microphone type bit we last actually asserted. The service type only changes through
    // another startForeground call, so this is what tells us when one is due.
    private var micTypeHeld = false

    override fun onCreate() {
        super.onCreate()
        liveness.markLive()
        ensureChannel()
        // Refused foreground start: the service is already stopping, so don't wire observers that
        // would notify for a service that never entered the foreground.
        if (!startForegroundInitial()) return
        observerJob = observeServiceSnapshot()
    }

    // Held Direct claims keep the service up on their own: nothing streams once streaming has
    // stopped, but a claimed pad still needs this process alive for its eventual device-side
    // restore. Collected in the process scope so a background unplug or release still reaches the
    // stopSelf in refresh.
    private fun observeServiceSnapshot(): Job =
        combine(
            play.state,
            streaming.run,
            hub.connections,
            usbGamepadManager.controllersByUnit,
            micCapture.state,
            ::snapshotOf,
        ).onEach(::refresh)
            .launchIn(processScope())

    private fun snapshotOf(
        state: PlayState,
        run: StreamingRun,
        conns: List<ConnectionSummary>,
        controllers: Map<UsbUnitKey, UsbController>,
        plan: MicCapturePlan,
    ) = StreamingSnapshot(
        streamingSlots = streamingSlotsFor(run, state),
        connections = conns,
        directClaims = controllers.directClaimCount(),
        micArmed = plan.arming,
        micState = micIndicatorStateOf(plan),
        away = awayPlayFor(run, state),
        waitingHost = hostLabelOf(state.waitingForTheLink, hub.bindings.value, conns),
        waitingSlots = waitingSlotsFor(run, state),
    )

    private fun snapshotNow(): StreamingSnapshot =
        snapshotOf(
            play.state.value,
            streaming.run.value,
            hub.connections.value,
            usbGamepadManager.controllersByUnit.value,
            micCapture.state.value,
        )

    override fun onDestroy() {
        observerJob?.cancel()
        observerJob = null
        liveness.markGone()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        for (step in serviceStepsFor(streamingCommandFor(intent?.action))) {
            when (step) {
                ServiceStep.STOP_SESSIONS -> stopAllSessions()
                ServiceStep.RELEASE_DIRECT -> usbGamepadManager.releaseAllDirect()
                ServiceStep.STOP_SELF -> stopSelf()
                ServiceStep.TOGGLE_MIC -> micIndicator.toggleAll()
                ServiceStep.PROMOTE -> startForegroundInitial()
            }
        }
        // START_NOT_STICKY: tightly coupled to process state; an OS-respawned bare service helps nobody.
        return START_NOT_STICKY
    }

    private fun stopAllSessions() {
        val sessions = sessionsToStop(hub.connections.value)
        sessions.satelliteIds.forEach(satellite::disconnect)
        sessions.bluetoothIds.forEach(btRegistry::stop)
    }

    private fun startForegroundInitial(): Boolean {
        val snapshot = snapshotNow()
        return startInForeground(notificationFor(snapshot), snapshot.micArmed)
    }

    private fun refresh(snapshot: StreamingSnapshot) {
        when (refreshActionFor(snapshot, micTypeHeld)) {
            RefreshAction.STOP -> stopSelf()
            RefreshAction.REDECLARE -> startInForeground(notificationFor(snapshot), snapshot.micArmed)
            RefreshAction.NOTIFY -> postNotification(notificationFor(snapshot))
        }
    }

    private fun notificationFor(snapshot: StreamingSnapshot): Notification = build(snapshot)

    private fun postNotification(notification: Notification) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, notification)
    }

    // With no active stream the service is alive only for held Direct claims, so a zero count
    // reads as the claim-hold body rather than "0 streaming". While a microphone is armed the
    // notification also says what it is doing and carries the mute/unmute action, because the
    // shade is the one mic surface that works outside the app.
    private fun bodyFor(snapshot: StreamingSnapshot): String {
        val count = snapshot.streamingSlots
        val streamingTo = primaryLabelFor(snapshot.connections) ?: getString(R.string.satellite_fallback_name)
        val waitingFor = snapshot.waitingHost ?: getString(R.string.satellite_fallback_name)
        return when (streamingBodyKind(count, snapshot.waitingSlots, snapshot.away)) {
            StreamingBodyKind.STREAMING ->
                resources.getQuantityString(R.plurals.streaming_notification_body, count, count, streamingTo)
            StreamingBodyKind.BACKGROUND ->
                resources.getQuantityString(R.plurals.streaming_notification_body_background, count, count, streamingTo)
            StreamingBodyKind.RECONNECTING -> getString(R.string.streaming_notification_body_reconnecting, waitingFor)
            StreamingBodyKind.IDLE_STOPPED ->
                resources.getQuantityString(R.plurals.streaming_notification_body_idle_stopped, IDLE_STOP_MINUTES, IDLE_STOP_MINUTES)
            StreamingBodyKind.USB_HOLD -> getString(R.string.streaming_notification_body_usb_hold)
        }
    }

    private fun tileSupport(): TileSupport =
        tileSupportFor(Build.VERSION.SDK_INT, packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))

    // Opens Dish and asks it to shrink to the tile at once, so background play is back in front
    // of Android without the person's own app being covered.
    private fun floatAction(): NotificationCompat.Action {
        val asATile =
            PendingIntent.getActivity(
                this,
                FLOAT_REQUEST,
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(EXTRA_FLOAT_TILE, true),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        return NotificationCompat.Action
            .Builder(R.drawable.ic_float_tile, getString(R.string.streaming_notification_float), asATile)
            .build()
    }

    private fun build(snapshot: StreamingSnapshot): Notification {
        val micState = snapshot.micState
        val openIntent =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val stopIntent =
            PendingIntent.getService(
                this,
                1,
                Intent(this, StreamingService::class.java).apply { action = ACTION_STOP_ALL },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val builder =
            NotificationCompat
                .Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_dish_connected)
                .setContentTitle(getString(R.string.streaming_notification_title))
                .setContentText(bodyFor(snapshot))
                .setContentIntent(openIntent)
        val micUi = micNotificationUiFor(micState)
        if (micUi != null) {
            // Mute action first, client control before session control: reaching for it is the
            // whole reason the mic rides this notification at all.
            val micIntent =
                PendingIntent.getService(
                    this,
                    2,
                    Intent(this, StreamingService::class.java).apply { action = ACTION_TOGGLE_MIC },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            builder
                .setSubText(getString(micUi.stateRes))
                .addAction(
                    NotificationCompat.Action
                        .Builder(micUi.actionIconRes, getString(micUi.actionRes), micIntent)
                        .build(),
                )
        }
        if (offersTheTileFromTheNotification(snapshot.away, tileSupport())) builder.addAction(floatAction())
        return builder
            .addAction(
                NotificationCompat.Action
                    .Builder(
                        R.drawable.ic_close,
                        getString(R.string.streaming_notification_stop),
                        stopIntent,
                    ).build(),
            ).setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    /**
     * Declare (or re-declare) the foreground state with the types this service is entitled to hold
     * right now.
     *
     * The microphone type is while-in-use: Android 12+ only lets it start while the app is in the
     * foreground, and Android 14+ enforces that with an exception. Every path that arms a
     * microphone here runs from the UI (the binding toggle, its permission prompt, the overlay's
     * mute button), which is what satisfies the rule. A refusal is still reachable when a held
     * Direct claim keeps the service alive in the background and a satellite reconnects there, so
     * a refused microphone type falls back to the type this service can always hold rather than
     * taking the session down with it.
     */
    private fun startInForeground(
        notification: Notification,
        micArmed: Boolean,
    ): Boolean =
        try {
            declareFirstGranted(notification, foregroundDeclarationsFor(micArmed))
            true
        } catch (e: IllegalStateException) {
            // A background-initiated FGS start can be refused on Android 12+; stop instead of crashing.
            Log.w(TAG, "foreground start refused: ${e.message}")
            crashReporting.recordNonFatal(e)
            stopSelf()
            false
        }

    private fun declareFirstGranted(
        notification: Notification,
        declarations: List<ForegroundDeclaration>,
    ) {
        for (declaration in declarations) {
            if (declareForeground(notification, declaration.micArmed)) return
        }
    }

    /** Returns false when the requested type set was denied; throws only for a refused start. */
    private fun declareForeground(
        notification: Notification,
        micArmed: Boolean,
    ): Boolean =
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                foregroundServiceTypesForThisApi(Build.VERSION.SDK_INT, micArmed),
            )
            micTypeHeld = micArmed
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "foreground type (mic=$micArmed) denied: ${e.message}")
            crashReporting.recordNonFatal(e)
            false
        }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel =
            NotificationChannel(
                CHANNEL_ID,
                getString(R.string.streaming_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.streaming_channel_description)
                setShowBadge(false)
            }
        nm.createNotificationChannel(channel)
    }

    private fun processScope(): CoroutineScope {
        val app = applicationContext as DishApplication
        return app.processScope
    }

    companion object {
        const val ACTION_STOP_ALL = "com.tinkernorth.dish.action.STOP_ALL"
        const val ACTION_TOGGLE_MIC = "com.tinkernorth.dish.action.TOGGLE_MIC"
        private const val CHANNEL_ID = "dish.streaming"
        private const val NOTIFICATION_ID = 0x1D15
        private const val FLOAT_REQUEST = 3
        private const val TAG = "StreamingService"
    }
}

/** What one start command asks of the service; every unknown action is a re-assert. */
internal enum class StreamingCommand {
    STOP_ALL,
    TOGGLE_MIC,
    REASSERT,
}

internal fun streamingCommandFor(action: String?): StreamingCommand =
    when (action) {
        StreamingService.ACTION_STOP_ALL -> StreamingCommand.STOP_ALL
        StreamingService.ACTION_TOGGLE_MIC -> StreamingCommand.TOGGLE_MIC
        else -> StreamingCommand.REASSERT
    }

internal enum class ServiceStep {
    STOP_SESSIONS,
    RELEASE_DIRECT,
    STOP_SELF,
    TOGGLE_MIC,
    PROMOTE,
}

internal fun serviceStepsFor(command: StreamingCommand): List<ServiceStep> =
    when (command) {
        StreamingCommand.STOP_ALL -> listOf(ServiceStep.STOP_SESSIONS, ServiceStep.RELEASE_DIRECT, ServiceStep.STOP_SELF)
        // The notification's mute action, so the shade works outside the app: the same
        // all-armed-slots toggle the in-app chip lands. The plan change flows back through
        // the observer, which repaints this notification (and every other mic surface).
        StreamingCommand.TOGGLE_MIC -> listOf(ServiceStep.TOGGLE_MIC)
        StreamingCommand.REASSERT -> listOf(ServiceStep.PROMOTE)
    }

/**
 * The notification's mic line and action for one indicator state, or null for none at all: a
 * session with no armed microphone must not mention one, since a mute control with nothing to
 * mute is exactly the unaccountable-microphone impression the service types work to avoid. The
 * action names what the tap DOES, the subtext what the mic IS, and the icon shows the state the
 * tap leads to.
 */
internal data class MicNotificationUi(
    @param:StringRes val stateRes: Int,
    @param:StringRes val actionRes: Int,
    @param:DrawableRes val actionIconRes: Int,
)

internal fun micNotificationUiFor(state: MicIndicatorState): MicNotificationUi? =
    when (state) {
        MicIndicatorState.HIDDEN -> null
        MicIndicatorState.LIVE ->
            MicNotificationUi(
                stateRes = R.string.mic_state_live,
                actionRes = R.string.mic_action_mute,
                actionIconRes = R.drawable.ic_mic_off,
            )
        MicIndicatorState.MUTED ->
            MicNotificationUi(
                stateRes = R.string.mic_state_muted,
                actionRes = R.string.mic_action_unmute,
                actionIconRes = R.drawable.ic_mic,
            )
    }
