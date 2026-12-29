// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.isVisible
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.tinkernorth.dish.core.model.CastTarget
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.ScreenPlace
import com.tinkernorth.dish.core.net.ScreenAnswer
import com.tinkernorth.dish.source.screen.ScreenController
import com.tinkernorth.dish.source.screen.ScreenResult
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.screens.PcDetailShowOnChoice
import com.tinkernorth.dish.ui.screens.PlayDestinationCastUi
import com.tinkernorth.dish.ui.screens.PlayDestinationSheet
import com.tinkernorth.dish.ui.screens.PlayDestinationSheetUi
import com.tinkernorth.dish.ui.screens.StreamRosterMemberUi
import com.tinkernorth.dish.ui.screens.StreamRosterSheet
import com.tinkernorth.dish.ui.screens.StreamRosterUi
import com.tinkernorth.dish.ui.theme.DishTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Coordinates the Protocol v8 in-stream `Move screen to…` destination sheet and Admin Host
 * `Viewers` roster sheet overlaid cleanly over the live [PlaySurfaceActivity] SurfaceView.
 */
@Stable
internal class PlaySurfaceMultiStreamController(
    private val activity: PlaySurfaceActivity,
    private val connectionId: String,
    private val screenController: ScreenController,
    private val onMovedToCast: () -> Unit,
    private val onLeaveStream: () -> Unit = {},
    private val onDismissOverlay: () -> Unit = {},
) {
    private val destinationOpen = MutableStateFlow(false)
    private val rosterOpen = MutableStateFlow(false)
    private var destinationContainer: ComposeView? = null
    private var rosterContainer: ComposeView? = null
    private var destinationInstalled = false
    private var rosterInstalled = false

    val isAnyOpen: Boolean get() = destinationOpen.value || rosterOpen.value

    fun openDestination(container: ComposeView) {
        destinationContainer = container
        if (!destinationInstalled) {
            destinationInstalled = true
            container.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            container.setContent { DestinationContent(onDismiss = ::handleDestinationDismiss) }
        }
        destinationOpen.value = true
        container.isVisible = true
    }

    fun closeDestination(container: ComposeView) {
        destinationOpen.value = false
        container.visibility = View.GONE
    }

    fun openRoster(container: ComposeView) {
        rosterContainer = container
        if (!rosterInstalled) {
            rosterInstalled = true
            container.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            container.setContent { RosterContent(onDismiss = ::handleRosterDismiss) }
        }
        rosterOpen.value = true
        container.isVisible = true
        activity.lifecycleScope.launch { screenController.refreshRoster(connectionId) }
    }

    private fun handleDestinationDismiss() {
        destinationContainer?.let(::closeDestination)
        onDismissOverlay()
    }

    private fun handleRosterDismiss() {
        rosterContainer?.let(::closeRoster)
        onDismissOverlay()
    }

    private fun leaveStreamFromRoster() {
        rosterContainer?.let(::closeRoster)
        onLeaveStream()
    }

    fun closeRoster(container: ComposeView) {
        rosterOpen.value = false
        container.visibility = View.GONE
    }

    fun closeAll(
        destinationContainer: ComposeView,
        rosterContainer: ComposeView,
    ): Boolean {
        var closed = false
        if (destinationOpen.value) {
            closeDestination(destinationContainer)
            closed = true
        }
        if (rosterOpen.value) {
            closeRoster(rosterContainer)
            closed = true
        }
        return closed
    }

    fun dispose() {
        destinationOpen.value = false
        rosterOpen.value = false
    }

    @Composable
    private fun DestinationContent(onDismiss: () -> Unit) {
        val visible by destinationOpen.collectAsStateWithLifecycle()
        if (!visible) return
        var targetsState by remember { mutableStateOf(CastTargetsPollState(searching = true)) }
        LaunchedEffect(connectionId) {
            targetsState = CastTargetsPollState(searching = true)
            screenController.castTargets(connectionId).collect { answer -> targetsState = reduceCastTargetsPoll(targetsState, answer) }
        }
        val pcName =
            activity.hub
                .summary(connectionId)
                ?.label
                .orEmpty()
        val ui =
            PlayDestinationSheetUi(
                pcName = pcName,
                currentChoice = PcDetailShowOnChoice.THIS_PHONE,
                searchingTvs = targetsState.searching,
                castBlocked = targetsState.castBlocked,
                targets =
                    targetsState.targets
                        .map { t ->
                            PlayDestinationCastUi(
                                id = t.id,
                                name = t.name,
                                model = t.model,
                                capabilityTier = t.capabilityTier,
                                nativeDish = t.nativeDish,
                                isSelected = false,
                            )
                        }.toDishList(),
            )
        DishTheme(darkTheme = true) {
            CompositionLocalProvider(LocalIsTelevision provides activity.tvFormFactor.isTelevision) {
                PlayDestinationSheet(
                    ui = ui,
                    onSelectOff = onLeaveStream,
                    onSelectThisDevice = onDismiss,
                    onSelectCast = { targetId -> moveToCastTarget(targetId, onDismiss) },
                    onDismiss = onDismiss,
                )
            }
        }
    }

    @Composable
    private fun RosterContent(onDismiss: () -> Unit) {
        val visible by rosterOpen.collectAsStateWithLifecycle()
        if (!visible) return
        RosterOverlayBody(onDismiss = onDismiss)
    }

    @Composable
    private fun RosterOverlayBody(onDismiss: () -> Unit) {
        val screens by screenController.screens.state.collectAsStateWithLifecycle()
        val state = screens[connectionId]?.state
        val multi = state?.multiStream
        val members =
            state
                ?.roster
                .orEmpty()
                .map { member ->
                    StreamRosterMemberUi(
                        streamId = member.streamId,
                        deviceName = member.deviceName,
                        displayName = member.displayName,
                        videoSummary = member.videoSummary,
                        inputMode = member.inputMode,
                        isSelf = member.isSelf,
                    )
                }.toDishList()
        val ui =
            StreamRosterUi(
                pcName =
                    activity.hub
                        .summary(connectionId)
                        ?.label
                        .orEmpty(),
                isAdmin = multi?.isAdmin == true,
                panicMuted = multi?.panicMuted == true,
                members = members,
            )
        DishTheme(darkTheme = true) {
            CompositionLocalProvider(LocalIsTelevision provides activity.tvFormFactor.isTelevision) {
                StreamRosterSheet(
                    ui = ui,
                    onCyclePolicy = ::cyclePolicy,
                    onRemoveViewer = ::removeViewer,
                    onTogglePanicMute = ::togglePanicMute,
                    onLeaveStream = ::leaveStreamFromRoster,
                    onDismiss = onDismiss,
                )
            }
        }
    }

    private fun moveToCastTarget(
        targetId: String,
        onDismiss: () -> Unit,
    ) {
        activity.lifecycleScope.launch {
            val result = screenController.playOnCast(connectionId, targetId)
            if (result == ScreenResult.DONE) {
                onDismiss()
                onMovedToCast()
            }
        }
    }

    private fun cyclePolicy(
        streamId: Long,
        nextMode: InputControlMode,
    ) {
        activity.lifecycleScope.launch {
            screenController.setStreamInputPolicy(connectionId, streamId, nextMode)
        }
    }

    private fun removeViewer(streamId: Long) {
        activity.lifecycleScope.launch {
            screenController.removeViewerStream(connectionId, streamId)
        }
    }

    private fun togglePanicMute(muted: Boolean) {
        activity.lifecycleScope.launch {
            screenController.setRosterPanicMute(connectionId, muted)
        }
    }
}

internal fun resolvePlayPolicyBadge(
    activity: PlaySurfaceActivity,
    screen: com.tinkernorth.dish.source.screen.PcScreen?,
): String? {
    val state = screen?.state ?: return null
    val self = state.roster.firstOrNull { it.isSelf } ?: return null
    return activity.getString(
        com.tinkernorth.dish.ui.screens
            .inputPolicyLabelRes(self.inputMode),
    )
}

internal fun canMoveScreenFromSurface(
    isMoonlight: Boolean,
    screen: com.tinkernorth.dish.source.screen.PcScreen?,
): Boolean = !isMoonlight && screen?.grant?.granted == true && screen.state?.video !is ScreenPlace.Cast

private data class CastTargetsPollState(
    val searching: Boolean = false,
    val castBlocked: Boolean = false,
    val targets: List<CastTarget> = emptyList(),
)

private fun reduceCastTargetsPoll(
    previous: CastTargetsPollState,
    answer: ScreenAnswer<com.tinkernorth.dish.core.model.CastTargets>,
): CastTargetsPollState =
    when (answer) {
        is ScreenAnswer.Ok ->
            CastTargetsPollState(
                searching = false,
                castBlocked = answer.value.castBlocked,
                targets = answer.value.targets,
            )
        else -> previous.copy(searching = false)
    }
