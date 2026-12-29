// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.CastOverlayMode
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishModalBottomSheet
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.DishWrapRow
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

@Immutable
internal data class CastCompanionUi(
    val connectionId: String,
    val pcName: String,
    val tvName: String,
    val appId: String?,
    val appName: String,
    val privateListening: Boolean,
    val boundControllerCount: Int,
    val maxControllers: Int,
    val tvTelemetryMode: CastOverlayMode = CastOverlayMode.INTRO,
    val viewerCount: Int = 1,
    val apps: DishList<PcDetailAppRowUi> = emptyDishList(),
)

@Stable
internal data class CastCompanionCallbacks(
    val onSetPrivateListening: (Boolean) -> Unit,
    val onOpenGamepad: () -> Unit,
    val onOpenMouse: () -> Unit,
    val onSelectTvTelemetry: (CastOverlayMode) -> Unit,
    val onSwitchApp: (String) -> Unit,
    val onPullHere: () -> Unit,
    val onStopCasting: () -> Unit,
    val onCloseApp: (String) -> Unit,
    val onDismiss: () -> Unit,
)

/**
 * Second-screen Casting Companion Remote (D-109): private listening toggle, local pad/mouse
 * without pulling video, TV receiver telemetry mode (`POST /api/screen/overlay`), game switching,
 * Pull here, Stop casting, and Close app.
 */
@Composable
internal fun CastCompanionSheet(
    ui: CastCompanionUi,
    callbacks: CastCompanionCallbacks,
) {
    var pendingCloseAppId by remember { mutableStateOf<String?>(null) }
    DishModalBottomSheet(
        onDismissRequest = callbacks.onDismiss,
        containerColor = DishTheme.colors.surfaceFloating,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(DishSpace.s4),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = DishSpace.s8, vertical = DishSpace.s4),
        ) {
            DishEyebrow(text = "${ui.tvName} · ${ui.pcName}")
            DishText(text = ui.appName, style = DishType.title, color = DishTheme.colors.onSurface)
            CastCompanionAudioSection(ui.privateListening, callbacks.onSetPrivateListening)
            CastCompanionControllerSection(
                boundCount = ui.boundControllerCount,
                maxCount = ui.maxControllers,
                onOpenGamepad = callbacks.onOpenGamepad,
                onOpenMouse = callbacks.onOpenMouse,
            )
            CastCompanionTelemetrySection(ui.tvTelemetryMode, callbacks.onSelectTvTelemetry)
            if (ui.apps.isNotEmpty()) {
                CastCompanionSwitchAppSection(ui.apps, callbacks.onSwitchApp)
            }
            CastCompanionFooterActions(
                appId = ui.appId,
                onPullHere = { closeAndInvoke(callbacks.onDismiss, callbacks.onPullHere) },
                onStopCasting = { closeAndInvoke(callbacks.onDismiss, callbacks.onStopCasting) },
                onCloseApp = { id -> pendingCloseAppId = id },
            )
            Spacer(modifier = Modifier.height(DishSpace.s4))
        }
    }
    val closeId = pendingCloseAppId
    if (closeId != null) {
        ConfirmCloseAppDialog(
            appName = ui.appName,
            stopsPictureEverywhere = true,
            viewerCount = ui.viewerCount,
            onDismiss = { pendingCloseAppId = null },
            onConfirm = { confirmCastCloseApp(closeId, callbacks) { pendingCloseAppId = null } },
        )
    }
}

private fun confirmCastCloseApp(
    closeId: String,
    callbacks: CastCompanionCallbacks,
    clearPending: () -> Unit,
) {
    clearPending()
    callbacks.onDismiss()
    callbacks.onCloseApp(closeId)
}

@Composable
private fun CastCompanionAudioSection(
    privateListening: Boolean,
    onSetPrivateListening: (Boolean) -> Unit,
) {
    DishCard {
        DishEyebrow(text = stringResource(id = R.string.dish_sound))
        Spacer(modifier = Modifier.height(DishSpace.s3))
        Row(horizontalArrangement = Arrangement.spacedBy(DishSpace.s3), modifier = Modifier.fillMaxWidth()) {
            if (privateListening) {
                DishPrimaryButton(
                    text = stringResource(id = R.string.cast_private_listening),
                    onClick = { onSetPrivateListening(true) },
                    modifier = Modifier.weight(1f),
                )
                DishSecondaryButton(
                    text = stringResource(id = R.string.cast_tv_speakers),
                    onClick = { onSetPrivateListening(false) },
                    modifier = Modifier.weight(1f),
                )
            } else {
                DishSecondaryButton(
                    text = stringResource(id = R.string.cast_private_listening),
                    onClick = { onSetPrivateListening(true) },
                    modifier = Modifier.weight(1f),
                )
                DishPrimaryButton(
                    text = stringResource(id = R.string.cast_tv_speakers),
                    onClick = { onSetPrivateListening(false) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun CastCompanionControllerSection(
    boundCount: Int,
    maxCount: Int,
    onOpenGamepad: () -> Unit,
    onOpenMouse: () -> Unit,
) {
    DishCard {
        val slotsLabel = if (maxCount > 0) "$boundCount / $maxCount" else "$boundCount"
        DishEyebrow(text = "${stringResource(id = R.string.nav_controllers)} · $slotsLabel")
        Spacer(modifier = Modifier.height(DishSpace.s3))
        Row(horizontalArrangement = Arrangement.spacedBy(DishSpace.s3), modifier = Modifier.fillMaxWidth()) {
            DishTonalButton(
                text = stringResource(id = R.string.dish_gamepad),
                onClick = onOpenGamepad,
                modifier = Modifier.weight(1f),
            )
            DishTonalButton(
                text = stringResource(id = R.string.dish_mouse),
                onClick = onOpenMouse,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun CastCompanionTelemetrySection(
    currentMode: CastOverlayMode,
    onSelect: (CastOverlayMode) -> Unit,
) {
    DishCard {
        DishEyebrow(text = stringResource(id = R.string.cast_tv_telemetry))
        Spacer(modifier = Modifier.height(DishSpace.s3))
        Row(horizontalArrangement = Arrangement.spacedBy(DishSpace.s3), modifier = Modifier.fillMaxWidth()) {
            TelemetryModeChip(
                label = stringResource(id = R.string.cast_tv_telemetry_off),
                selected = currentMode == CastOverlayMode.OFF,
                onClick = { onSelect(CastOverlayMode.OFF) },
                modifier = Modifier.weight(1f),
            )
            TelemetryModeChip(
                label = stringResource(id = R.string.cast_tv_telemetry_intro),
                selected = currentMode == CastOverlayMode.INTRO,
                onClick = { onSelect(CastOverlayMode.INTRO) },
                modifier = Modifier.weight(1f),
            )
            TelemetryModeChip(
                label = stringResource(id = R.string.cast_tv_telemetry_always),
                selected = currentMode == CastOverlayMode.PINNED,
                onClick = { onSelect(CastOverlayMode.PINNED) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun TelemetryModeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (selected) {
        DishPrimaryButton(text = label, onClick = onClick, modifier = modifier)
    } else {
        DishSecondaryButton(text = label, onClick = onClick, modifier = modifier)
    }
}

@Composable
private fun CastCompanionSwitchAppSection(
    apps: DishList<PcDetailAppRowUi>,
    onSwitchApp: (String) -> Unit,
) {
    DishEyebrow(text = stringResource(id = R.string.dish_apps))
    DishWrapRow(horizontalSpacing = DishSpace.s3, verticalSpacing = DishSpace.s3) {
        apps.take(MAX_COMPANION_APPS).forEach { app ->
            key(app.id) {
                DishSecondaryButton(
                    text = app.name,
                    onClick = { onSwitchApp(app.id) },
                )
            }
        }
    }
}

@Composable
private fun CastCompanionFooterActions(
    appId: String?,
    onPullHere: () -> Unit,
    onStopCasting: () -> Unit,
    onCloseApp: (String) -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(DishSpace.s3), modifier = Modifier.fillMaxWidth()) {
        DishPrimaryButton(
            text = stringResource(id = R.string.cast_pull_here),
            onClick = onPullHere,
            modifier = Modifier.weight(1f),
        )
        DishSecondaryButton(
            text = stringResource(id = R.string.cast_stop_casting),
            onClick = onStopCasting,
            modifier = Modifier.weight(1f),
        )
    }
    if (!appId.isNullOrBlank()) {
        DishTextButton(
            text = stringResource(id = R.string.dish_close_app),
            contentColor = DishTheme.colors.error,
            onClick = { onCloseApp(appId) },
        )
    }
}

private const val MAX_COMPANION_APPS = 6
