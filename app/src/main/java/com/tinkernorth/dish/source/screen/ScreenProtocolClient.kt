// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.composer.ScreenAsk
import com.tinkernorth.dish.composer.ScreenWish
import com.tinkernorth.dish.composer.applyPatchToV8Stream
import com.tinkernorth.dish.composer.didSoundFail
import com.tinkernorth.dish.composer.mergeStreamsRosterIntoState
import com.tinkernorth.dish.composer.screenWishFor
import com.tinkernorth.dish.composer.takeOffThisDeviceWish
import com.tinkernorth.dish.core.model.DisplayTargetRequestDto
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.PLACE_SELF
import com.tinkernorth.dish.core.model.PcScreen
import com.tinkernorth.dish.core.model.RememberedScreenApps
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.ScreenResult
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.ScreenWriteDto
import com.tinkernorth.dish.core.model.StreamAudioRouteV8
import com.tinkernorth.dish.core.model.StreamCreateOffer
import com.tinkernorth.dish.core.model.StreamPatchResult
import com.tinkernorth.dish.core.model.StreamSessionModePreference
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.ViewerDto
import com.tinkernorth.dish.core.model.toRememberedScreenApp
import com.tinkernorth.dish.core.model.toWireQuickSettings
import com.tinkernorth.dish.core.net.ScreenAnswer

/**
 * Executes serialized Satellite `/api/screen*` reads, writes, and Protocol v8 stream mutations
 * under [PcScreenSession]'s `turn` mutex, reconciling returned host state with [ScreenViewerSupervisor].
 */
internal class ScreenProtocolClient(
    private val id: String,
    private val links: PcScreenLinks,
    private val poller: ScreenGrantPoller,
    private val supervisor: ScreenViewerSupervisor,
) {
    private val screen: PcScreen? get() = links.screens.screenOf(id)

    suspend fun readSettlingTerminal(): Boolean {
        val answer = links.api.read(id)
        putRightAfter(settle(answer))
        return isTerminalReadAnswer(answer)
    }

    suspend fun read(): ScreenResult = putRightAfter(settle(links.api.read(id)))

    suspend fun refreshRoster(): ScreenResult {
        val answer = links.api.streamsRoster(id, supervisor.openStream?.id)
        return if (answer is ScreenAnswer.Ok) {
            val current = screen?.state
            if (current != null) {
                val merged = mergeStreamsRosterIntoState(current, answer.value)
                links.screens.update(id, poller.currentGrant) { it.copy(state = merged) }
            }
            ScreenResult.DONE
        } else {
            screenResultForFailure(answer)
        }
    }

    suspend fun closeApp(
        app: String,
        force: Boolean,
    ): ScreenResult = putRightAfter(settle(links.api.closeApp(id, app, force)))

    suspend fun perform(ask: ScreenAsk): ScreenResult {
        val first = if (screen?.state == null) settle(links.api.read(id)) else ScreenResult.DONE
        val state = screen?.state
        return when {
            first != ScreenResult.DONE -> first
            state == null -> ScreenResult.NOT_GRANTED
            else -> putRightAfter(write(screenWishFor(state, ask, holdsViewer = supervisor.openStream != null)))
        }
    }

    suspend fun applyLiveQuickSettings(
        resolved: ResolvedStreamSettings,
        liveOverride: StreamSettingsOverride,
    ): ScreenResult {
        supervisor.applyLivePacingAndOverride(liveOverride, resolved.effective.pacing)
        val open = supervisor.openStream ?: return ScreenResult.NO_VIEWER
        val description = supervisor.describeThisViewer() ?: return ScreenResult.NO_VIEWER
        if (screen?.state?.multiStream?.supported == true) {
            val patch = buildStreamPatchRequest(resolved = resolved)
            return putRightAfter(settlePatch(links.api.patchStream(id, open.id, patch), description))
        }
        val body =
            ScreenWriteDto(
                video = if (open.video != null) PLACE_SELF else null,
                keep = open.id,
                viewer = description,
                sessionMode = resolved.effective.sessionMode.wire,
                quickSettings = resolved.toWireQuickSettings(includeAutoResets = true),
            )
        return putRightAfter(settle(links.api.write(id, body)))
    }

    suspend fun switchStreamDisplay(displayId: String): ScreenResult {
        val open = supervisor.openStream ?: return ScreenResult.NO_VIEWER
        val patch = buildStreamPatchRequest(displayId = displayId)
        return putRightAfter(settlePatch(links.api.patchStream(id, open.id, patch), supervisor.describeThisViewer()))
    }

    suspend fun setStreamAudioRoute(route: StreamAudioRouteV8): ScreenResult {
        val open = supervisor.openStream
        if (screen?.state?.multiStream?.supported == true && open != null) {
            val patch = buildStreamPatchRequest(audioRoute = route)
            return putRightAfter(settlePatch(links.api.patchStream(id, open.id, patch), supervisor.describeThisViewer()))
        }
        val ask =
            when (route) {
                StreamAudioRouteV8.WITH_STREAM, StreamAudioRouteV8.BOTH -> ScreenAsk.GiveTheSoundBack
                StreamAudioRouteV8.DEVICE_ONLY -> ScreenAsk.TakeTheSoundHere
                StreamAudioRouteV8.PC_ONLY, StreamAudioRouteV8.OFF -> ScreenAsk.SilenceTheSound
            }
        val state = screen?.state ?: return ScreenResult.NOT_GRANTED
        return putRightAfter(write(screenWishFor(state, ask, holdsViewer = open != null)))
    }

    suspend fun createMultiStream(
        app: String?,
        displayTarget: DisplayTargetRequestDto,
        requestedInputMode: InputControlMode?,
        takeOver: Boolean,
        audioRoute: StreamAudioRouteV8,
    ): MultiStreamCreateOutcome {
        val description = supervisor.describeThisViewer() ?: return MultiStreamCreateOutcome(ScreenResult.NO_VIEWER)
        if (description.video.isEmpty()) {
            if (supervisor.openStream == null) supervisor.letGo()
            return MultiStreamCreateOutcome(ScreenResult.NO_DECODER)
        }
        val targetApp = app ?: screen?.state?.app?.id
        val resolved = links.streamSettings?.resolve(hostId = id, appId = targetApp, liveSession = supervisor.activeLiveOverride)
        if (resolved != null) supervisor.setActivePacing(resolved.effective.pacing)
        val req = buildStreamCreateRequest(app, displayTarget, requestedInputMode, takeOver, audioRoute, description, resolved)
        val answer = links.api.createStream(id, req)
        return if (answer is ScreenAnswer.Ok) {
            adoptCreatedMultiStream(answer.value, description)
        } else {
            if (supervisor.openStream == null) supervisor.letGo()
            multiStreamErrorOutcome(answer)
        }
    }

    suspend fun leaveStream(stopApp: Boolean): ScreenResult {
        val open = supervisor.openStream
        if (screen?.state?.multiStream?.supported == true && open != null) {
            supervisor.setActiveV8Stream(null)
            val answer = links.api.deleteStream(id, open.id, stopApp)
            supervisor.letGo()
            return settleMutation(answer)
        }
        val state = screen?.state ?: return ScreenResult.DONE
        return putRightAfter(write(screenWishFor(state, ScreenAsk.StopThePicture, holdsViewer = open != null)))
    }

    suspend fun setStreamInputPolicy(
        streamId: Long,
        mode: InputControlMode,
    ): ScreenResult = settleMutation(links.api.setStreamInputPolicy(id, streamId, mode))

    suspend fun removeViewerStream(streamId: Long): ScreenResult = settleMutation(links.api.deleteStream(id, streamId, stopApp = false))

    suspend fun setRosterPanicMute(muted: Boolean): ScreenResult = settleMutation(links.api.setRosterPanicMute(id, muted))

    suspend fun retryWithoutSpentCodec(streamId: Long) {
        val failed = supervisor.openStream?.takeIf { it.id == streamId } ?: return
        val codec = failed.video?.codec ?: return
        supervisor.markCodecSpent(codec)
        if (screen?.state == null) return
        write(ScreenWish(video = PLACE_SELF), mayKeep = false)
        if (supervisor.openStream?.id == streamId) supervisor.failTheViewing(failed)
        putRightAfter(ScreenResult.DONE)
    }

    private suspend fun adoptCreatedMultiStream(
        created: StreamCreateOffer,
        description: ViewerDto,
    ): MultiStreamCreateOutcome {
        val v8Stream = created.toScreenStream(description)
        if (v8Stream == null) {
            if (supervisor.openStream == null) supervisor.letGo()
            return MultiStreamCreateOutcome(ScreenResult.NO_VIEWER)
        }
        supervisor.setActiveV8Stream(v8Stream)
        supervisor.followTheStream(v8Stream)
        if (supervisor.openStream == null) {
            supervisor.setActiveV8Stream(null)
            supervisor.letGo()
            return MultiStreamCreateOutcome(ScreenResult.NO_VIEWER)
        }
        val fresh = links.api.read(id)
        if (fresh is ScreenAnswer.Ok) adopt(fresh.value)
        return MultiStreamCreateOutcome(ScreenResult.DONE)
    }

    private fun multiStreamErrorOutcome(answer: ScreenAnswer<*>): MultiStreamCreateOutcome {
        val result = screenResultForFailure(answer)
        return when (answer) {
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

    private suspend fun write(
        wish: ScreenWish,
        mayKeep: Boolean = true,
    ): ScreenResult {
        val description = if (wish.landsHere) supervisor.describeThisViewer() else null
        if (wish.landsHere && description == null) return ScreenResult.NO_VIEWER
        if (wish.video == PLACE_SELF && description?.video?.isEmpty() == true) {
            if (supervisor.openStream == null) supervisor.letGo()
            return ScreenResult.NO_DECODER
        }
        val body = buildScreenWriteBody(wish, mayKeep, description)
        val result = settle(links.api.write(id, body))
        val wasOffered = supervisor.openStream != null
        if (!wasOffered && supervisor.openStream == null) supervisor.letGo()
        return classifyWriteResult(screen?.state, wish, result, wasOffered)
    }

    private fun buildScreenWriteBody(
        wish: ScreenWish,
        mayKeep: Boolean,
        description: ViewerDto?,
    ): ScreenWriteDto {
        val resolved = resolveWriteSettings(wish)
        if (resolved != null) supervisor.setActivePacing(resolved.effective.pacing)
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
        return links.streamSettings?.resolve(hostId = id, appId = targetAppId, liveSession = supervisor.activeLiveOverride)
    }

    private suspend fun putRightAfter(result: ScreenResult): ScreenResult {
        val state = screen?.state
        val hasNoViewer = result !in NOT_ANSWERED && supervisor.openStream == null
        val wish = if (hasNoViewer && state != null) takeOffThisDeviceWish(state) else null
        if (wish != null && !wish.isEmpty) {
            settle(links.api.write(id, ScreenWriteDto(video = wish.video, audio = wish.audio)))
        }
        return result
    }

    private fun streamToKeep(wish: ScreenWish): Long? {
        val open = supervisor.openStream ?: return null
        val gainsAPicture = open.video == null && wish.video == PLACE_SELF
        return if (gainsAPicture) null else open.id
    }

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
        if (patch.fastPath == FAST_PATH_ROTATE && rotated != null) {
            supervisor.setActiveV8Stream(rotated)
            supervisor.followTheStream(rotated)
        } else {
            val currentV8 = supervisor.activeV8Stream
            val current = currentV8 ?: supervisor.openStream
            if (current != null) {
                val updated = applyPatchToV8Stream(current, patch)
                if (currentV8 != null) supervisor.setActiveV8Stream(updated)
                supervisor.keep(updated)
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
        val (state, keptV8) = reconcileV8ScreenState(rawState, supervisor.activeV8Stream)
        supervisor.setActiveV8Stream(keptV8)
        val now = poller.noteAdoptedEpoch(state.epoch)
        if (now != null && now.grant.granted) links.native.setScreenEpoch(now.handle, true, state.epoch)
        if (state.apps.isNotEmpty()) {
            links.rememberedApps?.put(
                RememberedScreenApps(id, state.apps.filterNot { it.hidden }.map { it.toRememberedScreenApp() }),
            )
        }
        links.screens.update(id, poller.currentGrant) { it.copy(state = state) }
        supervisor.followTheStream(state.stream)
        supervisor.showHostEnd(state.ended)
    }

    private companion object {
        const val FAST_PATH_ROTATE = 3
        val NOT_ANSWERED = setOf(ScreenResult.UNREACHABLE, ScreenResult.NOT_GRANTED, ScreenResult.REFUSED)
    }
}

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
