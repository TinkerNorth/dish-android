// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Rational
import android.view.View
import android.view.ViewTreeObserver
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.MicIndicatorCoordinator
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.composer.StreamingService
import com.tinkernorth.dish.core.model.DishNotification
import com.tinkernorth.dish.databinding.OverlayLowPowerChipBinding
import com.tinkernorth.dish.databinding.OverlayStreamTileBinding
import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.connection.SentInputReader
import com.tinkernorth.dish.source.connection.hasSentInputSince
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.system.BackgroundAskSource
import com.tinkernorth.dish.source.system.DishPresence
import com.tinkernorth.dish.source.system.PresenceSource
import com.tinkernorth.dish.source.system.tileSupportFor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

// The tile's face and the microphone beside it, painted together.
internal data class TilePaint(
    val face: TileFace,
    val mic: MicIndicatorState,
)

// One look at the sent counts, and whether they rose since the look before.
internal data class TilePulse(
    val counts: Map<String, Long> = emptyMap(),
    val beat: Boolean = false,
)

internal fun tilePulseAfter(
    last: TilePulse,
    counts: Map<String, Long>,
): TilePulse = TilePulse(counts, hasSentInputSince(last.counts, counts))

// What a screen needs to float as a tile, gathered once so each screen asks for one thing.
@Singleton
class StreamTiles
    @Inject
    constructor(
        private val play: PlayComposer,
        private val presence: PresenceSource,
        private val hub: ConnectionCoordinator,
        private val mic: MicIndicatorCoordinator,
        private val sentInput: SentInputReader,
        private val notifications: DishNotifications,
        private val backgroundAsks: BackgroundAskSource,
    ) {
        fun attach(
            activity: AppCompatActivity,
            rootView: View,
        ): StreamTileController =
            StreamTileController(activity, rootView, play, presence, hub, mic, sentInput, notifications, backgroundAsks)
                .also { it.install() }
    }

// On the intent that opens the main screen: shrink to the tile as soon as the screen is up. The
// streaming notification's tile button sets it.
const val EXTRA_FLOAT_TILE = "com.tinkernorth.dish.extra.FLOAT_TILE"

// Whether an intent asks for the tile, answered once: the ask is taken off the intent, so a
// rotation or a return to the screen does not float it again.
internal fun takeFloatRequest(intent: Intent): Boolean {
    val asked = intent.getBooleanExtra(EXTRA_FLOAT_TILE, false)
    intent.removeExtra(EXTRA_FLOAT_TILE)
    return asked
}

// Android gives a screen an intent it has had before: the one it recreates a screen with, after a
// configuration change or after it ended Dish's process in the background, and the one it starts
// the first screen of a task with again when a person reopens the task from the recent apps after
// its screens closed. An ask on such an intent had its answer when it first came.
internal fun isReplayed(
    isRecreated: Boolean,
    launchFlags: Int,
): Boolean = isRecreated || launchFlags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0

// Takes the ask off a replayed intent before anything reads it.
internal fun dropReplayedFloatRequest(
    intent: Intent,
    isRecreated: Boolean,
) {
    if (isReplayed(isRecreated, intent.flags)) intent.removeExtra(EXTRA_FLOAT_TILE)
}

/**
 * Dish as a picture-in-picture tile. It tells Android what the tile is (its shape, its menu,
 * whether leaving Dish floats it), paints the status light the tile shows in place of the
 * shrunk screen, reports to [PresenceSource] whether this screen is a tile, and owns the docked
 * streaming pill's words and its two buttons: Floating tile, on any phone that has
 * picture-in-picture, and Background. Installed beside the gamepad host on every screen, the
 * input overlays too.
 */
class StreamTileController internal constructor(
    private val activity: AppCompatActivity,
    private val root: View,
    private val play: PlayComposer,
    private val presence: PresenceSource,
    private val hub: ConnectionCoordinator,
    private val mic: MicIndicatorCoordinator,
    private val sentInput: SentInputReader,
    private val notifications: DishNotifications,
    private val backgroundAsks: BackgroundAskSource,
) : DefaultLifecycleObserver {
    private val tile = OverlayStreamTileBinding.bind(root)
    private val pill = OverlayLowPowerChipBinding.bind(root)

    // Android shares one copy of the dot's shape between every status dot that has not asked for
    // its own, so a colour set on the shared one would follow into the dots drawn after it.
    private val dot = tile.vTileDot.background.mutate() as GradientDrawable
    private val support =
        tileSupportFor(Build.VERSION.SDK_INT, activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))
    private val tileChanges = Consumer(::onTileChanged)
    private val rootResized =
        View.OnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if (hasMoved(left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom)) tellAndroid(plan)
        }
    private var plan = TilePlan(floatsOnLeave = false, actions = listOf(TileAction.STOP))

    internal fun install() {
        activity.lifecycle.addObserver(this)
        activity.addOnPictureInPictureModeChangedListener(tileChanges)
        root.addOnLayoutChangeListener(rootResized)
        pill.btnPillFloat.setOnClickListener { float() }
        pill.btnPillBackground.setOnClickListener { keepPlayingInTheBackground() }
        whileStarted { paints().collect(::paint) }
        whileStarted { plans().collect(::tellAndroid) }
        whileStarted { pills().collect(::showPill) }
        whileStarted { presence.state.collectLatest(::pulseWhileATile) }
    }

    private fun whileStarted(work: suspend () -> Unit) {
        activity.lifecycleScope.launch { activity.repeatOnLifecycle(Lifecycle.State.STARTED) { work() } }
    }

    // A tile that went dark with the screen is still a tile when it comes back, and no mode change
    // says so: the screen is asked on every start.
    override fun onStart(owner: LifecycleOwner) = showAs(activity.isInPictureInPictureMode)

    override fun onDestroy(owner: LifecycleOwner) {
        activity.removeOnPictureInPictureModeChangedListener(tileChanges)
        root.removeOnLayoutChangeListener(rootResized)
    }

    private fun onTileChanged(info: PictureInPictureModeChangedInfo) = showAs(info.isInPictureInPictureMode)

    private fun showAs(isTile: Boolean) {
        presence.setTile(isTile)
        tile.llStreamTile.visibility = if (isTile) View.VISIBLE else View.GONE
    }

    private fun paints(): Flow<TilePaint> =
        combine(play.state, hub.bindings, hub.connections, mic.state) { state, bindings, hosts, micState ->
            TilePaint(tileFaceFor(state, bindings, hosts), micState)
        }.distinctUntilChanged()

    private fun plans(): Flow<TilePlan> = combine(play.state, mic.state, ::tilePlanFor).distinctUntilChanged()

    private fun pills(): Flow<StreamingPill> = play.state.map { streamingPillFor(it, support) }.distinctUntilChanged()

    private fun paint(paint: TilePaint) {
        val face = paint.face
        val status = tileStatusPaintFor(face.status)
        val host = face.host ?: activity.getString(R.string.satellite_fallback_name)
        dot.setColor(ContextCompat.getColor(activity, status.dotColorRes))
        tile.tvTileStatus.setText(status.labelRes)
        showText(tile.tvTileDetail, detailFor(face, host))
        showText(tile.tvTilePaused, pausedFor(face))
        paintMic(micChipPaintFor(paint.mic))
    }

    private fun detailFor(
        face: TileFace,
        host: String,
    ): String? =
        when (face.status) {
            TileStatus.PLAYING ->
                activity.resources.getQuantityString(R.plurals.streaming_notification_body, face.playing, face.playing, host)
            TileStatus.WAITING_FOR_THE_LINK -> activity.getString(R.string.tile_waiting_detail, host)
            TileStatus.NOTHING_TO_PLAY -> null
        }

    private fun pausedFor(face: TileFace): String? {
        if (face.paused == 0) return null
        return activity.resources.getQuantityString(R.plurals.tile_paused, face.paused, face.paused)
    }

    private fun showText(
        view: TextView,
        text: String?,
    ) {
        view.text = text
        view.visibility = if (text == null) View.GONE else View.VISIBLE
    }

    private fun paintMic(mic: MicChipPaint) {
        tile.ivTileMic.visibility = if (mic.visible) View.VISIBLE else View.GONE
        tile.ivTileMic.setImageResource(mic.iconRes)
        tile.ivTileMic.imageTintList = ContextCompat.getColorStateList(activity, mic.tintRes)
        tile.ivTileMic.contentDescription = activity.getString(mic.labelRes)
    }

    private fun showPill(shown: StreamingPill) {
        pill.tvStreamingHint.setText(streamingHintTextFor(shown.hint))
        pill.btnPillFloat.isVisible = shown.offersTheTile
        pill.btnPillBackground.isVisible = shown.offersBackground
        pill.llPillActions.isVisible = shown.offersTheTile || shown.offersBackground
    }

    private fun tellAndroid(next: TilePlan) {
        plan = next
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !support.canFloat) return
        activity.setPictureInPictureParams(paramsFor(next))
    }

    // The tap is counted before Dish steps back, so the departure it starts already keeps playing.
    private fun keepPlayingInTheBackground() {
        backgroundAsks.ask()
        activity.moveTaskToBack(true)
    }

    // Android throws at a request to float a screen it has already stopped, so one is not asked.
    fun float() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !support.canFloat) return
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val isFloating = activity.enterPictureInPictureMode(paramsFor(plan))
        if (!isFloating) sayAndroidRefused()
    }

    // Floats the screen once it has drawn a frame. A screen the ask starts has drawn nothing when
    // it resumes, and floated then, CI's Android 9 emulator moved it into a tile without ever
    // finishing the move or telling the screen. An ask still waiting when the screen stops lapses.
    fun floatOnceDrawn() = FloatOnceDrawn().install()

    private inner class FloatOnceDrawn :
        ViewTreeObserver.OnDrawListener,
        DefaultLifecycleObserver {
        private val answered = AtomicBoolean(false)

        fun install() {
            root.viewTreeObserver.addOnDrawListener(this)
            activity.lifecycle.addObserver(this)
        }

        // Android does not let a listener leave the tree from inside its own draw, so the answer
        // comes just after the frame.
        override fun onDraw() {
            if (answered.compareAndSet(false, true)) root.post(::stopWaitingAndFloat)
        }

        override fun onStop(owner: LifecycleOwner) {
            if (answered.compareAndSet(false, true)) stopWaiting()
        }

        private fun stopWaitingAndFloat() {
            stopWaiting()
            float()
        }

        private fun stopWaiting() {
            root.viewTreeObserver.removeOnDrawListener(this)
            activity.lifecycle.removeObserver(this)
        }
    }

    // Android gives no reason with a refusal. The switch a person can turn off is the usual one,
    // so the notice says what happened and where to look, and claims no cause.
    private fun sayAndroidRefused() {
        notifications.info(
            title = activity.getString(R.string.tile_refused_title),
            body = activity.getString(R.string.tile_refused_body),
            glyph = R.drawable.ic_float_tile,
            action = DishNotification.Action(activity.getString(R.string.action_open), ::openTileSettings),
            key = "tile-refused",
        )
    }

    // The SDK names no screen for the picture-in-picture switch itself; Dish's own page in the
    // system settings is the public one that leads to it.
    private fun openTileSettings() {
        val forDish = Uri.fromParts("package", activity.packageName, null)
        activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, forDish))
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun paramsFor(shown: TilePlan): PictureInPictureParams {
        val builder =
            PictureInPictureParams
                .Builder()
                .setAspectRatio(Rational(TILE_WIDTH, TILE_HEIGHT))
                .setActions(shown.actions.map(::remoteActionFor))
        val screen = theScreenInFront()
        if (screen != null) builder.setSourceRectHint(screen)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) floatOnLeave(builder, shown.floatsOnLeave)
        return builder.build()
    }

    // The rect the tile shrinks out of and grows back into: the whole screen, since no part of it
    // is the picture as a video's frame would be. A screen that is not in front has none to give:
    // before its first layout the rect is empty, and as a tile it is the tile's own. Android
    // keeps the rect it was last given for whatever a later call leaves out.
    private fun theScreenInFront(): Rect? {
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return null
        val seen = Rect()
        val isOnScreen = root.getGlobalVisibleRect(seen)
        return seen.takeIf { isOnScreen }
    }

    // The tile is laid out, not video: Android cross-fades a resize instead of stretching it.
    @RequiresApi(Build.VERSION_CODES.S)
    private fun floatOnLeave(
        builder: PictureInPictureParams.Builder,
        floatsOnLeave: Boolean,
    ) {
        builder.setAutoEnterEnabled(floatsOnLeave)
        builder.setSeamlessResizeEnabled(false)
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun remoteActionFor(action: TileAction): RemoteAction {
        val look = tileActionLookFor(action)
        val title = activity.getString(look.titleRes)
        val tapped =
            PendingIntent.getService(
                activity,
                look.requestCode,
                Intent(activity, StreamingService::class.java).setAction(look.serviceAction),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        return RemoteAction(Icon.createWithResource(activity, look.iconRes), title, title, tapped)
    }

    private suspend fun pulseWhileATile(where: DishPresence) {
        if (where != DishPresence.TILE) return
        sentCounts().scan(TilePulse(), ::tilePulseAfter).collect(::showPulse)
    }

    private fun sentCounts(): Flow<Map<String, Long>> =
        flow {
            while (true) {
                emit(sentInput.countsFor(play.state.value.playing))
                delay(PULSE_LOOK_MS)
            }
        }

    private fun showPulse(pulse: TilePulse) {
        tile.vTilePulse.visibility = if (pulse.beat) View.VISIBLE else View.INVISIBLE
    }

    private companion object {
        // The widest shape Android allows, so the tile hides as little as it can.
        const val TILE_WIDTH = 239
        const val TILE_HEIGHT = 100
        const val PULSE_LOOK_MS = 250L
    }
}

// Whether a layout pass left a view somewhere else, or at another size.
internal fun hasMoved(
    left: Int,
    top: Int,
    right: Int,
    bottom: Int,
    oldLeft: Int,
    oldTop: Int,
    oldRight: Int,
    oldBottom: Int,
): Boolean = left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom

// How one of the tile's menu buttons looks and what it asks the streaming service to do. The
// request codes are the service notification's own, so both surfaces hold the same intents.
internal data class TileActionLook(
    @param:DrawableRes val iconRes: Int,
    @param:StringRes val titleRes: Int,
    val serviceAction: String,
    val requestCode: Int,
)

internal fun tileActionLookFor(action: TileAction): TileActionLook =
    when (action) {
        TileAction.MUTE_MIC ->
            TileActionLook(R.drawable.ic_mic_off, R.string.mic_action_mute, StreamingService.ACTION_TOGGLE_MIC, MIC_REQUEST)
        TileAction.UNMUTE_MIC ->
            TileActionLook(R.drawable.ic_mic, R.string.mic_action_unmute, StreamingService.ACTION_TOGGLE_MIC, MIC_REQUEST)
        TileAction.STOP ->
            TileActionLook(R.drawable.ic_stop, R.string.streaming_notification_stop, StreamingService.ACTION_STOP_ALL, STOP_REQUEST)
    }

private const val STOP_REQUEST = 1
private const val MIC_REQUEST = 2
