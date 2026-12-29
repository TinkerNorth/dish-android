// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.common

import android.content.Intent
import android.view.View
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.MicIndicatorCoordinator
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.core.model.DishNotification
import com.tinkernorth.dish.runtime.EXTRA_FLOAT_TILE
import com.tinkernorth.dish.runtime.StreamingService
import com.tinkernorth.dish.source.audio.MicIndicatorState
import com.tinkernorth.dish.source.connection.SentInputReader
import com.tinkernorth.dish.source.connection.hasSentInputSince
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.system.BackgroundAskSource
import com.tinkernorth.dish.source.system.DishPresence
import com.tinkernorth.dish.source.system.PresenceSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import javax.inject.Inject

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
            StreamTileController(
                host = ActivityPipWindowHost(activity, rootView),
                play = play,
                presence = presence,
                hub = hub,
                mic = mic,
                sentInput = sentInput,
                notifications = notifications,
                backgroundAsks = backgroundAsks,
            ).also { it.install() }
    }

internal fun takeFloatRequest(intent: Intent): Boolean {
    val asked = intent.getBooleanExtra(EXTRA_FLOAT_TILE, false)
    intent.removeExtra(EXTRA_FLOAT_TILE)
    return asked
}

internal fun isReplayed(
    isRecreated: Boolean,
    launchFlags: Int,
): Boolean = isRecreated || launchFlags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0

internal fun dropReplayedFloatRequest(
    intent: Intent,
    isRecreated: Boolean,
) {
    if (isReplayed(isRecreated, intent.flags)) intent.removeExtra(EXTRA_FLOAT_TILE)
}

/**
 * Coordinates Dish's picture-in-picture floating tile and docked streaming pill over a narrow
 * [PipWindowHost] port so PiP gating, refusal notices, background asks, and pulse beats are
 * JVM-testable without an Activity.
 */
class StreamTileController internal constructor(
    private val host: PipWindowHost,
    private val play: PlayComposer,
    private val presence: PresenceSource,
    private val hub: ConnectionCoordinator,
    private val mic: MicIndicatorCoordinator,
    private val sentInput: SentInputReader,
    private val notifications: DishNotifications,
    private val backgroundAsks: BackgroundAskSource,
) {
    private var plan = TilePlan(floatsOnLeave = false, actions = listOf(TileAction.STOP))

    internal fun install() {
        if (host.isTelevision) {
            host.hideForTelevision()
            return
        }
        host.install(HostCallbacks())
        host.launchWhileStarted { tilePaintsOf(play, hub, mic).collect { host.render(PipVisualUpdate.TilePaintUpdate(it)) } }
        host.launchWhileStarted { plans().collect(::tellAndroid) }
        host.launchWhileStarted { pills().collect { host.render(PipVisualUpdate.PillUpdate(it)) } }
        host.launchWhileStarted { presence.state.collectLatest(::pulseWhileATile) }
    }

    private fun showAs(isTile: Boolean) {
        presence.setTile(isTile)
        host.render(PipVisualUpdate.TileVisibility(isTile))
    }

    private fun plans(): Flow<TilePlan> = combine(play.state, mic.state, ::tilePlanFor).distinctUntilChanged()

    private fun pills(): Flow<StreamingPill> = play.state.map { streamingPillFor(it, host.support) }.distinctUntilChanged()

    private fun tellAndroid(next: TilePlan) {
        plan = next
        host.updatePipParams(next)
    }

    fun keepPlayingInTheBackground() {
        if (host.isTelevision) return
        if (host.moveTaskToBack()) backgroundAsks.ask()
    }

    fun float() {
        if (host.isTelevision || !host.support.canFloat || !host.isStarted) return
        val isFloating = host.enterPip(plan)
        if (!isFloating) sayAndroidRefused()
    }

    fun floatOnceDrawn() = host.scheduleFloatOnceDrawn(::float)

    private fun sayAndroidRefused() {
        notifications.info(
            title = host.stringOf(R.string.tile_refused_title),
            body = host.stringOf(R.string.tile_refused_body),
            glyph = R.drawable.ic_float_tile,
            action = DishNotification.Action(host.stringOf(R.string.action_open), host::openTileSettings),
            key = "tile-refused",
        )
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

    private fun showPulse(pulse: TilePulse) = host.render(PipVisualUpdate.PulseUpdate(pulse.beat))

    private inner class HostCallbacks : PipWindowCallbacks {
        override fun onHostStarted(isInPip: Boolean) = showAs(isInPip)

        override fun onPipModeChanged(isInPip: Boolean) = showAs(isInPip)

        override fun onHostBoundsMoved() = tellAndroid(plan)

        override fun onFloatClicked() = float()

        override fun onBackgroundClicked() = keepPlayingInTheBackground()
    }

    private companion object {
        const val PULSE_LOOK_MS = 250L
    }
}

internal fun tilePaintsOf(
    play: PlayComposer,
    hub: ConnectionCoordinator,
    mic: MicIndicatorCoordinator,
): Flow<TilePaint> =
    combine(play.state, hub.bindings, hub.connections, mic.state) { state, bindings, hosts, micState ->
        TilePaint(tileFaceFor(state, bindings, hosts), micState)
    }.distinctUntilChanged()

internal fun showText(
    view: TextView,
    text: String?,
) {
    view.text = text
    view.visibility = if (text == null) View.GONE else View.VISIBLE
}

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

internal data class TileActionLook(
    @param:DrawableRes val iconRes: Int,
    @param:StringRes val titleRes: Int,
    val action: String,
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
