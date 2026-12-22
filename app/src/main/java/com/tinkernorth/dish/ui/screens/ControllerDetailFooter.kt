// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.dishBottomChromePadding
import com.tinkernorth.dish.ui.kit.dishConfirm
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme

@Composable
internal fun EditBindingFooter(
    ui: EditBindingUi,
    showBackButton: Boolean,
    onBack: () -> Unit,
    onIntent: (EditBindingIntent) -> Unit,
    onRequestStreamingUnbind: () -> Unit,
) {
    Surface(
        color = DishTheme.colors.surface,
        modifier = Modifier.fillMaxWidth().dishBottomChromePadding(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(color = DishTheme.colors.outlineSubtle)
            if (!ui.controllerPresent) {
                GoneFooterActions(
                    isBound = ui.isBound,
                    showBackButton = showBackButton,
                    onBack = onBack,
                    onUnbind = { onIntent(EditBindingIntent.UnbindConfirmed) },
                )
            } else {
                ConnectedFooterActions(
                    ui = ui,
                    onCancel = onBack,
                    onIntent = onIntent,
                    onRequestStreamingUnbind = onRequestStreamingUnbind,
                )
            }
        }
    }
}

@Composable
private fun GoneFooterActions(
    isBound: Boolean,
    showBackButton: Boolean,
    onBack: () -> Unit,
    onUnbind: () -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
        modifier = Modifier.fillMaxWidth().padding(horizontal = DishSpace.s8, vertical = DishSpace.s4),
    ) {
        if (showBackButton) {
            DishSecondaryButton(
                text = stringResource(id = R.string.action_back),
                onClick = onBack,
                modifier = Modifier.weight(1f),
            )
        }
        if (isBound) {
            DishPrimaryButton(
                text = stringResource(id = R.string.dish_unbind),
                onClick = onUnbind,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ConnectedFooterActions(
    ui: EditBindingUi,
    onCancel: () -> Unit,
    onIntent: (EditBindingIntent) -> Unit,
    onRequestStreamingUnbind: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val primaryLabel = stringResource(id = if (ui.isBound) R.string.binding_activity_apply else R.string.dish_bind)
    val primaryEnabled = ui.canApply && (!ui.isBound || ui.isDirty)
    val onUnbindClick = {
        handleUnbindClick(
            isStreaming = ui.isStreaming,
            onPromptConfirm = onRequestStreamingUnbind,
            onUnbindNow = { onIntent(EditBindingIntent.UnbindConfirmed) },
        )
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth().padding(horizontal = DishSpace.s8, vertical = DishSpace.s4),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (ui.isDirty) {
                DishSecondaryButton(
                    text = stringResource(id = R.string.action_discard),
                    onClick = { onIntent(EditBindingIntent.DiscardDraft) },
                    modifier = Modifier.weight(1f),
                )
            } else if (ui.isBound) {
                DishSecondaryButton(
                    text = stringResource(id = R.string.dish_unbind),
                    onClick = onUnbindClick,
                    modifier = Modifier.weight(1f),
                )
            } else {
                DishSecondaryButton(
                    text = stringResource(id = R.string.dish_cancel),
                    onClick = onCancel,
                    modifier = Modifier.weight(1f),
                )
            }
            DishPrimaryButton(
                text = primaryLabel,
                onClick = { confirmAndApplyBinding(haptics, onIntent) },
                enabled = primaryEnabled,
                modifier = Modifier.weight(1f),
            )
        }
        if (ui.isBound && ui.isDirty) {
            TextButton(onClick = onUnbindClick) {
                Text(text = stringResource(id = R.string.dish_unbind), color = DishTheme.colors.muted)
            }
        }
    }
}

@Composable
internal fun EditBindingDialogs(
    ui: EditBindingUi,
    confirmStreamingUnbind: Boolean,
    confirmDiscard: Boolean,
    onDismissStreamingUnbind: () -> Unit,
    onDismissDiscard: () -> Unit,
    onIntent: (EditBindingIntent) -> Unit,
    onBack: () -> Unit,
) {
    if (confirmStreamingUnbind) {
        ConfirmStreamingUnbindDialog(
            controllerName = ui.name,
            hostName = ui.boundHostLabel.orEmpty(),
            onDismiss = onDismissStreamingUnbind,
            onConfirm = {
                confirmAndRun(
                    dismiss = onDismissStreamingUnbind,
                    action = { onIntent(EditBindingIntent.UnbindConfirmed) },
                )
            },
        )
    }
    if (confirmDiscard) {
        UnifiedDiscardDraftDialog(
            onStay = onDismissDiscard,
            onDiscard = {
                confirmAndRun(
                    dismiss = onDismissDiscard,
                    action = { discardDraftAndLeave(onIntent = onIntent, onLeave = onBack) },
                )
            },
        )
    }
}

@Composable
internal fun ConfirmStreamingUnbindDialog(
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

@Composable
internal fun UnifiedDiscardDraftDialog(
    onStay: () -> Unit,
    onDiscard: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onStay,
        title = { Text(text = stringResource(id = R.string.binding_discard_title)) },
        text = { Text(text = stringResource(id = R.string.binding_discard_body)) },
        confirmButton = {
            TextButton(onClick = onDiscard) {
                Text(text = stringResource(id = R.string.action_discard), color = DishTheme.colors.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onStay) {
                Text(text = stringResource(id = R.string.action_keep_editing))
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

private fun confirmAndRun(
    dismiss: () -> Unit,
    action: () -> Unit,
) {
    dismiss()
    action()
}

private fun confirmAndApplyBinding(
    haptics: HapticFeedback,
    onIntent: (EditBindingIntent) -> Unit,
) {
    haptics.dishConfirm()
    onIntent(EditBindingIntent.ApplyBinding)
}

private fun discardDraftAndLeave(
    onIntent: (EditBindingIntent) -> Unit,
    onLeave: () -> Unit,
) {
    onIntent(EditBindingIntent.DiscardDraft)
    onLeave()
}
