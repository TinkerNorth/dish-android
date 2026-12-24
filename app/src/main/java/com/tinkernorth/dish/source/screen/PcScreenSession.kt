// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import android.view.Surface
import com.tinkernorth.dish.composer.ScreenAsk
import com.tinkernorth.dish.composer.ScreenWish
import com.tinkernorth.dish.composer.ViewerStep
import com.tinkernorth.dish.composer.screenWishFor
import com.tinkernorth.dish.composer.viewerStepFor
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.PLACE_SELF
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenPutDto
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.ViewerDto
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.source.store.ScreenAccess
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What became of one thing a person asked of a PC's screen. */
enum class ScreenResult {
    DONE,
    NOT_GRANTED,
    UNKNOWN_APP,
    UNKNOWN_TARGET,
    UNREACHABLE,
    REFUSED,

    // This device has no hardware decoder for either codec, so no picture can land here.
    NO_DECODER,

    // The PC can make no picture or sound that this device can play.
    NOTHING_PLAYABLE,

    // The viewer's socket could not be bound, or its stream could not be opened.
    NO_VIEWER,
}

/**
 * One PC's screen for as long as its session holds the grant: every read and write of the state in
 * order, and the one viewer whose life follows the stream the state offers.
 */
internal class PcScreenSession(
    private val id: String,
    private val links: PcScreenLinks,
) {
    // Reads, writes and what they do to the viewer happen one at a time, so an older answer never
    // lands over a newer one.
    private val turn = Mutex()

    @Volatile private var viewer: ScreenViewer? = null

    @Volatile private var openStream: ScreenStream? = null
    private var spentStreamId: Long? = null

    @Volatile private var lastEpoch: Long? = null

    @Volatile private var access: ScreenAccess? = null

    @Volatile private var surface: Surface? = null

    private val screen: PcScreen? get() = links.screens.screenOf(id)

    // Runs until the next change of access cancels it. A session that goes away for a moment (a
    // rekey, a reconnect) does not end the PC's stream, so neither does it end the viewer at once.
    suspend fun follow(now: ScreenAccess?) {
        access = now
        when {
            now == null -> {
                delay(ACCESS_GRACE_MS)
                turn.withLock { letGo() }
                links.screens.clearConnection(id)
            }
            now.grant.granted -> readOnEveryNotice(now)
            else -> {
                turn.withLock { letGo() }
                links.screens.update(id, now.grant) { PcScreen(now.grant) }
            }
        }
    }

    private suspend fun readOnEveryNotice(now: ScreenAccess) {
        links.screens.update(id, now.grant) { it.copy(grant = now.grant) }
        readUntilAnswered()
        noticesFor(now.handle).collect(::readIfNews)
    }

    private suspend fun readIfNews(epoch: Long) {
        if (epoch != lastEpoch) readUntilAnswered()
    }

    private fun noticesFor(handle: Int): Flow<Long> =
        links.notices.state
            .mapNotNull { it[handle] }
            .distinctUntilChanged()

    // A denied read waits for the reconcile that brings the grant's own news.
    private suspend fun readUntilAnswered() {
        while (read() == ScreenResult.UNREACHABLE) delay(READ_RETRY_MS)
    }

    suspend fun read(): ScreenResult = turn.withLock { settle(links.api.read(id)) }

    suspend fun closeApp(): ScreenResult = turn.withLock { settle(links.api.closeApp(id)) }

    suspend fun perform(ask: ScreenAsk): ScreenResult =
        turn.withLock {
            val known = screen?.state
            if (known == null) {
                val first = settle(links.api.read(id))
                if (first != ScreenResult.DONE) return@withLock first
            }
            val state = known ?: screen?.state ?: return@withLock ScreenResult.NOT_GRANTED
            write(state, ask)
        }

    private suspend fun write(
        state: ScreenState,
        ask: ScreenAsk,
    ): ScreenResult {
        val wish = screenWishFor(state, ask)
        val description = if (wish.landsHere) describeThisViewer() else null
        val showsHere = ask is ScreenAsk.PlayHere
        if (wish.landsHere && description == null) return ScreenResult.NO_VIEWER
        if (showsHere && description?.video?.isEmpty() == true) {
            releaseUnopened()
            return ScreenResult.NO_DECODER
        }
        val keep = if (wish.landsHere) streamToKeep(wish) else null
        val result = settle(links.api.write(id, ScreenPutDto(wish.app, wish.video, wish.audio, keep, description)))
        val wasOffered = openStream != null
        if (!wasOffered) releaseUnopened()
        return if (result == ScreenResult.DONE && wish.landsHere && !wasOffered) ScreenResult.NO_VIEWER else result
    }

    // A stream made for the sound alone has no decoder behind it and no say in the picture's size, so
    // a picture that comes to it takes a stream of its own.
    private fun streamToKeep(wish: ScreenWish): Long? {
        val open = openStream ?: return null
        val gainsAPicture = open.video == null && wish.video == PLACE_SELF
        return if (gainsAPicture) null else open.id
    }

    // The PC answers a write with the port already bound, so the socket comes before the ask.
    private fun describeThisViewer(): ViewerDto? {
        val bound = viewer ?: links.viewers.bind()?.also { fresh -> fresh.setSurface(surface) } ?: return null
        viewer = bound
        return links.describe(bound.port)
    }

    // A refused id means the state it came from is old: the read brings the list as it stands.
    private suspend fun settle(answer: ScreenAnswer<ScreenState>): ScreenResult =
        when (answer) {
            is ScreenAnswer.Ok -> {
                adopt(answer.value)
                ScreenResult.DONE
            }
            ScreenAnswer.NotGranted -> ScreenResult.NOT_GRANTED
            ScreenAnswer.UnknownApp -> rereadAfter(ScreenResult.UNKNOWN_APP)
            ScreenAnswer.UnknownTarget -> rereadAfter(ScreenResult.UNKNOWN_TARGET)
            ScreenAnswer.NothingPlayable -> ScreenResult.NOTHING_PLAYABLE
            ScreenAnswer.Unreachable -> ScreenResult.UNREACHABLE
            is ScreenAnswer.Refused -> ScreenResult.REFUSED
        }

    private suspend fun rereadAfter(result: ScreenResult): ScreenResult {
        val fresh = links.api.read(id)
        if (fresh is ScreenAnswer.Ok) adopt(fresh.value)
        return result
    }

    private fun adopt(state: ScreenState) {
        lastEpoch = state.epoch
        val now = access
        if (now != null && now.grant.granted) links.native.setScreenEpoch(now.handle, true, state.epoch)
        links.screens.update(id, now?.grant ?: ScreenGrant.NotAsked) { it.copy(state = state) }
        followTheStream(state.stream)
        noteTheEnd(state.ended)
    }

    private fun followTheStream(stream: ScreenStream?) {
        when (val step = viewerStepFor(viewer != null, openStream?.id, spentStreamId, stream)) {
            ViewerStep.Nothing -> Unit
            // A socket bound for a write still in hand is not a stream that ended.
            ViewerStep.Close -> if (openStream != null) letGo()
            is ViewerStep.Keep -> keep(step.stream)
            is ViewerStep.Open -> open(step.stream)
        }
    }

    private fun keep(stream: ScreenStream) {
        if (stream.hasSound != openStream?.hasSound) viewer?.setSound(stream.hasSound)
        openStream = stream
        publish { it?.copy(picture = stream.video, sound = stream.hasSound) }
    }

    private fun open(stream: ScreenStream) {
        val offer = links.offerFor(id, stream)
        spentStreamId = stream.id
        if (offer == null || viewer?.open(offer) != true) {
            letGo()
            return
        }
        openStream = stream
        publish { Viewing(stream.id, stream.video, stream.hasSound) }
        links.watch(this, stream.id)
    }

    // Seen again on every read until this device views once more; a person who read it is not told
    // twice, and one that ended before this process ever viewed is old news.
    private fun noteTheEnd(ended: EndedViewing?) {
        val isViewing = openStream != null
        val isRead = ended != null && ended.epoch == acknowledgedEnd
        val isNews = spentStreamId != null && !isViewing && !isRead
        links.screens.update(id, access?.grant ?: ScreenGrant.NotAsked) { seen ->
            seen.copy(ended = if (isNews) ended ?: seen.ended else null)
        }
    }

    @Volatile private var acknowledgedEnd: Long? = null

    fun acknowledgeTheEnd() {
        val ended = screen?.ended ?: return
        acknowledgedEnd = ended.epoch
        links.screens.update(id, access?.grant ?: ScreenGrant.NotAsked) { it.copy(ended = null) }
    }

    // Polls the viewer for as long as it runs: its phase for the interface, and the two moments only
    // the PC's own state can explain, its END and a long silence.
    suspend fun watchTheViewer(streamId: Long) {
        var silentForMs = 0L
        while (openStream?.id == streamId) {
            val status = viewer?.status() ?: return
            publish { it?.copy(phase = status.phase, hostHidesItsScreen = status.hostHidesItsScreen) }
            if (status.phase == ViewerPhase.ENDED) return afterTheEnd(streamId, status)
            val isSilent = status.phase == ViewerPhase.SILENT
            if (isSilent && silentForMs % SILENT_READ_EVERY_MS == 0L) read()
            silentForMs = if (isSilent) silentForMs + WATCH_EVERY_MS else 0L
            delay(WATCH_EVERY_MS)
        }
    }

    // The state holds what comes next: another stream, or the reason this one stopped. A PC that no
    // longer answers leaves the reason its last datagrams gave.
    private suspend fun afterTheEnd(
        ended: Long,
        status: ViewerStatus,
    ) {
        val result = read()
        turn.withLock {
            if (openStream?.id != ended) return@withLock
            letGo()
            val reason = status.endReason
            if (result != ScreenResult.DONE && reason != null) {
                noteTheEnd(EndedViewing(reason, app = screen?.state?.app?.id, epoch = lastEpoch ?: 0))
            }
        }
    }

    fun status(): ViewerStatus? = viewer?.status()

    fun show(on: Surface?) {
        surface = on
        viewer?.setSurface(on)
    }

    private fun releaseUnopened() {
        if (openStream == null) letGo()
    }

    private fun letGo() {
        viewer?.close()
        viewer = null
        openStream = null
        publish { null }
    }

    private fun publish(change: (Viewing?) -> Viewing?) {
        if (screen == null) return
        links.screens.update(id, access?.grant ?: ScreenGrant.NotAsked) { it.copy(viewing = change(it.viewing)) }
    }

    companion object {
        // Longer than a rekey or a reconnect takes, shorter than the 10 s a PC keeps a stream unheard.
        const val ACCESS_GRACE_MS = 8_000L
        const val READ_RETRY_MS = 2_000L
        const val WATCH_EVERY_MS = 250L
        const val SILENT_READ_EVERY_MS = 5_000L
    }
}
