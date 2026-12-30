// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.runtime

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
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.MicCaptureComposer
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.composer.PlayState
import com.tinkernorth.dish.composer.ServiceEvent
import com.tinkernorth.dish.composer.ServicePhase
import com.tinkernorth.dish.composer.SoundAloneState
import com.tinkernorth.dish.composer.StreamingRun
import com.tinkernorth.dish.composer.StreamingServiceLiveness
import com.tinkernorth.dish.composer.hostLabelOf
import com.tinkernorth.dish.composer.postsIn
import com.tinkernorth.dish.composer.servicePhaseAfter
import com.tinkernorth.dish.di.MainDispatcher
import com.tinkernorth.dish.source.audio.MicCapturePlan
import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.audio.micIndicatorStateOf
import com.tinkernorth.dish.source.notification.NotificationAccess
import com.tinkernorth.dish.source.notification.NotificationAccessSource
import com.tinkernorth.dish.source.notification.SOUND_NOTIFICATION_ID
import com.tinkernorth.dish.source.notification.STREAMING_NOTIFICATION_ID
import com.tinkernorth.dish.source.notification.StoppedNotice
import com.tinkernorth.dish.source.system.TileSupport
import com.tinkernorth.dish.source.system.isTelevision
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

    @Inject lateinit var soundAlone: SoundAloneCoordinator

    @Inject lateinit var liveness: StreamingServiceLiveness

    @Inject lateinit var crashReporting: CrashReportingController

    @Inject lateinit var notificationAccess: NotificationAccessSource

    @Inject lateinit var stoppedNotice: StoppedNotice

    @Inject lateinit var actions: StreamingActions

    @Inject lateinit var handle: StreamingServiceHandle

    @Inject @MainDispatcher
    lateinit var main: CoroutineDispatcher

    @Inject lateinit var processScope: CoroutineScope

    private val watching = Job()

    // Main-thread only state.
    private var phase = ServicePhase.STARTING
    private var declaredMode = ForegroundMode.None
    private var foregroundNotificationId: Int? = null
    private var awaySinceMs: Long? = null
    private var swipedAwaySaying: StreamingBodyKind? = null
    private var cachedTileSupport: TileSupport? = null
    private var lastPostedControllerKey: PostedControllerKey? = null
    private var lastPostedSoundKey: Pair<SoundAloneState, NotificationAccess>? = null
    private var lastNotificationAccess: NotificationAccess = NotificationAccess.ALLOWED

    override fun onCreate() {
        super.onCreate()
        if (isTelevision()) {
            stopSelf()
            return
        }
        cachedTileSupport =
            tileSupportFor(Build.VERSION.SDK_INT, packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))
        handle.attach(this)
        enterTheForeground()
    }

    private fun observeServiceSnapshot() {
        combine(
            play.state,
            streaming.run,
            hub.connections,
            usbGamepadManager.controllersByUnit,
            micCapture.state,
            ::baseSnapshotOf,
        ).combine(soundAlone.state) { base, sound -> base.copy(soundAlone = sound) }
            .combine(notificationAccess.state, ::noteNotificationAccess)
            .onEach(::refresh)
            .launchIn(processScope + main + watching)
    }

    private fun noteNotificationAccess(
        snapshot: StreamingSnapshot,
        access: NotificationAccess,
    ): StreamingSnapshot {
        lastNotificationAccess = access
        return snapshot
    }

    private fun baseSnapshotOf(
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
        baseSnapshotOf(
            play.state.value,
            streaming.run.value,
            hub.connections.value,
            usbGamepadManager.controllersByUnit.value,
            micCapture.state.value,
        ).copy(soundAlone = soundAlone.state.value)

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
        return START_NOT_STICKY
    }

    private fun enterTheForeground() {
        if (!declare(snapshotNow())) return
        phase = servicePhaseAfter(phase, ServiceEvent.PROMOTED)
        liveness.markLive()
        observeServiceSnapshot()
    }

    private fun reassert() {
        if (postsIn(phase)) declare(snapshotNow())
    }

    internal fun quiet() {
        phase = servicePhaseAfter(phase, ServiceEvent.STOP)
        watching.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        val nm = notificationManager()
        nm.cancel(STREAMING_NOTIFICATION_ID)
        if (soundAlone.state.value == SoundAloneState.Hidden) {
            nm.cancelSound()
        }
        foregroundNotificationId = null
        declaredMode = ForegroundMode.None
        lastPostedControllerKey = null
        lastPostedSoundKey = null
    }

    internal fun letGo() = stopSelf()

    internal fun noteDismissal() {
        if (postsIn(phase)) {
            swipedAwaySaying = noticeFor(snapshotNow()).kind
            lastPostedControllerKey = null
        }
    }

    private fun refresh(snapshot: StreamingSnapshot) {
        if (!postsIn(phase)) return
        when (refreshActionFor(snapshot, declaredMode)) {
            RefreshAction.STOP -> stopSayingWhy(snapshot)
            RefreshAction.REDECLARE -> declare(snapshot)
            RefreshAction.NOTIFY -> postUnlessSwipedAway(snapshot)
        }
    }

    private fun declare(snapshot: StreamingSnapshot): Boolean {
        swipedAwaySaying = null
        lastPostedControllerKey = null
        lastPostedSoundKey = null
        val effective = effectiveForegroundModeFor(snapshot)
        val token = soundAlone.syncSessionToken(snapshot.soundAlone)
        val foregroundId = if (effective.controllers) STREAMING_NOTIFICATION_ID else SOUND_NOTIFICATION_ID
        val controllerNotice = if (effective.controllers) noticeFor(snapshot) else null
        val primaryNotification =
            if (controllerNotice != null) {
                streamingNotification(this, snapshot, controllerNotice)
            } else {
                soundNotification(this, snapshot.soundAlone, token)
            }
        val declared = startInForeground(foregroundId, primaryNotification, effective)
        if (!declared) {
            quiet()
            letGo()
            return false
        }
        if (controllerNotice != null) {
            lastPostedControllerKey = controllerKeyFor(snapshot, controllerNotice)
        } else {
            lastPostedSoundKey = snapshot.soundAlone to lastNotificationAccess
        }
        reconcileSecondaryNotifications(snapshot, foregroundId, token)
        return true
    }

    private fun reconcileSecondaryNotifications(
        snapshot: StreamingSnapshot,
        foregroundId: Int,
        token: android.media.session.MediaSession.Token?,
    ) {
        val nm = notificationManager()
        if (foregroundId != STREAMING_NOTIFICATION_ID) {
            nm.cancel(STREAMING_NOTIFICATION_ID)
            lastPostedControllerKey = null
        }
        if (foregroundId == SOUND_NOTIFICATION_ID) {
            nm.cancel(POSTED_SOUND_TAG, SOUND_NOTIFICATION_ID)
            return
        }
        when (snapshot.soundAlone) {
            SoundAloneState.Hidden -> {
                nm.cancelSound()
                lastPostedSoundKey = null
            }
            is SoundAloneState.Playing,
            is SoundAloneState.Paused,
            -> {
                nm.postSound(soundNotification(this, snapshot.soundAlone, token))
                lastPostedSoundKey = snapshot.soundAlone to lastNotificationAccess
            }
        }
    }

    private fun postUnlessSwipedAway(snapshot: StreamingSnapshot) {
        val nm = notificationManager()
        val token = soundAlone.syncSessionToken(snapshot.soundAlone)
        if (snapshot.hasControllerWork) {
            val notice = noticeFor(snapshot)
            val key = controllerKeyFor(snapshot, notice)
            if (postsAfterDismissal(swipedAwaySaying, notice.kind) && key != lastPostedControllerKey) {
                swipedAwaySaying = null
                lastPostedControllerKey = key
                nm.notify(STREAMING_NOTIFICATION_ID, streamingNotification(this, snapshot, notice))
            }
        }
        when (snapshot.soundAlone) {
            SoundAloneState.Hidden -> {
                if (lastPostedSoundKey != null) {
                    nm.cancelSound()
                    lastPostedSoundKey = null
                }
            }
            is SoundAloneState.Playing,
            is SoundAloneState.Paused,
            -> {
                val soundKey = snapshot.soundAlone to lastNotificationAccess
                if (soundKey != lastPostedSoundKey) {
                    lastPostedSoundKey = soundKey
                    val notification = soundNotification(this, snapshot.soundAlone, token)
                    if (soundIsTheServices()) nm.notify(SOUND_NOTIFICATION_ID, notification) else nm.postSound(notification)
                }
            }
        }
    }

    private fun controllerKeyFor(
        snapshot: StreamingSnapshot,
        notice: StreamingNotice,
    ): PostedControllerKey =
        PostedControllerKey(
            notice = notice,
            streamingSlots = snapshot.streamingSlots,
            waitingSlots = snapshot.waitingSlots,
            primaryLabel = primaryLabelFor(snapshot.connections),
            waitingHost = snapshot.waitingHost,
            micState = snapshot.micState,
            access = lastNotificationAccess,
        )

    private fun stopSayingWhy(snapshot: StreamingSnapshot) {
        if (leavesAStoppedNotice(snapshot)) stoppedNotice.post()
        val paused = snapshot.soundAlone as? SoundAloneState.Paused
        if (paused != null) {
            detachForPausedSound(paused)
        } else {
            quiet()
        }
        letGo()
    }

    private fun detachForPausedSound(paused: SoundAloneState.Paused) {
        phase = servicePhaseAfter(phase, ServiceEvent.STOP)
        watching.cancel()
        val nm = notificationManager()
        val notification = soundNotification(this, paused, soundAlone.syncSessionToken(paused))
        // Letting go of its notification, Android posts it once more: by then it has to be the paused one.
        val staysTheServices = soundIsTheServices() && startInForeground(SOUND_NOTIFICATION_ID, notification, declaredMode)
        if (staysTheServices) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
        } else {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            nm.postSound(notification)
        }
        nm.cancel(STREAMING_NOTIFICATION_ID)
        foregroundNotificationId = null
        declaredMode = ForegroundMode.None
        lastPostedControllerKey = null
        lastPostedSoundKey = null
    }

    private fun soundIsTheServices(): Boolean = foregroundNotificationId == SOUND_NOTIFICATION_ID

    private fun noticeFor(snapshot: StreamingSnapshot): StreamingNotice {
        awaySinceMs = awaySinceAfter(awaySinceMs, snapshot.away, System.currentTimeMillis())
        return streamingNoticeFor(snapshot, tileSupport(), awaySinceMs)
    }

    private fun tileSupport(): TileSupport =
        cachedTileSupport
            ?: tileSupportFor(Build.VERSION.SDK_INT, packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))
                .also { cachedTileSupport = it }

    private fun startInForeground(
        notificationId: Int,
        notification: Notification,
        desired: ForegroundMode,
    ): Boolean =
        try {
            tryDeclareFirstGranted(foregroundModesFor(desired)) { mode ->
                declareForeground(notificationId, notification, mode)
            }
        } catch (e: IllegalStateException) {
            Log.w(TAG, "foreground start refused: ${e.message}")
            crashReporting.recordNonFatal(e)
            false
        }

    private fun declareForeground(
        notificationId: Int,
        notification: Notification,
        mode: ForegroundMode,
    ): Boolean =
        try {
            ServiceCompat.startForeground(
                this,
                notificationId,
                notification,
                foregroundServiceTypesForThisApi(Build.VERSION.SDK_INT, mode),
            )
            foregroundNotificationId = notificationId
            declaredMode = mode
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "foreground type ($mode) denied: ${e.message}")
            crashReporting.recordNonFatal(e)
            false
        }

    private fun notificationManager(): NotificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    companion object {
        const val ACTION_STOP_ALL = "com.tinkernorth.dish.action.STOP_ALL"
        const val ACTION_TOGGLE_MIC = "com.tinkernorth.dish.action.TOGGLE_MIC"
        const val ACTION_NOTICE_DISMISSED = "com.tinkernorth.dish.action.NOTICE_DISMISSED"
        const val ACTION_TOGGLE_SOUND_PLAY_PAUSE = "com.tinkernorth.dish.action.TOGGLE_SOUND_PLAY_PAUSE"
        const val ACTION_STOP_SOUND = "com.tinkernorth.dish.action.STOP_SOUND"
        const val ACTION_DISMISS_PAUSED_SOUND = "com.tinkernorth.dish.action.DISMISS_PAUSED_SOUND"
        private const val TAG = "StreamingService"
    }
}

private data class PostedControllerKey(
    val notice: StreamingNotice,
    val streamingSlots: Int,
    val waitingSlots: Int,
    val primaryLabel: String?,
    val waitingHost: String?,
    val micState: MicIndicatorState,
    val access: NotificationAccess,
)

/** What one start command asks of the service; every unknown action is a re-assert. */
internal enum class StreamingCommand {
    STOP_ALL,
    TOGGLE_MIC,
    NOTE_DISMISSAL,
    TOGGLE_SOUND_PLAY_PAUSE,
    STOP_SOUND,
    DISMISS_PAUSED_SOUND,
    REASSERT,
}

internal fun streamingCommandFor(action: String?): StreamingCommand =
    when (action) {
        StreamingService.ACTION_STOP_ALL -> StreamingCommand.STOP_ALL
        StreamingService.ACTION_TOGGLE_MIC -> StreamingCommand.TOGGLE_MIC
        StreamingService.ACTION_NOTICE_DISMISSED -> StreamingCommand.NOTE_DISMISSAL
        StreamingService.ACTION_TOGGLE_SOUND_PLAY_PAUSE -> StreamingCommand.TOGGLE_SOUND_PLAY_PAUSE
        StreamingService.ACTION_STOP_SOUND -> StreamingCommand.STOP_SOUND
        StreamingService.ACTION_DISMISS_PAUSED_SOUND -> StreamingCommand.DISMISS_PAUSED_SOUND
        else -> StreamingCommand.REASSERT
    }

internal fun effectiveForegroundModeFor(snapshot: StreamingSnapshot): ForegroundMode {
    val desired = desiredForegroundModeFor(snapshot)
    return when {
        desired.hasAny -> desired
        snapshot.soundAlone !is SoundAloneState.Hidden -> ForegroundMode(sound = true)
        else -> ForegroundMode(controllers = true)
    }
}

internal fun tryDeclareFirstGranted(
    modes: List<ForegroundMode>,
    attempt: (ForegroundMode) -> Boolean,
): Boolean = modes.any(attempt)

internal enum class ServiceAnswer { PROMOTE, HAND_TO_THE_BUTTONS }

internal fun serviceAnswerFor(command: StreamingCommand): ServiceAnswer =
    when (command) {
        StreamingCommand.REASSERT -> ServiceAnswer.PROMOTE
        StreamingCommand.STOP_ALL,
        StreamingCommand.TOGGLE_MIC,
        StreamingCommand.NOTE_DISMISSAL,
        StreamingCommand.TOGGLE_SOUND_PLAY_PAUSE,
        StreamingCommand.STOP_SOUND,
        StreamingCommand.DISMISS_PAUSED_SOUND,
        -> ServiceAnswer.HAND_TO_THE_BUTTONS
    }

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
