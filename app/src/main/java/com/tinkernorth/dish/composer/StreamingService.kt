// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.composer

import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.app.ServiceCompat
import com.tinkernorth.dish.DishApplication
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.audio.MicCapturePlan
import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.audio.micIndicatorStateOf
import com.tinkernorth.dish.source.bluetooth.BluetoothGamepadRegistry
import com.tinkernorth.dish.source.connection.SatelliteConnectionManager
import com.tinkernorth.dish.source.notification.NotificationAccessSource
import com.tinkernorth.dish.source.notification.StoppedNotice
import com.tinkernorth.dish.source.system.TileSupport
import com.tinkernorth.dish.source.system.tileSupportFor
import com.tinkernorth.dish.source.usb.UsbController
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import com.tinkernorth.dish.source.usb.UsbUnitKey
import com.tinkernorth.dish.source.usb.directClaimCount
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

    @Inject lateinit var notificationAccess: NotificationAccessSource

    @Inject lateinit var stoppedNotice: StoppedNotice

    private var observerJob: Job? = null

    // The three below are written by the snapshot observer, which runs on the process scope, and
    // by a start command, which arrives on the main thread.

    // The microphone type bit we last actually asserted. The service type only changes through
    // another startForeground call, so this is what tells us when one is due.
    @Volatile private var micTypeHeld = false

    // When background play began, for the notification's timer; null while there is none.
    @Volatile private var awaySinceMs: Long? = null

    // What the notification said when a person swiped it away; null while it has not been.
    @Volatile private var swipedAwaySaying: StreamingBodyKind? = null

    override fun onCreate() {
        super.onCreate()
        liveness.markLive()
        // Refused foreground start: the service is already stopping, so don't wire observers that
        // would notify for a service that never entered the foreground.
        if (!startForegroundInitial()) return
        observerJob = observeServiceSnapshot()
    }

    // Held Direct claims keep the service up on their own: nothing streams once streaming has
    // stopped, but a claimed pad still needs this process alive for its eventual device-side
    // restore. Collected in the process scope so a background unplug or release still reaches the
    // stopSelf in refresh. A notification Android would not show is posted again the moment a
    // person allows it: nothing else would put it in the shade until the stream next changed.
    private fun observeServiceSnapshot(): Job =
        combine(
            play.state,
            streaming.run,
            hub.connections,
            usbGamepadManager.controllersByUnit,
            micCapture.state,
            ::snapshotOf,
        ).combine(notificationAccess.state) { snapshot, _ -> snapshot }
            .onEach(::refresh)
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
                ServiceStep.REMEMBER_DISMISSAL -> swipedAwaySaying = noticeFor(snapshotNow()).kind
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

    private fun startForegroundInitial(): Boolean = declare(snapshotNow())

    private fun refresh(snapshot: StreamingSnapshot) {
        when (refreshActionFor(snapshot, micTypeHeld)) {
            RefreshAction.STOP -> stopSayingWhy(snapshot)
            RefreshAction.REDECLARE -> declare(snapshot)
            RefreshAction.NOTIFY -> postUnlessSwipedAway(snapshot)
        }
    }

    // Declaring the foreground state shows the notification whatever was swiped before.
    private fun declare(snapshot: StreamingSnapshot): Boolean {
        swipedAwaySaying = null
        return startInForeground(notificationFor(snapshot), snapshot.micArmed)
    }

    private fun postUnlessSwipedAway(snapshot: StreamingSnapshot) {
        val notice = noticeFor(snapshot)
        if (!postsAfterDismissal(swipedAwaySaying, notice.kind)) return
        swipedAwaySaying = null
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(STREAMING_NOTIFICATION_ID, streamingNotification(this, snapshot, notice))
    }

    private fun stopSayingWhy(snapshot: StreamingSnapshot) {
        if (leavesAStoppedNotice(snapshot)) stoppedNotice.post()
        stopSelf()
    }

    private fun notificationFor(snapshot: StreamingSnapshot): Notification = streamingNotification(this, snapshot, noticeFor(snapshot))

    private fun noticeFor(snapshot: StreamingSnapshot): StreamingNotice {
        awaySinceMs = awaySinceAfter(awaySinceMs, snapshot.away, System.currentTimeMillis())
        return streamingNoticeFor(snapshot, tileSupport(), awaySinceMs)
    }

    private fun tileSupport(): TileSupport =
        tileSupportFor(Build.VERSION.SDK_INT, packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))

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
                STREAMING_NOTIFICATION_ID,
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

    private fun processScope(): CoroutineScope {
        val app = applicationContext as DishApplication
        return app.processScope
    }

    companion object {
        const val ACTION_STOP_ALL = "com.tinkernorth.dish.action.STOP_ALL"
        const val ACTION_TOGGLE_MIC = "com.tinkernorth.dish.action.TOGGLE_MIC"
        const val ACTION_NOTICE_DISMISSED = "com.tinkernorth.dish.action.NOTICE_DISMISSED"
        private const val TAG = "StreamingService"
    }
}

/** What one start command asks of the service; every unknown action is a re-assert. */
internal enum class StreamingCommand {
    STOP_ALL,
    TOGGLE_MIC,
    NOTE_DISMISSAL,
    REASSERT,
}

internal fun streamingCommandFor(action: String?): StreamingCommand =
    when (action) {
        StreamingService.ACTION_STOP_ALL -> StreamingCommand.STOP_ALL
        StreamingService.ACTION_TOGGLE_MIC -> StreamingCommand.TOGGLE_MIC
        StreamingService.ACTION_NOTICE_DISMISSED -> StreamingCommand.NOTE_DISMISSAL
        else -> StreamingCommand.REASSERT
    }

internal enum class ServiceStep {
    STOP_SESSIONS,
    RELEASE_DIRECT,
    STOP_SELF,
    TOGGLE_MIC,
    PROMOTE,
    REMEMBER_DISMISSAL,
}

internal fun serviceStepsFor(command: StreamingCommand): List<ServiceStep> =
    when (command) {
        StreamingCommand.STOP_ALL -> listOf(ServiceStep.STOP_SESSIONS, ServiceStep.RELEASE_DIRECT, ServiceStep.STOP_SELF)
        // The notification's mute action, so the shade works outside the app: the same
        // all-armed-slots toggle the in-app chip lands. The plan change flows back through
        // the observer, which repaints this notification (and every other mic surface).
        StreamingCommand.TOGGLE_MIC -> listOf(ServiceStep.TOGGLE_MIC)
        // A person swiped the notification away. Nothing stops and nothing is posted: the service
        // only remembers what it said, so it does not post the same thing back at them.
        StreamingCommand.NOTE_DISMISSAL -> listOf(ServiceStep.REMEMBER_DISMISSAL)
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
