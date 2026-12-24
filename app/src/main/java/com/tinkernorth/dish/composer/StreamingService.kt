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
import com.tinkernorth.dish.di.MainDispatcher
import com.tinkernorth.dish.source.audio.MicCapturePlan
import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.audio.micIndicatorStateOf
import com.tinkernorth.dish.source.notification.NotificationAccessSource
import com.tinkernorth.dish.source.notification.StoppedNotice
import com.tinkernorth.dish.source.system.TileSupport
import com.tinkernorth.dish.source.system.tileSupportFor
import com.tinkernorth.dish.source.usb.UsbController
import com.tinkernorth.dish.source.usb.UsbGamepadManager
import com.tinkernorth.dish.source.usb.UsbUnitKey
import com.tinkernorth.dish.source.usb.directClaimCount
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.plus
import javax.inject.Inject

@AndroidEntryPoint
class StreamingService : Service() {
    @Inject lateinit var play: PlayComposer

    @Inject lateinit var streaming: StreamingLifecycle

    @Inject lateinit var hub: ConnectionCoordinator

    @Inject lateinit var usbGamepadManager: UsbGamepadManager

    @Inject lateinit var micCapture: MicCaptureComposer

    @Inject lateinit var liveness: StreamingServiceLiveness

    @Inject lateinit var crashReporting: CrashReportingController

    @Inject lateinit var notificationAccess: NotificationAccessSource

    @Inject lateinit var stoppedNotice: StoppedNotice

    @Inject lateinit var actions: StreamingActions

    @Inject lateinit var handle: StreamingServiceHandle

    @Inject @MainDispatcher
    lateinit var main: CoroutineDispatcher

    // What the service watches, its snapshot observer: ended when it goes quiet, even when that
    // happens inside the observer's first look, before the launch has returned.
    private val watching = Job()

    // Everything below is read and written on the main thread, the snapshot observer included, so
    // a stop and a post can never cross.

    private var phase = ServicePhase.STARTING

    // The microphone type bit we last actually asserted. The service type only changes through
    // another startForeground call, so this is what tells us when one is due.
    private var micTypeHeld = false

    // When background play began, for the notification's timer; null while there is none.
    private var awaySinceMs: Long? = null

    // What the notification said when a person swiped it away; null while it has not been.
    private var swipedAwaySaying: StreamingBodyKind? = null

    private var cachedTileSupport: TileSupport? = null

    // Into the foreground before anything else on the main thread can reach this service: Stop
    // must never find it still owing Android the foreground start the controller asked for, since
    // Android crashes an app whose service ends before it answers one.
    override fun onCreate() {
        super.onCreate()
        cachedTileSupport =
            tileSupportFor(Build.VERSION.SDK_INT, packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))
        handle.attach(this)
        enterTheForeground()
    }

    // Held Direct claims keep the service up on their own: nothing streams once streaming has
    // stopped, but a claimed pad still needs this process alive for its eventual device-side
    // restore. Collected on the main thread for as long as the service is in the foreground, not
    // while a screen is up, so a background unplug or release still reaches the stop in refresh;
    // the process scope lends it only its error handling. A notification Android would not show
    // is posted again the moment a person allows it: nothing else would put it in the shade until
    // the stream next changed.
    private fun observeServiceSnapshot() {
        combine(
            play.state,
            streaming.run,
            hub.connections,
            usbGamepadManager.controllersByUnit,
            micCapture.state,
            ::snapshotOf,
        ).combine(notificationAccess.state) { snapshot, _ -> snapshot }
            .onEach(::refresh)
            .launchIn(processScope() + main + watching)
    }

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
        viewing = run.running && state.isViewing,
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
        handle.detach(this)
        watching.cancel()
        liveness.markGone()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val command = streamingCommandFor(intent?.action)
        when (serviceAnswerFor(command)) {
            ServiceAnswer.PROMOTE -> reassert()
            ServiceAnswer.HAND_TO_THE_BUTTONS -> actions.handle(command)
        }
        // START_NOT_STICKY: tightly coupled to process state; an OS-respawned bare service helps nobody.
        return START_NOT_STICKY
    }

    // A refused declaration has already ended the service.
    private fun enterTheForeground() {
        if (!declare(snapshotNow())) return
        phase = servicePhaseAfter(phase, ServiceEvent.PROMOTED)
        liveness.markLive()
        observeServiceSnapshot()
    }

    // The controller's start, answered again while the service is in the foreground, as every
    // startForegroundService is owed; a stopping service has nothing left to declare.
    private fun reassert() {
        if (postsIn(phase)) declare(snapshotNow())
    }

    // Stop's first step for the service, and its own end: nothing is posted after this, and the
    // notification goes now, on purpose, not whenever Android tears the service down.
    internal fun quiet() {
        phase = servicePhaseAfter(phase, ServiceEvent.STOP)
        watching.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    internal fun letGo() = stopSelf()

    internal fun noteDismissal() {
        if (postsIn(phase)) swipedAwaySaying = noticeFor(snapshotNow()).kind
    }

    private fun refresh(snapshot: StreamingSnapshot) {
        if (!postsIn(phase)) return
        when (refreshActionFor(snapshot, micTypeHeld)) {
            RefreshAction.STOP -> stopSayingWhy(snapshot)
            RefreshAction.REDECLARE -> declare(snapshot)
            RefreshAction.NOTIFY -> postUnlessSwipedAway(snapshot)
        }
    }

    // Declaring the foreground state shows the notification whatever was swiped before. A refused
    // declaration ends the service the way Stop does, so nothing it posted before outlives it.
    private fun declare(snapshot: StreamingSnapshot): Boolean {
        swipedAwaySaying = null
        val declared = startInForeground(notificationFor(snapshot), snapshot.micArmed)
        if (!declared) {
            quiet()
            letGo()
        }
        return declared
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
        quiet()
        letGo()
    }

    private fun notificationFor(snapshot: StreamingSnapshot): Notification = streamingNotification(this, snapshot, noticeFor(snapshot))

    private fun noticeFor(snapshot: StreamingSnapshot): StreamingNotice {
        awaySinceMs = awaySinceAfter(awaySinceMs, snapshot.away, System.currentTimeMillis())
        return streamingNoticeFor(snapshot, tileSupport(), awaySinceMs)
    }

    private fun tileSupport(): TileSupport =
        cachedTileSupport
            ?: tileSupportFor(Build.VERSION.SDK_INT, packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))
                .also { cachedTileSupport = it }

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
            // A background-initiated FGS start can be refused on Android 12+; the service ends
            // instead of crashing.
            Log.w(TAG, "foreground start refused: ${e.message}")
            crashReporting.recordNonFatal(e)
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

// What the service does with a start: the controller's plain start asks it into the foreground; a
// button's action, from an older build's notification, goes where the buttons' broadcasts go.
internal enum class ServiceAnswer { PROMOTE, HAND_TO_THE_BUTTONS }

internal fun serviceAnswerFor(command: StreamingCommand): ServiceAnswer =
    when (command) {
        StreamingCommand.REASSERT -> ServiceAnswer.PROMOTE
        StreamingCommand.STOP_ALL, StreamingCommand.TOGGLE_MIC, StreamingCommand.NOTE_DISMISSAL -> ServiceAnswer.HAND_TO_THE_BUTTONS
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
