// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.nextCycle
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishModalBottomSheet
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.LocalDishModalGuard
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.TV_HALO_GUTTER
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.requestFocusWithRetry
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Immutable
internal data class StreamRosterMemberUi(
    val streamId: Long,
    val deviceName: String,
    val displayName: String,
    val videoSummary: String,
    val inputMode: InputControlMode,
    val isSelf: Boolean,
)

@Immutable
internal data class StreamRosterUi(
    val pcName: String,
    val isAdmin: Boolean,
    val panicMuted: Boolean,
    val members: DishList<StreamRosterMemberUi>,
)

@StringRes
internal fun inputPolicyLabelRes(mode: InputControlMode): Int =
    when (mode) {
        InputControlMode.INTERACTIVE -> R.string.policy_interactive
        InputControlMode.GAMEPAD_ONLY -> R.string.policy_gamepad_only
        InputControlMode.VIEW_ONLY -> R.string.policy_view_only
    }

@Composable
internal fun InputPolicyPill(
    mode: InputControlMode,
    modifier: Modifier = Modifier,
) {
    val colors = DishTheme.colors
    val border =
        when (mode) {
            InputControlMode.INTERACTIVE -> colors.primary
            InputControlMode.GAMEPAD_ONLY -> colors.success
            InputControlMode.VIEW_ONLY -> colors.outlineStrong
        }
    val textColor =
        when (mode) {
            InputControlMode.INTERACTIVE -> colors.primary
            InputControlMode.GAMEPAD_ONLY -> colors.success
            InputControlMode.VIEW_ONLY -> colors.mutedStrong
        }
    DishText(
        text = stringResource(id = inputPolicyLabelRes(mode)),
        style = DishType.caption,
        color = textColor,
        maxLines = 1,
        modifier =
            modifier
                .drawDishSurface(
                    shape = DishShape.chip,
                    fillColor = colors.surfaceDim,
                    borderColor = border,
                ).padding(horizontal = DishSpace.s4, vertical = DishSpace.s2),
    )
}

/**
 * Protocol v8 Admin Host Roster sheet for inspecting active streams, cycling guest input policies
 * (`Interactive` / `Gamepad only` / `View only`), removing viewers, and toggling Panic Mute.
 */
@Composable
internal fun StreamRosterSheet(
    ui: StreamRosterUi,
    onCyclePolicy: (streamId: Long, nextMode: InputControlMode) -> Unit,
    onRemoveViewer: (streamId: Long) -> Unit,
    onTogglePanicMute: (muted: Boolean) -> Unit,
    onDismiss: () -> Unit,
    onLeaveStream: (() -> Unit)? = null,
) {
    if (LocalIsTelevision.current) {
        TvStreamRosterDrawer(
            ui = ui,
            onCyclePolicy = onCyclePolicy,
            onRemoveViewer = onRemoveViewer,
            onTogglePanicMute = onTogglePanicMute,
            onLeaveStream = onLeaveStream,
            onDismiss = onDismiss,
        )
        return
    }
    DishModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = DishTheme.colors.surfaceFloating,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = DishSpace.s8, vertical = DishSpace.s4),
        ) {
            DishEyebrow(text = ui.pcName)
            DishText(
                text = stringResource(id = R.string.multistream_active_streams),
                style = DishType.title,
                color = DishTheme.colors.onSurface,
            )
            StreamRosterBody(
                ui = ui,
                onCyclePolicy = onCyclePolicy,
                onRemoveViewer = onRemoveViewer,
                onTogglePanicMute = onTogglePanicMute,
                onLeaveStream = onLeaveStream,
            )
            Spacer(modifier = Modifier.height(DishSpace.s4))
        }
    }
}

@Composable
private fun TvStreamRosterDrawer(
    ui: StreamRosterUi,
    onCyclePolicy: (streamId: Long, nextMode: InputControlMode) -> Unit,
    onRemoveViewer: (streamId: Long) -> Unit,
    onTogglePanicMute: (muted: Boolean) -> Unit,
    onLeaveStream: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    LocalDishModalGuard.current()
    BackHandler(enabled = true, onBack = onDismiss)
    val colors = DishTheme.colors
    val doneFocus = remember { FocusRequester() }
    val scrimInteraction = remember { MutableInteractionSource() }
    val panelInteraction = remember { MutableInteractionSource() }
    LaunchedEffect(ui.pcName) { doneFocus.requestFocusWithRetry() }
    Box(modifier = Modifier.fillMaxSize().background(colors.scrim)) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .clickable(interactionSource = scrimInteraction, indication = null, onClick = onDismiss),
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier =
                Modifier
                    .align(Alignment.CenterEnd)
                    .width(DishLayout.tvDrawerWidth)
                    .fillMaxHeight()
                    .padding(TV_HALO_GUTTER)
                    .clip(DishShape.card)
                    .drawDishSurface(DishShape.card, colors.surfaceFloating, colors.outline)
                    .clickable(interactionSource = panelInteraction, indication = null, onClick = ::noopRosterDrawerClick)
                    .focusGroup()
                    .verticalScroll(rememberScrollState())
                    .padding(DishSpace.s6),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    DishEyebrow(text = ui.pcName)
                    DishText(
                        text = stringResource(id = R.string.multistream_active_streams),
                        style = DishType.heading,
                        color = colors.onSurface,
                    )
                }
                DishTextButton(
                    text = stringResource(id = R.string.dish_done),
                    onClick = onDismiss,
                    modifier = Modifier.focusRequester(doneFocus),
                )
            }
            StreamRosterBody(
                ui = ui,
                onCyclePolicy = onCyclePolicy,
                onRemoveViewer = onRemoveViewer,
                onTogglePanicMute = onTogglePanicMute,
                onLeaveStream = onLeaveStream,
            )
        }
    }
}

@Composable
private fun StreamRosterBody(
    ui: StreamRosterUi,
    onCyclePolicy: (streamId: Long, nextMode: InputControlMode) -> Unit,
    onRemoveViewer: (streamId: Long) -> Unit,
    onTogglePanicMute: (muted: Boolean) -> Unit,
    onLeaveStream: (() -> Unit)?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s4)) {
        if (ui.isAdmin) {
            val panicLabelRes =
                if (ui.panicMuted) R.string.dish_resume_guest_input else R.string.multistream_pause_guest_input
            DishTonalButton(
                text = stringResource(id = panicLabelRes),
                onClick = { onTogglePanicMute(!ui.panicMuted) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        ui.members.forEach { member ->
            key(member.streamId) {
                StreamRosterMemberCard(
                    member = member,
                    canManage = ui.isAdmin && !member.isSelf,
                    onCyclePolicy = { onCyclePolicy(member.streamId, member.inputMode.nextCycle()) },
                    onRemoveViewer = { onRemoveViewer(member.streamId) },
                    onLeaveStream = if (member.isSelf) onLeaveStream else null,
                )
            }
        }
    }
}

@Composable
private fun StreamRosterMemberCard(
    member: StreamRosterMemberUi,
    canManage: Boolean,
    onCyclePolicy: () -> Unit,
    onRemoveViewer: () -> Unit,
    onLeaveStream: (() -> Unit)?,
) {
    DishCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                DishText(
                    text = member.deviceName,
                    style = DishType.heading,
                    color = DishTheme.colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOf(member.displayName, member.videoSummary).filter(String::isNotBlank).joinToString(" · ")
                if (meta.isNotBlank()) {
                    DishText(
                        text = meta,
                        style = DishType.caption,
                        color = DishTheme.colors.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            InputPolicyPill(mode = member.inputMode)
        }
        if (onLeaveStream != null) {
            Spacer(modifier = Modifier.height(DishSpace.s3))
            DishSecondaryButton(
                text = stringResource(id = R.string.dish_leave_stream),
                onClick = onLeaveStream,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (canManage) {
            Spacer(modifier = Modifier.height(DishSpace.s3))
            Row(
                horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
                modifier = Modifier.fillMaxWidth(),
            ) {
                DishSecondaryButton(
                    text = stringResource(id = inputPolicyLabelRes(member.inputMode.nextCycle())),
                    onClick = onCyclePolicy,
                    modifier = Modifier.weight(1f),
                )
                DishTextButton(
                    text = stringResource(id = R.string.multistream_remove_viewer),
                    contentColor = DishTheme.colors.error,
                    onClick = onRemoveViewer,
                )
            }
        }
    }
}

private fun noopRosterDrawerClick() = Unit
