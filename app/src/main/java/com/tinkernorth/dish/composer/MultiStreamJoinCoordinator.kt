// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.DisplayTargetRequestDto
import com.tinkernorth.dish.core.model.DisplaysCatalog
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.MultiStreamMeta
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SeparateScreenReason
import com.tinkernorth.dish.core.model.StreamAudioRouteV8
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.source.screen.MultiStreamCreateOutcome
import com.tinkernorth.dish.source.screen.ScreenResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pure Layer-3 coordinator for Protocol v8 multi-stream join, virtual-screen creation, and TV
 * takeover prompts (D-112). Zero `android.*` or `R.string` imports; binds through narrow ports.
 */
@Singleton
class MultiStreamJoinCoordinator
    @Inject
    constructor(
        private val screenControl: ScreenControlPort,
        private val hub: BindingOrchestratorPort,
        private val localEndings: LocalEndingStore,
        private val scope: CoroutineScope,
    ) {
        private val _pendingJoin = MutableStateFlow<MultiStreamJoinPrompt?>(null)
        val pendingJoin: StateFlow<MultiStreamJoinPrompt?> = _pendingJoin.asStateFlow()

        private val _pendingTakeover = MutableStateFlow<TvTakeoverPrompt?>(null)
        val pendingTakeover: StateFlow<TvTakeoverPrompt?> = _pendingTakeover.asStateFlow()

        private val _events =
            MutableSharedFlow<PlayDomainEvent>(
                replay = 0,
                extraBufferCapacity = EVENT_BUFFER,
                onBufferOverflow = BufferOverflow.DROP_OLDEST,
            )
        val events: SharedFlow<PlayDomainEvent> = _events.asSharedFlow()

        fun showJoinPrompt(
            connectionId: String,
            appId: String,
            bindContext: PlayAutoBindContext,
            stateBefore: ScreenState,
            multi: MultiStreamMeta,
            activeStreams: Int,
        ) {
            val prompt = buildMultiStreamJoinPrompt(connectionId, bindContext.pcName, appId, stateBefore, multi, activeStreams, bindContext)
            _pendingJoin.value = prompt
            scope.launch { refreshJoinDisplays(connectionId) }
        }

        fun showTakeoverPrompt(
            connectionId: String,
            appId: String,
            bindContext: PlayAutoBindContext,
            videoBefore: ScreenPlace,
        ) {
            val currentPlace = (videoBefore as? ScreenPlace.Cast)?.name.orEmpty()
            _pendingTakeover.value =
                TvTakeoverPrompt(
                    connectionId = connectionId,
                    pcName = bindContext.pcName,
                    appId = appId,
                    currentPlaceLabel = currentPlace,
                    bindContext = bindContext,
                )
        }

        fun dismissJoin() {
            if (_pendingJoin.value != null) _pendingJoin.value = null
        }

        fun dismissTakeover() {
            if (_pendingTakeover.value != null) _pendingTakeover.value = null
        }

        fun consumeTakeoverPrompt(): TvTakeoverPrompt? {
            val current = _pendingTakeover.value ?: return null
            _pendingTakeover.value = null
            return current
        }

        fun onJoinActiveStream(
            connectionId: String,
            bindContext: PlayAutoBindContext,
        ) {
            localEndings.clear(connectionId)
            val live = resolvePcLiveSession(screenControl.screenOf(connectionId)?.state, viewingHere = false)
            launchJoin(
                prompt = buildLiveMultiStreamPrompt(connectionId, bindContext.pcName, live, bindContext),
                displayTarget = DisplayTargetRequestDto(mode = "attach", displayId = live.joinableDisplayId?.takeIf(String::isNotBlank)),
                requestedInputMode = inputModeForJoin(connectionId, bindContext),
                takeOver = false,
                omitApp = true,
                showPromptOnError = false,
            )
        }

        fun onStartNewScreen(
            connectionId: String,
            bindContext: PlayAutoBindContext,
            width: Int = DEFAULT_VIRTUAL_WIDTH,
            height: Int = DEFAULT_VIRTUAL_HEIGHT,
            refreshHz: Int = DEFAULT_VIRTUAL_REFRESH_HZ,
            hdr10: Boolean = false,
        ) {
            localEndings.clear(connectionId)
            val state = screenControl.screenOf(connectionId)?.state
            val live = resolvePcLiveSession(state, viewingHere = false)
            if (!live.canStartSeparateScreen && state?.multiStream != null) {
                showJoinPrompt(connectionId, live.activeAppId.orEmpty(), bindContext, state, state.multiStream, live.effectiveStreamCount)
                return
            }
            launchJoin(
                prompt = buildLiveMultiStreamPrompt(connectionId, bindContext.pcName, live, bindContext),
                displayTarget = virtualDisplayTargetOf(width, height, refreshHz, hdr10),
                requestedInputMode = InputControlMode.INTERACTIVE,
                takeOver = false,
                omitApp = false,
                showPromptOnError = true,
            )
        }

        fun joinWatchTogether() {
            val prompt = _pendingJoin.value ?: return
            val targetDisplay = prompt.fallbackDisplayId ?: prompt.activeDisplayId
            launchJoin(
                prompt = prompt,
                displayTarget = DisplayTargetRequestDto(mode = "attach", displayId = targetDisplay.ifBlank { null }),
                requestedInputMode = inputModeForJoin(prompt.connectionId, prompt.bindContext),
                takeOver = false,
                omitApp = true,
            )
        }

        fun joinCreateVirtualScreen(
            width: Int,
            height: Int,
            refreshHz: Int,
            hdr10: Boolean,
        ) {
            val prompt = _pendingJoin.value ?: return
            launchJoin(
                prompt = prompt,
                displayTarget = virtualDisplayTargetOf(width, height, refreshHz, hdr10),
                requestedInputMode = InputControlMode.INTERACTIVE,
                takeOver = false,
                omitApp = false,
            )
        }

        fun joinTakeOver() {
            val prompt = _pendingJoin.value ?: return
            launchJoin(
                prompt = prompt,
                displayTarget = DisplayTargetRequestDto(mode = "attach", displayId = prompt.activeDisplayId.ifBlank { null }),
                requestedInputMode = InputControlMode.INTERACTIVE,
                takeOver = true,
                omitApp = false,
            )
        }

        private suspend fun refreshJoinDisplays(connectionId: String) {
            val catalog = (screenControl.fetchDisplays(connectionId) as? ScreenAnswer.Ok)?.value ?: return
            _pendingJoin.update { current -> mergeDisplaysCatalogIntoPrompt(current, connectionId, catalog) }
        }

        private fun launchJoin(
            prompt: MultiStreamJoinPrompt,
            displayTarget: DisplayTargetRequestDto,
            requestedInputMode: InputControlMode,
            takeOver: Boolean,
            omitApp: Boolean = false,
            showPromptOnError: Boolean = true,
        ) {
            if (showPromptOnError) {
                _pendingJoin.value = prompt.copy(isBusy = true, virtualLimitReached = false)
            }
            scope.launch {
                val outcome =
                    screenControl.createMultiStream(
                        id = prompt.connectionId,
                        app = if (omitApp) null else prompt.appId.takeIf(String::isNotBlank),
                        displayTarget = displayTarget,
                        requestedInputMode = requestedInputMode,
                        takeOver = takeOver,
                        audioRoute = StreamAudioRouteV8.WITH_STREAM,
                    )
                applySettlement(prompt, settleMultiStreamJoinOutcome(prompt, outcome))
            }
        }

        private fun applySettlement(
            prompt: MultiStreamJoinPrompt,
            settlement: MultiStreamJoinSettlement,
        ) {
            when (settlement) {
                MultiStreamJoinSettlement.Opened -> {
                    _pendingJoin.value = null
                    val ctx = prompt.bindContext
                    val token = applyPlayAutoBind(hub, prompt.connectionId, ctx.pcName, ctx.candidates, ctx.usedSlots, ctx.maxSlots)
                    if (token != null) Unit
                    val emitted = _events.tryEmit(PlayDomainEvent.OpenPlaySurface(prompt.connectionId))
                    if (emitted) Unit
                }
                is MultiStreamJoinSettlement.UpdatePrompt -> _pendingJoin.value = settlement.nextPrompt
                is MultiStreamJoinSettlement.ShowNotice -> {
                    _pendingJoin.value = null
                    val emitted = _events.tryEmit(PlayDomainEvent.ShowNotice(settlement.notice))
                    if (emitted) Unit
                }
                is MultiStreamJoinSettlement.Failed -> {
                    _pendingJoin.value = null
                    val epoch = screenControl.screenOf(prompt.connectionId)?.state?.epoch ?: 0L
                    localEndings.record(prompt.connectionId, settlement.reason, settlement.app, epoch)
                }
            }
        }

        private companion object {
            const val EVENT_BUFFER = 8
            const val DEFAULT_VIRTUAL_WIDTH = 1920
            const val DEFAULT_VIRTUAL_HEIGHT = 1080
            const val DEFAULT_VIRTUAL_REFRESH_HZ = 60
        }
    }

private fun inputModeForJoin(
    connectionId: String,
    bindContext: PlayAutoBindContext,
): InputControlMode =
    if (bindContext.candidates.any { it.isPhysical || it.boundConnectionId == connectionId }) {
        InputControlMode.GAMEPAD_ONLY
    } else {
        InputControlMode.VIEW_ONLY
    }

internal fun mergeDisplaysCatalogIntoPrompt(
    prompt: MultiStreamJoinPrompt?,
    connectionId: String,
    catalog: DisplaysCatalog,
): MultiStreamJoinPrompt? {
    if (prompt == null || prompt.connectionId != connectionId) return prompt
    val activeDisplay =
        prompt.activeDisplayId.ifBlank {
            catalog.displays
                .firstOrNull { it.active }
                ?.id
                .orEmpty()
        }
    return prompt.copy(
        activeDisplayId = activeDisplay,
        canCreateVirtual = catalog.canStartSeparateScreen || catalog.virtualDisplayDriver.canCreateVirtual,
        separateScreenReason = catalog.unavailableReason ?: prompt.separateScreenReason,
    )
}

internal fun buildLiveMultiStreamPrompt(
    connectionId: String,
    pcName: String,
    live: PcLiveSessionState,
    bindContext: PlayAutoBindContext = PlayAutoBindContext(pcName, emptyList(), 0, 0),
): MultiStreamJoinPrompt =
    MultiStreamJoinPrompt(
        connectionId = connectionId,
        pcName = pcName,
        appId = live.activeAppId.orEmpty(),
        appName = live.activeAppName.orEmpty(),
        activeDisplayId = live.joinableDisplayId.orEmpty(),
        activeViewerCount = live.effectiveStreamCount,
        canCreateVirtual = live.canStartSeparateScreen,
        isAdmin = live.isAdmin,
        separateScreenReason = live.separateScreenReason,
        bindContext = bindContext,
    )

internal fun virtualDisplayTargetOf(
    width: Int,
    height: Int,
    refreshHz: Int,
    hdr10: Boolean,
): DisplayTargetRequestDto =
    DisplayTargetRequestDto(
        mode = "create_virtual",
        width = width.takeIf { it > 0 },
        height = height.takeIf { it > 0 },
        refreshHz = refreshHz.takeIf { it > 0 },
        hdr10 = hdr10,
    )

internal fun buildMultiStreamJoinPrompt(
    connectionId: String,
    pcName: String,
    appId: String,
    stateBefore: ScreenState,
    multi: MultiStreamMeta,
    activeStreams: Int,
    bindContext: PlayAutoBindContext = PlayAutoBindContext(pcName, emptyList(), 0, 0),
): MultiStreamJoinPrompt {
    val activeDisplay =
        stateBefore.sessions.firstOrNull { it.joinable }?.displayId
            ?: stateBefore.streams.firstOrNull()?.displayId
            ?: stateBefore.displays.firstOrNull { it.active }?.id
            ?: ""
    val appName =
        stateBefore.apps
            .firstOrNull { it.id == appId }
            ?.name
            .orEmpty()
    return MultiStreamJoinPrompt(
        connectionId = connectionId,
        pcName = pcName,
        appId = appId,
        appName = appName,
        activeDisplayId = activeDisplay,
        activeViewerCount = activeStreams,
        canCreateVirtual = multi.canStartSeparateScreen || multi.virtualDisplayDriver.canCreateVirtual,
        isAdmin = multi.isAdmin,
        separateScreenReason = multi.separateScreenReason,
        bindContext = bindContext,
    )
}

internal sealed interface MultiStreamJoinSettlement {
    data object Opened : MultiStreamJoinSettlement

    data class UpdatePrompt(
        val nextPrompt: MultiStreamJoinPrompt,
    ) : MultiStreamJoinSettlement

    data class ShowNotice(
        val notice: PlayDomainNotice,
    ) : MultiStreamJoinSettlement

    data class Failed(
        val reason: EndReason,
        val app: String?,
    ) : MultiStreamJoinSettlement
}

internal fun settleMultiStreamJoinOutcome(
    prompt: MultiStreamJoinPrompt,
    outcome: MultiStreamCreateOutcome,
): MultiStreamJoinSettlement =
    when (outcome.result) {
        ScreenResult.DONE -> MultiStreamJoinSettlement.Opened
        ScreenResult.VIRTUAL_DISPLAY_LIMIT_REACHED ->
            MultiStreamJoinSettlement.UpdatePrompt(
                prompt.copy(
                    isBusy = false,
                    canCreateVirtual = false,
                    virtualLimitReached = true,
                    separateScreenReason = SeparateScreenReason.LIMIT_REACHED,
                    fallbackDisplayId = outcome.fallbackDisplayId ?: prompt.activeDisplayId,
                ),
            )
        ScreenResult.VIRTUAL_DISPLAY_DRIVER_OUTDATED ->
            MultiStreamJoinSettlement.UpdatePrompt(
                prompt.copy(
                    isBusy = false,
                    canCreateVirtual = false,
                    virtualLimitReached = false,
                    separateScreenReason = SeparateScreenReason.DRIVER_OUTDATED,
                    fallbackDisplayId = outcome.fallbackDisplayId ?: prompt.activeDisplayId,
                ),
            )
        ScreenResult.SESSION_STARTED_BY_OTHER ->
            MultiStreamJoinSettlement.UpdatePrompt(
                prompt.copy(
                    isBusy = false,
                    fallbackDisplayId = outcome.fallbackDisplayId ?: prompt.activeDisplayId,
                ),
            )
        ScreenResult.ENCODER_CAPACITY_EXHAUSTED ->
            MultiStreamJoinSettlement.ShowNotice(PlayDomainNotice.EncoderCapacityExhausted)
        else ->
            MultiStreamJoinSettlement.Failed(
                reason = EndReason.VIEWER_FAILED,
                app = prompt.appId.takeIf(String::isNotBlank),
            )
    }
