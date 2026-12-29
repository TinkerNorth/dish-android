// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.composer.ScreenAsk
import com.tinkernorth.dish.composer.ScreenWish
import com.tinkernorth.dish.composer.ViewerStep
import com.tinkernorth.dish.composer.applyPatchToV8Stream
import com.tinkernorth.dish.composer.didSoundFail
import com.tinkernorth.dish.composer.isTerminalStayDownEndReason
import com.tinkernorth.dish.composer.mergeStreamsRosterIntoState
import com.tinkernorth.dish.composer.screenWishFor
import com.tinkernorth.dish.composer.takeOffThisDeviceWish
import com.tinkernorth.dish.composer.viewerStepFor
import com.tinkernorth.dish.core.model.DisplayTargetRequestDto
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.EndedPart
import com.tinkernorth.dish.core.model.EndedViewing
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.PLACE_SELF
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.ScreenGrant
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenStream
import com.tinkernorth.dish.core.model.ScreenWriteDto
import com.tinkernorth.dish.core.model.StreamAudioRouteV8
import com.tinkernorth.dish.core.model.StreamFramePacing
import com.tinkernorth.dish.core.model.StreamPatchResult
import com.tinkernorth.dish.core.model.StreamSessionModePreference
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.ViewerDto
import com.tinkernorth.dish.core.model.toWireQuickSettings
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.repository.RememberedScreenApps
import com.tinkernorth.dish.repository.toRememberedScreenApp
import com.tinkernorth.dish.source.store.ScreenAccess
import com.tinkernorth.dish.source.store.ScreenNotice
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicReference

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

    // Protocol v8: host virtual display cap reached (409 VIRTUAL_DISPLAY_LIMIT_REACHED).
    VIRTUAL_DISPLAY_LIMIT_REACHED,

    // Protocol v8: another viewer raced to start a stream (409 SESSION_STARTED_BY_OTHER).
    SESSION_STARTED_BY_OTHER,

    // Protocol v8: virtual display driver is outdated (503 VIRTUAL_DISPLAY_DRIVER_OUTDATED).
    VIRTUAL_DISPLAY_DRIVER_OUTDATED,

    // Protocol v8: non-admin requested takeover (403 TAKEOVER_REQUIRES_ADMIN).
    TAKEOVER_REQUIRES_ADMIN,

    // Protocol v8: admin-only action rejected (403 FORBIDDEN).
    FORBIDDEN,

    // Protocol v8: host encoder / virtual display driver capacity exhausted (503).
    ENCODER_CAPACITY_EXHAUSTED,
}

/**
 * One PC's screen for as long as its session holds the grant: every read and write of the state in
 * order, and the one viewer whose life follows the stream the state offers.
 */
internal class PcScreenSession(
    private val id: String,
    private val links: PcScreenLinks,
    private val stage: ViewerStage,
) {
    // Reads, writes and what they do to the viewer happen one at a time, so an older answer never
    // lands over a newer one.
    private val turn = Mutex()

    // Atomic control snapshot shared between non-suspending UI/audio-focus toggles and serialized
    // protocol turns; hardware viewer mutations apply under short `viewerControlLock` (never held
    // across network HTTP calls or native callbacks / viewer.read()).
    private data class ViewerControlState(
        val activeLiveOverride: StreamSettingsOverride = StreamSettingsOverride.EMPTY,
        val activePacing: StreamFramePacing = StreamFramePacing.BALANCED,
        val transientLocalMuted: Boolean = false,
        val userLocalMuted: Boolean = false,
        val activeV8Stream: ScreenStream? = null,
    ) {
        val effectiveSoundMuted: Boolean get() = transientLocalMuted || userLocalMuted
    }

    private val controlState = AtomicReference(ViewerControlState())
    private val viewerControlLock = Any()

    @Volatile private var lastEpoch: Long? = null

    @Volatile private var access: ScreenAccess? = null

    private val screen: PcScreen? get() = links.screens.screenOf(id)

    private val openStream: ScreenStream? get() = stage.held?.open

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

    private suspend fun readIfNews(notice: ScreenNotice) {
        if (notice.epoch != lastEpoch) readUntilAnswered()
    }

    private fun noticesFor(handle: Int): Flow<ScreenNotice> =
        links.notices.state
            .mapNotNull { it[handle] }
            .distinctUntilChanged()

    // Whatever kept the state from being read, a grant that stays as it is brings no news of its own.
    // Exits immediately on terminal 401 (credentials rejected) or 403 SCREEN_NOT_GRANTED.
    private suspend fun readUntilAnswered() {
        var pause = FIRST_READ_PAUSE_MS
        while (!readSettlingTerminal()) {
            delay(pause)
            pause = minOf(pause * 2, LONGEST_READ_PAUSE_MS)
        }
    }

    private suspend fun readSettlingTerminal(): Boolean =
        turn.withLock {
            val answer = links.api.read(id)
            putRightAfter(settle(answer))
            isTerminalReadAnswer(answer)
        }

    suspend fun read(): ScreenResult = turn.withLock { putRightAfter(settle(links.api.read(id))) }

    suspend fun refreshRoster(): ScreenResult =
        turn.withLock {
            val answer = links.api.streamsRoster(id, openStream?.id)
            if (answer is ScreenAnswer.Ok) {
                val current = screen?.state
                if (current != null) {
                    val merged = mergeStreamsRosterIntoState(current, answer.value)
                    links.screens.update(id, access?.grant ?: ScreenGrant.NotAsked) { it.copy(state = merged) }
                }
                ScreenResult.DONE
            } else {
                screenResultForFailure(answer)
            }
        }

    suspend fun closeApp(
        app: String,
        force: Boolean = false,
    ): ScreenResult = turn.withLock { putRightAfter(settle(links.api.closeApp(id, app, force))) }

    suspend fun perform(ask: ScreenAsk): ScreenResult =
        turn.withLock {
            val first = if (screen?.state == null) settle(links.api.read(id)) else ScreenResult.DONE
            val state = screen?.state
            when {
                first != ScreenResult.DONE -> first
                state == null -> ScreenResult.NOT_GRANTED
                else -> putRightAfter(write(screenWishFor(state, ask, holdsViewer = openStream != null)))
            }
        }

    fun setLocalPicturePacing(pacing: StreamFramePacing) {
        synchronized(viewerControlLock) {
            controlState.updateAndGet { it.copy(activePacing = pacing) }
            stage.held?.viewer?.setPicturePacing(pacing.nativeCode)
        }
    }

    suspend fun applyLiveQuickSettings(
        resolved: ResolvedStreamSettings,
        liveOverride: StreamSettingsOverride = StreamSettingsOverride.EMPTY,
    ): ScreenResult =
        turn.withLock {
            synchronized(viewerControlLock) {
                controlState.updateAndGet {
                    it.copy(
                        activeLiveOverride = liveOverride,
                        activePacing = resolved.effective.pacing,
                    )
                }
                stage.held?.viewer?.setPicturePacing(resolved.effective.pacing.nativeCode)
            }
            val open = openStream ?: return@withLock ScreenResult.NO_VIEWER
            val description = describeThisViewer() ?: return@withLock ScreenResult.NO_VIEWER
            if (screen?.state?.multiStream?.supported == true) {
                val patch = buildStreamPatchRequest(resolved = resolved)
                return@withLock putRightAfter(settlePatch(links.api.patchStream(id, open.id, patch), description))
            }
            val body =
                ScreenWriteDto(
                    video = if (open.video != null) PLACE_SELF else null,
                    keep = open.id,
                    viewer = description,
                    sessionMode = resolved.effective.sessionMode.wire,
                    quickSettings = resolved.toWireQuickSettings(includeAutoResets = true),
                )
            putRightAfter(settle(links.api.write(id, body)))
        }

    suspend fun switchStreamDisplay(displayId: String): ScreenResult =
        turn.withLock {
            val open = openStream ?: return@withLock ScreenResult.NO_VIEWER
            val patch = buildStreamPatchRequest(displayId = displayId)
            putRightAfter(settlePatch(links.api.patchStream(id, open.id, patch), describeThisViewer()))
        }

    suspend fun setStreamAudioRoute(route: StreamAudioRouteV8): ScreenResult =
        turn.withLock {
            val open = openStream
            if (screen?.state?.multiStream?.supported == true && open != null) {
                val patch = buildStreamPatchRequest(audioRoute = route)
                return@withLock putRightAfter(settlePatch(links.api.patchStream(id, open.id, patch), describeThisViewer()))
            }
            val ask =
                when (route) {
                    StreamAudioRouteV8.WITH_STREAM, StreamAudioRouteV8.BOTH -> ScreenAsk.GiveTheSoundBack
                    StreamAudioRouteV8.DEVICE_ONLY -> ScreenAsk.TakeTheSoundHere
                    StreamAudioRouteV8.PC_ONLY, StreamAudioRouteV8.OFF -> ScreenAsk.SilenceTheSound
                }
            val state = screen?.state ?: return@withLock ScreenResult.NOT_GRANTED
            putRightAfter(write(screenWishFor(state, ask, holdsViewer = open != null)))
        }

    suspend fun createMultiStream(
        app: String?,
        displayTarget: DisplayTargetRequestDto,
        requestedInputMode: InputControlMode?,
        takeOver: Boolean,
        audioRoute: StreamAudioRouteV8,
    ): MultiStreamCreateOutcome =
        turn.withLock {
            val description = describeThisViewer() ?: return@withLock MultiStreamCreateOutcome(ScreenResult.NO_VIEWER)
            if (description.video.isEmpty()) {
                if (openStream == null) letGo()
                return@withLock MultiStreamCreateOutcome(ScreenResult.NO_DECODER)
            }
            val targetApp = app ?: screen?.state?.app?.id
            val liveOverride = controlState.get().activeLiveOverride
            val resolved = links.streamSettings?.resolve(hostId = id, appId = targetApp, liveSession = liveOverride)
            if (resolved != null) controlState.updateAndGet { it.copy(activePacing = resolved.effective.pacing) }
            val req = buildStreamCreateRequest(app, displayTarget, requestedInputMode, takeOver, audioRoute, description, resolved)
            val answer = links.api.createStream(id, req)
            if (answer is ScreenAnswer.Ok) {
                val v8Stream = answer.value.toScreenStream(description)
                if (v8Stream == null) {
                    if (openStream == null) letGo()
                    return@withLock MultiStreamCreateOutcome(ScreenResult.NO_VIEWER)
                }
                controlState.updateAndGet { it.copy(activeV8Stream = v8Stream) }
                followTheStream(v8Stream)
                val opened = openStream != null
                if (!opened) {
                    controlState.updateAndGet { it.copy(activeV8Stream = null) }
                    if (openStream == null) letGo()
                    return@withLock MultiStreamCreateOutcome(ScreenResult.NO_VIEWER)
                }
                val fresh = links.api.read(id)
                if (fresh is ScreenAnswer.Ok) adopt(fresh.value)
                return@withLock MultiStreamCreateOutcome(ScreenResult.DONE)
            }
            if (openStream == null) letGo()
            val result = screenResultForFailure(answer)
            when (answer) {
                is ScreenAnswer.VirtualDisplayLimitReached ->
                    MultiStreamCreateOutcome(result, answer.maxVirtualDisplays, answer.fallbackDisplayId)
                is ScreenAnswer.SessionStartedByOther ->
                    MultiStreamCreateOutcome(result, fallbackDisplayId = answer.fallbackDisplayId)
                is ScreenAnswer.VirtualDisplayDriverOutdated ->
                    MultiStreamCreateOutcome(
                        result = result,
                        fallbackDisplayId = answer.fallbackDisplayId,
                        installedVersion = answer.installedVersion,
                        bundledVersion = answer.bundledVersion,
                    )
                else -> MultiStreamCreateOutcome(result)
            }
        }

    suspend fun leaveStream(stopApp: Boolean = false): ScreenResult =
        turn.withLock {
            val open = openStream
            if (screen?.state?.multiStream?.supported == true && open != null) {
                controlState.updateAndGet { it.copy(activeV8Stream = null) }
                val answer = links.api.deleteStream(id, open.id, stopApp)
                letGo()
                return@withLock settleMutation(answer)
            }
            val state = screen?.state ?: return@withLock ScreenResult.DONE
            putRightAfter(write(screenWishFor(state, ScreenAsk.StopThePicture, holdsViewer = open != null)))
        }

    suspend fun setStreamInputPolicy(
        streamId: Long,
        mode: InputControlMode,
    ): ScreenResult = turn.withLock { settleMutation(links.api.setStreamInputPolicy(id, streamId, mode)) }

    suspend fun removeViewerStream(streamId: Long): ScreenResult =
        turn.withLock { settleMutation(links.api.deleteStream(id, streamId, stopApp = false)) }

    suspend fun setRosterPanicMute(muted: Boolean): ScreenResult = turn.withLock { settleMutation(links.api.setRosterPanicMute(id, muted)) }

    private suspend fun write(
        wish: ScreenWish,
        mayKeep: Boolean = true,
    ): ScreenResult {
        val description = if (wish.landsHere) describeThisViewer() else null
        if (wish.landsHere && description == null) return ScreenResult.NO_VIEWER
        if (wish.video == PLACE_SELF && description?.video?.isEmpty() == true) {
            if (openStream == null) letGo()
            return ScreenResult.NO_DECODER
        }
        val body = buildScreenWriteBody(wish, mayKeep, description)
        val result = settle(links.api.write(id, body))
        val wasOffered = openStream != null
        if (!wasOffered && openStream == null) letGo()
        return classifyWriteResult(screen?.state, wish, result, wasOffered)
    }

    private fun buildScreenWriteBody(
        wish: ScreenWish,
        mayKeep: Boolean,
        description: ViewerDto?,
    ): ScreenWriteDto {
        val resolved = resolveWriteSettings(wish)
        if (resolved != null) controlState.updateAndGet { it.copy(activePacing = resolved.effective.pacing) }
        val sessionModeWire =
            resolved
                ?.effective
                ?.sessionMode
                ?.takeIf { it != StreamSessionModePreference.AUTO }
                ?.wire
        return ScreenWriteDto(
            app = wish.app,
            video = wish.video,
            audio = wish.audio,
            keep = if (mayKeep) streamToKeep(wish) else null,
            viewer = description,
            sessionMode = sessionModeWire,
            quickSettings = resolved?.toWireQuickSettings(includeAutoResets = false),
        )
    }

    private fun resolveWriteSettings(wish: ScreenWish): ResolvedStreamSettings? {
        if (!wish.landsHere && wish.app == null) return null
        val targetAppId = wish.app ?: screen?.state?.app?.id
        return links.streamSettings?.resolve(hostId = id, appId = targetAppId, liveSession = controlState.get().activeLiveOverride)
    }

    // The PC counts this device as showing or playing something and no viewer of the app does: one of
    // an earlier process did, or its stream could not be opened. Asked once for each answer.
    private suspend fun putRightAfter(result: ScreenResult): ScreenResult {
        val state = screen?.state
        val hasNoViewer = result !in NOT_ANSWERED && openStream == null
        val wish = if (hasNoViewer && state != null) takeOffThisDeviceWish(state) else null
        if (wish != null && !wish.isEmpty) {
            settle(links.api.write(id, ScreenWriteDto(video = wish.video, audio = wish.audio)))
        }
        return result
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
        val held = stage.held ?: links.viewers.bind()?.let(stage::hold) ?: return null
        return links.describe(held)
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
            is ScreenAnswer.VirtualDisplayLimitReached -> ScreenResult.VIRTUAL_DISPLAY_LIMIT_REACHED
            is ScreenAnswer.SessionStartedByOther -> ScreenResult.SESSION_STARTED_BY_OTHER
            is ScreenAnswer.VirtualDisplayDriverOutdated -> ScreenResult.VIRTUAL_DISPLAY_DRIVER_OUTDATED
            ScreenAnswer.TakeoverRequiresAdmin -> ScreenResult.TAKEOVER_REQUIRES_ADMIN
            ScreenAnswer.Forbidden -> ScreenResult.FORBIDDEN
            ScreenAnswer.EncoderCapacityExhausted -> ScreenResult.ENCODER_CAPACITY_EXHAUSTED
            is ScreenAnswer.Refused -> ScreenResult.REFUSED
        }

    private suspend fun settlePatch(
        answer: ScreenAnswer<StreamPatchResult>,
        description: ViewerDto?,
    ): ScreenResult =
        when (answer) {
            is ScreenAnswer.Ok -> applyAcceptedPatch(answer.value, description)
            ScreenAnswer.UnknownApp -> rereadAfter(ScreenResult.UNKNOWN_APP)
            ScreenAnswer.UnknownTarget -> rereadAfter(ScreenResult.UNKNOWN_TARGET)
            else -> screenResultForFailure(answer)
        }

    private suspend fun applyAcceptedPatch(
        patch: StreamPatchResult,
        description: ViewerDto?,
    ): ScreenResult {
        val rotated = patch.rotatedOffer?.let { offer -> description?.let(offer::toScreenStream) }
        if (patch.fastPath == 3 && rotated != null) {
            controlState.updateAndGet { it.copy(activeV8Stream = rotated) }
            followTheStream(rotated)
        } else {
            val currentV8 = controlState.get().activeV8Stream
            val current = currentV8 ?: openStream
            if (current != null) {
                val updated = applyPatchToV8Stream(current, patch)
                if (currentV8 != null) controlState.updateAndGet { it.copy(activeV8Stream = updated) }
                keep(updated)
            }
        }
        val fresh = links.api.read(id)
        if (fresh is ScreenAnswer.Ok) adopt(fresh.value)
        return ScreenResult.DONE
    }

    private suspend fun settleMutation(answer: ScreenAnswer<Unit>): ScreenResult =
        when (answer) {
            is ScreenAnswer.Ok -> {
                val fresh = links.api.read(id)
                if (fresh is ScreenAnswer.Ok) adopt(fresh.value)
                ScreenResult.DONE
            }
            ScreenAnswer.UnknownApp -> rereadAfter(ScreenResult.UNKNOWN_APP)
            ScreenAnswer.UnknownTarget -> rereadAfter(ScreenResult.UNKNOWN_TARGET)
            else -> screenResultForFailure(answer)
        }

    private suspend fun rereadAfter(result: ScreenResult): ScreenResult {
        val fresh = links.api.read(id)
        if (fresh is ScreenAnswer.Ok) adopt(fresh.value)
        return result
    }

    private fun adopt(rawState: ScreenState) {
        val (state, keptV8) = reconcileV8ScreenState(rawState, controlState.get().activeV8Stream)
        controlState.updateAndGet { it.copy(activeV8Stream = keptV8) }
        lastEpoch = state.epoch
        val now = access
        if (now != null && now.grant.granted) links.native.setScreenEpoch(now.handle, true, state.epoch)
        if (state.apps.isNotEmpty()) {
            links.rememberedApps?.put(
                RememberedScreenApps(id, state.apps.filterNot { it.hidden }.map { it.toRememberedScreenApp() }),
            )
        }
        links.screens.update(id, now?.grant ?: ScreenGrant.NotAsked) { it.copy(state = state) }
        followTheStream(state.stream)
        showTheEnd(newestEnd(state.ended))
    }

    private fun followTheStream(stream: ScreenStream?) {
        val held = stage.held
        when (val step = viewerStepFor(held?.viewer?.tag, held?.open?.id, held?.opened.orEmpty(), stream)) {
            ViewerStep.Nothing -> Unit
            // A socket bound for a write still in hand is not a stream that ended.
            ViewerStep.Close -> if (openStream != null) letGo()
            is ViewerStep.Keep -> keep(step.stream)
            is ViewerStep.Open -> open(step.stream)
        }
    }

    private fun keep(stream: ScreenStream) {
        synchronized(viewerControlLock) {
            val ctrl = controlState.get()
            if (stream.audioChannels != openStream?.audioChannels && stream.hasSound) {
                stage.held?.viewer?.setAudioChannels(stream.audioChannels)
            }
            if (stream.hasSound != openStream?.hasSound) {
                stage.held?.viewer?.setSound(stream.hasSound && !ctrl.effectiveSoundMuted)
            }
            if (openStream?.video != null && stream.video == null) stage.held?.viewer?.dropPicture()
            val nextFps = stream.video?.fps ?: 0
            if (nextFps > 0 && nextFps != openStream?.video?.fps) {
                stage.held?.viewer?.setPictureFrameRate(nextFps)
            }
            stage.note { it.copy(open = stream) }
        }
        publish { it?.copy(picture = stream.video, sound = stream.hasSound) }
    }

    private fun open(stream: ScreenStream) {
        stage.note { it.copy(opened = it.opened + stream.id) }
        val offer = links.offerFor(id, stream)
        val opened =
            synchronized(viewerControlLock) {
                val viewer = stage.held?.viewer
                if (offer == null || viewer == null) {
                    false
                } else {
                    val ctrl = controlState.get()
                    viewer.setSound(stream.hasSound && !ctrl.effectiveSoundMuted)
                    viewer.setPicturePacing(ctrl.activePacing.nativeCode)
                    val ok = viewer.open(offer)
                    if (ok) {
                        ownEnd = null
                        stage.note { it.copy(open = stream) }
                    }
                    ok
                }
            }
        if (!opened) return failTheViewing(stream)
        publish { Viewing(stream.id, stream.video, stream.hasSound) }
        links.onStreamOpened(id)
        links.watch(this, stream.id)
    }

    // This device's own failure. The PC records no ending for one that a device asks for, so this one
    // is remembered here, until it is read or something is viewed again.
    @Volatile private var ownEnd: EndedViewing? = null

    @Volatile private var acknowledgedEnd: Long? = null

    private fun failTheViewing(stream: ScreenStream) {
        letGo()
        val what = if (stream.video != null) EndedPart.PICTURE else EndedPart.SOUND
        ownEnd = EndedViewing(EndReason.VIEWER_FAILED, what, screen?.state?.app?.id, lastEpoch ?: 0)
        showTheEnd(ownEnd)
    }

    private fun newestEnd(said: EndedViewing?): EndedViewing? {
        val own = ownEnd ?: return said
        return if (said != null && said.epoch > own.epoch) said else own
    }

    // The PC names only endings this device did not ask for, and lets go of an old one itself, so what
    // it says is shown as it stands. A person who read it is not told twice.
    private fun showTheEnd(ended: EndedViewing?) {
        val unread = ended?.takeIf { it.epoch != acknowledgedEnd }
        links.screens.update(id, access?.grant ?: ScreenGrant.NotAsked) { it.copy(ended = unread) }
    }

    fun acknowledgeTheEnd() {
        val ended = screen?.ended ?: return
        acknowledgedEnd = ended.epoch
        ownEnd = null
        showTheEnd(null)
    }

    private fun isStillOpen(streamId: Long): Boolean = openStream?.id == streamId

    // Polls the viewer for as long as it runs: its phase for the interface, a decoder that shows
    // nothing, and the two moments only the PC's own state can explain, its END and a long silence.
    suspend fun watchTheViewer(streamId: Long) {
        var silentForMs = 0L
        var watching = isStillOpen(streamId)
        while (watching) {
            val status = status() ?: return
            publish { it?.copy(phase = status.phase, hostHidesItsScreen = status.hostHidesItsScreen) }
            if (status.phase == ViewerPhase.ENDED) return afterTheEnd(streamId, status)
            if (status.decoderSpent) return afterTheDecoder(streamId)
            val isSilent = status.phase == ViewerPhase.SILENT
            if (isSilent && silentForMs % SILENT_READ_EVERY_MS == 0L) read()
            silentForMs = if (isSilent) silentForMs + WATCH_EVERY_MS else 0L
            delay(WATCH_EVERY_MS)
            watching = isStillOpen(streamId)
        }
    }

    // The state holds what comes next: another stream, or the reason this one stopped. A PC that no
    // longer answers leaves the reason its last datagrams gave. Terminal stop reasons (e.g.
    // ADMIN_STOPPED) stay down without auto-reconnecting until explicit user action (ERR-WIRE-13).
    private suspend fun afterTheEnd(
        endedId: Long,
        status: ViewerStatus,
    ) {
        val reason = status.endReason
        if (isTerminalStayDownEndReason(reason) && reason != null) {
            turn.withLock {
                val ended = openStream
                if (ended?.id != endedId) return@withLock
                letGo()
                val what = if (ended.video != null) EndedPart.PICTURE else EndedPart.SOUND
                ownEnd = EndedViewing(reason, what, app = screen?.state?.app?.id, epoch = (lastEpoch ?: 0L) + 1L)
                showTheEnd(ownEnd)
            }
            return
        }
        val result = if (reason == EndReason.RESTARTED) readUntilReplaced(endedId) else read()
        turn.withLock {
            val ended = openStream
            if (ended?.id != endedId) return@withLock
            letGo()
            if (result != ScreenResult.DONE && reason != null) {
                val what = if (ended.video != null) EndedPart.PICTURE else EndedPart.SOUND
                showTheEnd(EndedViewing(reason, what, app = screen?.state?.app?.id, epoch = lastEpoch ?: 0))
            }
        }
    }

    // The next stream waits for this viewer and its socket for as long as a PC keeps one that nobody
    // opened.
    private suspend fun readUntilReplaced(endedId: Long): ScreenResult {
        var last = ScreenResult.UNREACHABLE
        withTimeoutOrNull(UNOPENED_STREAM_LIVES_MS) {
            var pause = FIRST_READ_PAUSE_MS
            var waiting = isStillOpen(endedId)
            while (waiting) {
                last = read()
                waiting = isStillOpen(endedId)
                if (waiting) {
                    delay(pause)
                    pause = minOf(pause * 2, LONGEST_READ_PAUSE_MS)
                    waiting = isStillOpen(endedId)
                }
            }
        }
        return last
    }

    // No way of starting this codec's decoder showed anything. The PC is asked once more, for the
    // other codec alone; when there is none, or it shows nothing either, the viewing has failed.
    private suspend fun afterTheDecoder(streamId: Long) =
        turn.withLock {
            val failed = openStream?.takeIf { it.id == streamId } ?: return@withLock
            val codec = failed.video?.codec ?: return@withLock
            stage.note { it.copy(spent = it.spent + codec) }
            if (screen?.state == null) return@withLock
            write(ScreenWish(video = PLACE_SELF), mayKeep = false)
            if (openStream?.id == streamId) failTheViewing(failed)
            putRightAfter(ScreenResult.DONE)
        }

    fun status(): ViewerStatus? = stage.held?.viewer?.status()

    fun readCursorInto(
        into: HardwareCursorState,
        rgbaScratch: ByteArray? = null,
    ): Boolean = stage.held?.viewer?.readCursorInto(into, rgbaScratch) == true

    fun readCursor(rgbaScratch: ByteArray? = null): HardwareCursorState? = stage.held?.viewer?.readCursor(rgbaScratch)

    // Local-only mute/unmute for transient OS audio focus (e.g. an incoming phone call): does not
    // tell the PC, so the stream keeps playing and sound returns as soon as the call finishes.
    fun setLocalSoundMuted(muted: Boolean) {
        synchronized(viewerControlLock) {
            val ctrl = controlState.updateAndGet { it.copy(transientLocalMuted = muted) }
            applyEffectiveLocalSoundLocked(ctrl)
        }
    }

    // Explicit user-controlled local mute from the Audio stream menu: independent of transient OS
    // audio focus so a finished phone call never overrides an intentional local mute.
    fun setUserLocalSoundMuted(muted: Boolean) {
        synchronized(viewerControlLock) {
            val ctrl = controlState.updateAndGet { it.copy(userLocalMuted = muted) }
            applyEffectiveLocalSoundLocked(ctrl)
        }
    }

    fun isUserLocalSoundMuted(): Boolean = controlState.get().userLocalMuted

    private fun applyEffectiveLocalSoundLocked(ctrl: ViewerControlState) {
        val open = openStream ?: return
        if (!open.hasSound) return
        stage.held?.viewer?.setSound(!ctrl.effectiveSoundMuted)
    }

    // Synchronously mutes local audio, detaches the viewer from ViewerStage, and clears viewing so
    // Main Thread never blocks joining native media threads (used by StreamingStop.stopEverything).
    fun detachViewerImmediately(): ScreenViewer? {
        val gone =
            synchronized(viewerControlLock) {
                stage.detachForClose()?.also { it.setSound(false) }
            }
        publish { null }
        return gone
    }

    suspend fun finishDetachedClose(viewer: ScreenViewer) {
        turn.withLock {
            stage.finishClose(viewer)
            if (stage.held == null) publish { null }
        }
    }

    private fun letGo() {
        synchronized(viewerControlLock) {
            controlState.updateAndGet {
                it.copy(
                    activeV8Stream = null,
                    activeLiveOverride = StreamSettingsOverride.EMPTY,
                    transientLocalMuted = false,
                    userLocalMuted = false,
                )
            }
            stage.letGo()
        }
        publish { null }
    }

    private fun publish(change: (Viewing?) -> Viewing?) {
        if (screen == null) return
        links.screens.update(id, access?.grant ?: ScreenGrant.NotAsked) { it.copy(viewing = change(it.viewing)) }
    }

    companion object {
        // Longer than a rekey or a reconnect takes, shorter than the 10 s a PC keeps a stream unheard.
        const val ACCESS_GRACE_MS = 8_000L
        const val FIRST_READ_PAUSE_MS = 250L

        // As often as a PC says an epoch again.
        const val LONGEST_READ_PAUSE_MS = 2_000L
        const val WATCH_EVERY_MS = 250L
        const val SILENT_READ_EVERY_MS = 5_000L
        const val UNOPENED_STREAM_LIVES_MS = 10_000L

        // The PC said nothing of its state, so there is nothing to put right by it.
        private val NOT_ANSWERED = setOf(ScreenResult.UNREACHABLE, ScreenResult.NOT_GRANTED, ScreenResult.REFUSED)
    }
}

private fun isTerminalReadAnswer(answer: ScreenAnswer<ScreenState>): Boolean =
    answer is ScreenAnswer.Ok ||
        answer === ScreenAnswer.NotGranted ||
        (answer is ScreenAnswer.Refused && answer.status == HttpURLConnection.HTTP_UNAUTHORIZED)

private fun classifyWriteResult(
    answered: ScreenState?,
    wish: ScreenWish,
    result: ScreenResult,
    wasOffered: Boolean,
): ScreenResult =
    when {
        result != ScreenResult.DONE -> result
        answered?.app == null -> ScreenResult.DONE
        wish.video == null && didSoundFail(wish.audio, answered) -> ScreenResult.NOTHING_PLAYABLE
        wish.landsHere && !wasOffered -> ScreenResult.NO_VIEWER
        else -> ScreenResult.DONE
    }
