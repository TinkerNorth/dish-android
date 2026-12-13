// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.repository.TrackpadPick
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishStatusMark
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Immutable
data class ControllerDetailUi(
    val slotId: String,
    val name: String,
    val transportLabel: String,
    val status: DishStatusUi,
    val isBound: Boolean,
    val isStreaming: Boolean,
    val boundHostLabel: String?,
    val emulateLabel: String?,
    val motionAvailable: Boolean,
    val motionEnabled: Boolean,
    val motionOffInSettings: Boolean,
    val rumbleAvailable: Boolean,
    val rumbleEnabled: Boolean,
    val rumbleOffInSettings: Boolean,
    val trackpadChoices: List<TrackpadPick>,
    val trackpadPick: TrackpadPick,
    val touchpadOffInSettings: Boolean,
    val micAvailable: Boolean,
    val micEnabled: Boolean,
    val micNeedsPermission: Boolean,
    val speakerAvailable: Boolean,
    val speakerEnabled: Boolean,
    val usbDirectCapable: Boolean,
    val usbDirectEnabled: Boolean,
    val showDeadzonesAndRemap: Boolean,
    val leftDeadzone: Float,
    val rightDeadzone: Float,
    val remapOverrideCount: Int,
    val features: List<FeaturePreviewChipUi>,
)

@Immutable
sealed interface ControllerDetailIntent {
    data object OpenBindingEditor : ControllerDetailIntent

    data object UnbindConfirmed : ControllerDetailIntent

    data object OpenButtonRemap : ControllerDetailIntent

    data object CheckButtons : ControllerDetailIntent

    data object OpenSettingsForwardedFeatures : ControllerDetailIntent

    data object RequestMicPermission : ControllerDetailIntent

    data class SetMotion(
        val enabled: Boolean,
    ) : ControllerDetailIntent

    data class SetRumble(
        val enabled: Boolean,
    ) : ControllerDetailIntent

    data class SetTrackpadPick(
        val pick: TrackpadPick,
    ) : ControllerDetailIntent

    data class SetMic(
        val enabled: Boolean,
    ) : ControllerDetailIntent

    data class SetSpeaker(
        val enabled: Boolean,
    ) : ControllerDetailIntent

    data class SetUsbDirect(
        val direct: Boolean,
    ) : ControllerDetailIntent

    data class SetDeadzones(
        val left: Float,
        val right: Float,
    ) : ControllerDetailIntent

    data object ResetDeadzones : ControllerDetailIntent
}

/**
 * Controller detail page (`ControllerPage`, D-70, D-71, M-13):
 * Immediate per-controller toggles (with "Off in Settings" link when globally overridden by D-4),
 * stick dead-zone sliders wired to native `SlotTable::setDeadzones`, button remap entry point,
 * live 12-feature matrix, and binding summary with split Unbind (confirm while streaming, immediate
 * with Undo toast when idle).
 */
@Composable
fun ControllerDetailScreen(
    ui: ControllerDetailUi,
    showBackButton: Boolean,
    onBack: () -> Unit,
    onIntent: (ControllerDetailIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmStreamingUnbind by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = showBackButton, onBack = onBack)

    Box(contentAlignment = Alignment.TopCenter, modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize()) {
            ControllerDetailHeader(
                name = ui.name,
                transportLabel = ui.transportLabel,
                showBackButton = showBackButton,
                onBack = onBack,
            )
            ControllerDetailBody(
                ui = ui,
                onIntent = onIntent,
                onRequestStreamingUnbind = { confirmStreamingUnbind = true },
            )
        }
    }

    if (confirmStreamingUnbind) {
        ConfirmStreamingUnbindDialog(
            controllerName = ui.name,
            hostName = ui.boundHostLabel.orEmpty(),
            onDismiss = { confirmStreamingUnbind = false },
            onConfirm = {
                confirmUnbindAndClose(
                    dismiss = { confirmStreamingUnbind = false },
                    onConfirm = { onIntent(ControllerDetailIntent.UnbindConfirmed) },
                )
            },
        )
    }
}

@Composable
private fun ControllerDetailBody(
    ui: ControllerDetailUi,
    onIntent: (ControllerDetailIntent) -> Unit,
    onRequestStreamingUnbind: () -> Unit,
) {
    LazyColumn(
        contentPadding = PaddingValues(horizontal = DishSpace.s8, vertical = DishSpace.s6),
        verticalArrangement = Arrangement.spacedBy(DishSpace.s6),
        modifier = Modifier.fillMaxSize(),
    ) {
        item(key = "binding") {
            ControllerBindingSummaryCard(
                ui = ui,
                onConfigure = { onIntent(ControllerDetailIntent.OpenBindingEditor) },
                onUnbindClick = {
                    handleUnbindClick(
                        isStreaming = ui.isStreaming,
                        onPromptConfirm = onRequestStreamingUnbind,
                        onUnbindNow = { onIntent(ControllerDetailIntent.UnbindConfirmed) },
                    )
                },
            )
        }
        item(key = "toggles") { ControllerTogglesCard(ui = ui, onIntent = onIntent) }
        if (ui.showDeadzonesAndRemap) {
            item(key = "tuning") { ControllerTuningCard(ui = ui, onIntent = onIntent) }
        }
        if (ui.features.isNotEmpty()) {
            item(key = "matrix") { FeaturePreviewCard(features = ui.features) }
        }
        item(key = "inspect") {
            OutlinedButton(
                onClick = { onIntent(ControllerDetailIntent.CheckButtons) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(text = stringResource(id = R.string.dish_check_buttons))
            }
        }
    }
}

@Composable
private fun ControllerDetailHeader(
    name: String,
    transportLabel: String,
    showBackButton: Boolean,
    onBack: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = DishSpace.s6, vertical = DishSpace.s4),
    ) {
        if (showBackButton) {
            IconButton(onClick = onBack) {
                Icon(
                    painter = painterResource(id = R.drawable.ic_chevron_left),
                    contentDescription = stringResource(id = R.string.action_back),
                    tint = DishTheme.colors.onSurface,
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(text = name, style = DishType.heading, color = DishTheme.colors.onSurface)
            Text(text = transportLabel, style = DishType.caption, color = DishTheme.colors.muted)
        }
    }
}

@Composable
private fun ControllerBindingSummaryCard(
    ui: ControllerDetailUi,
    onConfigure: () -> Unit,
    onUnbindClick: () -> Unit,
) {
    DishCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        ) {
            DishStatusMark(mark = ui.status.mark, tone = ui.status.tone)
            Text(text = ui.status.label, style = DishType.detail, color = DishTheme.colors.onSurface)
        }
        Spacer(modifier = Modifier.height(DishSpace.s4))
        Text(
            text = "${stringResource(id = R.string.dish_sends_to)}: ${ui.boundHostLabel ?: stringResource(id = R.string.dish_not_bound)}",
            style = DishType.detail,
            color = DishTheme.colors.onSurface,
        )
        if (ui.emulateLabel != null) {
            Spacer(modifier = Modifier.height(DishSpace.s2))
            Text(
                text = "${stringResource(id = R.string.dish_emulate_as)}: ${ui.emulateLabel}",
                style = DishType.caption,
                color = DishTheme.colors.muted,
            )
        }
        Spacer(modifier = Modifier.height(DishSpace.s6))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(DishSpace.s4)) {
            Button(onClick = onConfigure) {
                Text(text = stringResource(id = if (ui.isBound) R.string.dish_configure_binding else R.string.dish_bind))
            }
            if (ui.isBound) {
                OutlinedButton(onClick = onUnbindClick) {
                    Text(text = stringResource(id = R.string.dish_unbind))
                }
            }
        }
    }
}

@Composable
private fun ConfirmStreamingUnbindDialog(
    controllerName: String,
    hostName: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(id = R.string.unbind_streaming_title)) },
        text = { Text(text = stringResource(id = R.string.unbind_streaming_body, controllerName, hostName)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = stringResource(id = R.string.dish_unbind), color = DishTheme.colors.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(id = R.string.dish_cancel))
            }
        },
    )
}

private fun handleUnbindClick(
    isStreaming: Boolean,
    onPromptConfirm: () -> Unit,
    onUnbindNow: () -> Unit,
) {
    if (isStreaming) onPromptConfirm() else onUnbindNow()
}

private fun confirmUnbindAndClose(
    dismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    dismiss()
    onConfirm()
}
