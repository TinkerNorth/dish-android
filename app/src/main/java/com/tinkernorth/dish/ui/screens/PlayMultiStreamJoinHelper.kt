// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.PcLiveSessionState
import com.tinkernorth.dish.composer.resolvePcLiveSession
import com.tinkernorth.dish.core.model.DisplayTargetRequestDto
import com.tinkernorth.dish.core.model.EndReason
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.MultiStreamMeta
import com.tinkernorth.dish.core.model.ScreenState
import com.tinkernorth.dish.core.model.SeparateScreenReason
import com.tinkernorth.dish.core.net.sendWakeOnLan
import com.tinkernorth.dish.source.screen.MultiStreamCreateOutcome
import com.tinkernorth.dish.source.screen.ScreenResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun PlaySessionCoordinator.onJoinActiveStream(
    connectionId: String,
    bindContext: PlayAutoBindContext,
) {
    clearLocalEnding(connectionId)
    clearPendingPlay(connectionId)
    val live = resolvePcLiveSession(screenController.screens.screenOf(connectionId)?.state, viewingHere = false)
    launchMultiStreamJoin(
        prompt = buildLiveMultiStreamPrompt(connectionId, bindContext.pcName, live, bindContext),
        ctx = bindContext,
        displayTarget = DisplayTargetRequestDto(mode = "attach", displayId = live.joinableDisplayId?.takeIf(String::isNotBlank)),
        requestedInputMode =
            if (bindContext.candidates.any { it.isPhysical || it.boundConnectionId == connectionId }) {
                InputControlMode.GAMEPAD_ONLY
            } else {
                InputControlMode.VIEW_ONLY
            },
        takeOver = false,
        omitApp = true,
        showPromptOnError = false,
    )
}

fun PlaySessionCoordinator.onStartNewScreen(
    connectionId: String,
    bindContext: PlayAutoBindContext,
    width: Int = 1920,
    height: Int = 1080,
    refreshHz: Int = 60,
    hdr10: Boolean = false,
) {
    clearLocalEnding(connectionId)
    clearPendingPlay(connectionId)
    val state = screenController.screens.screenOf(connectionId)?.state
    val live = resolvePcLiveSession(state, viewingHere = false)
    if (!live.canStartSeparateScreen && state?.multiStream != null) {
        showMultiStreamJoinPrompt(
            connectionId,
            live.activeAppId.orEmpty(),
            bindContext,
            state,
            state.multiStream,
            live.effectiveStreamCount,
        )
        return
    }
    launchMultiStreamJoin(
        prompt = buildLiveMultiStreamPrompt(connectionId, bindContext.pcName, live, bindContext),
        ctx = bindContext,
        displayTarget = virtualDisplayTargetOf(width, height, refreshHz, hdr10),
        requestedInputMode = InputControlMode.INTERACTIVE,
        takeOver = false,
        omitApp = false,
        showPromptOnError = true,
    )
}

fun PlaySessionCoordinator.joinWatchTogether() {
    val prompt = state.value.pendingMultiStreamJoin ?: return
    val ctx = prompt.bindContext
    val targetDisplay = prompt.fallbackDisplayId ?: prompt.activeDisplayId
    launchMultiStreamJoin(
        prompt = prompt,
        ctx = ctx,
        displayTarget = DisplayTargetRequestDto(mode = "attach", displayId = targetDisplay.ifBlank { null }),
        requestedInputMode =
            if (ctx.candidates.any { it.isPhysical || it.boundConnectionId == prompt.connectionId }) {
                InputControlMode.GAMEPAD_ONLY
            } else {
                InputControlMode.VIEW_ONLY
            },
        takeOver = false,
        omitApp = true,
    )
}

fun PlaySessionCoordinator.joinCreateVirtualScreen(
    width: Int,
    height: Int,
    refreshHz: Int,
    hdr10: Boolean,
) {
    val prompt = state.value.pendingMultiStreamJoin ?: return
    val ctx = prompt.bindContext
    launchMultiStreamJoin(
        prompt = prompt,
        ctx = ctx,
        displayTarget = virtualDisplayTargetOf(width, height, refreshHz, hdr10),
        requestedInputMode = InputControlMode.INTERACTIVE,
        takeOver = false,
        omitApp = false,
    )
}

fun PlaySessionCoordinator.joinTakeOver() {
    val prompt = state.value.pendingMultiStreamJoin ?: return
    val ctx = prompt.bindContext
    launchMultiStreamJoin(
        prompt = prompt,
        ctx = ctx,
        displayTarget = DisplayTargetRequestDto(mode = "attach", displayId = prompt.activeDisplayId.ifBlank { null }),
        requestedInputMode = InputControlMode.INTERACTIVE,
        takeOver = true,
        omitApp = false,
    )
}

fun PlaySessionCoordinator.wakePc(
    connectionId: String,
    macAddress: String,
    hostIp: String?,
) {
    replaceWakeJob(connectionId) {
        scope.launch {
            val sent = withContext(Dispatchers.IO) { sendWakeOnLan(macAddress, hostIp) }
            if (!sent) return@launch
            var elapsedMs = 0L
            while (elapsedMs < WOL_POLL_BUDGET_MS) {
                hub.reconnectForThePerson(connectionId)
                delay(WOL_RECONNECT_POLL_MS)
                elapsedMs += WOL_RECONNECT_POLL_MS
                if (screenController.screens.screenOf(connectionId)?.state != null) break
            }
        }
    }
}

private const val WOL_POLL_BUDGET_MS = 15_000L
private const val WOL_RECONNECT_POLL_MS = 5_000L

internal fun buildLiveMultiStreamPrompt(
    connectionId: String,
    pcName: String,
    live: PcLiveSessionState,
    bindContext: PlayAutoBindContext = PlayAutoBindContext(pcName, emptyList(), 0, 0),
): MultiStreamJoinPromptUi =
    MultiStreamJoinPromptUi(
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

internal fun buildMultiStreamJoinPromptUi(
    connectionId: String,
    pcName: String,
    appId: String,
    stateBefore: ScreenState,
    multi: MultiStreamMeta,
    activeStreams: Int,
    bindContext: PlayAutoBindContext = PlayAutoBindContext(pcName, emptyList(), 0, 0),
): MultiStreamJoinPromptUi {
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
    return MultiStreamJoinPromptUi(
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
        val nextPrompt: MultiStreamJoinPromptUi,
    ) : MultiStreamJoinSettlement

    data class ShowNotice(
        val messageRes: Int,
    ) : MultiStreamJoinSettlement

    data class Failed(
        val reason: EndReason,
        val app: String?,
    ) : MultiStreamJoinSettlement
}

internal fun settleMultiStreamJoinOutcome(
    prompt: MultiStreamJoinPromptUi,
    outcome: MultiStreamCreateOutcome,
): MultiStreamJoinSettlement =
    when (outcome.result) {
        ScreenResult.DONE -> MultiStreamJoinSettlement.Opened
        ScreenResult.VIRTUAL_DISPLAY_LIMIT_REACHED ->
            MultiStreamJoinSettlement.UpdatePrompt(
                prompt.copy(
                    isBusy = false,
                    canCreateVirtual = false,
                    virtualLimitError = "",
                    separateScreenReason = SeparateScreenReason.LIMIT_REACHED,
                    fallbackDisplayId = outcome.fallbackDisplayId ?: prompt.activeDisplayId,
                ),
            )
        ScreenResult.VIRTUAL_DISPLAY_DRIVER_OUTDATED ->
            MultiStreamJoinSettlement.UpdatePrompt(
                prompt.copy(
                    isBusy = false,
                    canCreateVirtual = false,
                    virtualLimitError = null,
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
            MultiStreamJoinSettlement.ShowNotice(R.string.multistream_encoder_shared_note)
        else ->
            MultiStreamJoinSettlement.Failed(
                reason = EndReason.VIEWER_FAILED,
                app = prompt.appId.takeIf(String::isNotBlank),
            )
    }
