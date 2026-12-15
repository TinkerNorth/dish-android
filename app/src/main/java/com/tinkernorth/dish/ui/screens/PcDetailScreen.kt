// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishActionUi
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishErrorBanner
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishSlotMeter
import com.tinkernorth.dish.ui.kit.DishStatusMark
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.LocalDishBottomChromeClearance
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSize
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

/**
 * Interactive bound controller row displayed inside [PcDetailScreen] so tapping a bound
 * controller navigates directly to the unified Controller & Binding page (D-70, D-82).
 */
@Immutable
data class PcBoundControllerUi(
    val slotId: String,
    val name: String,
    val detail: String = "",
)

@Immutable
data class PcDetailUi(
    val id: String,
    val name: String,
    val kindLabel: String,
    val address: String?,
    val status: DishStatusUi,
    val sessionSummary: String,
    val pointerSummary: String,
    val ownSlots: Int,
    val otherSlots: Int,
    val maxSlots: Int,
    val showSlotMeter: Boolean,
    val boundControllerNames: List<String>,
    val boundControllers: List<PcBoundControllerUi> = emptyList(),
    val tofuFingerprint: String? = null,
    val identityChanged: Boolean = false,
    val canOpenMouse: Boolean = false,
    val openMouseDisabledReason: String? = null,
    val primaryAction: DishActionUi? = null,
    val canDisconnect: Boolean = false,
    val disconnectLabelRes: Int = R.string.dish_disconnect,
    val canForget: Boolean = false,
)

@Immutable
sealed interface PcDetailIntent {
    data object PrimaryAction : PcDetailIntent

    data object OpenMouse : PcDetailIntent

    data object Disconnect : PcDetailIntent

    data object PairAgain : PcDetailIntent

    data object ForgetConfirmed : PcDetailIntent

    data object InspectHost : PcDetailIntent

    data class OpenController(
        val slotId: String,
    ) : PcDetailIntent
}

/**
 * Unified PC detail page (`PcDetailPage`, D-70) for Satellite, Moonlight, and Bluetooth hosts:
 * displays [DishSlotMeter], private "elsewhere" occupancy, Open mouse (enabled at 0 pads on v5+),
 * TOFU fingerprint / security identity state, and Forget confirmation naming bound controllers.
 */
@Composable
fun PcDetailScreen(
    ui: PcDetailUi,
    showBackButton: Boolean,
    onBack: () -> Unit,
    onIntent: (PcDetailIntent) -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmForget by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = showBackButton, onBack = onBack)

    Box(contentAlignment = Alignment.TopCenter, modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize()) {
            PcDetailTopBar(
                name = ui.name,
                subtitle = if (ui.address.isNullOrBlank()) ui.kindLabel else "${ui.kindLabel} · ${ui.address}",
                showBackButton = showBackButton,
                onBack = onBack,
            )
            PcDetailBody(ui = ui, onIntent = onIntent, onRequestForget = { confirmForget = true })
        }
    }

    if (confirmForget) {
        ConfirmForgetPcDialog(
            pcName = ui.name,
            boundControllerNames = ui.boundControllerNames,
            onDismiss = { confirmForget = false },
            onConfirm = {
                confirmForgetAndClose(
                    dismiss = { confirmForget = false },
                    onConfirm = { onIntent(PcDetailIntent.ForgetConfirmed) },
                )
            },
        )
    }
}

@Composable
private fun PcDetailBody(
    ui: PcDetailUi,
    onIntent: (PcDetailIntent) -> Unit,
    onRequestForget: () -> Unit,
) {
    val bottomClearance = LocalDishBottomChromeClearance.current
    LazyColumn(
        contentPadding =
            PaddingValues(
                start = DishSpace.s8,
                top = DishSpace.s6,
                end = DishSpace.s8,
                bottom = DishSpace.s6 + bottomClearance,
            ),
        verticalArrangement = Arrangement.spacedBy(DishSpace.s6),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (ui.identityChanged) {
            item(key = "tofu_alert", contentType = "error_banner") {
                DishErrorBanner(
                    message = stringResource(id = R.string.dish_its_key_no_longer_matches),
                    actionLabel = stringResource(id = R.string.dish_pair_again),
                    onAction = { onIntent(PcDetailIntent.PairAgain) },
                )
            }
        }
        item(key = "status", contentType = "pc_status_slots_card") {
            PcStatusAndSlotsCard(ui = ui, onIntent = onIntent)
        }
        item(key = "pointer", contentType = "pc_pointer_card") {
            PcPointerCard(ui = ui, onOpenMouse = { onIntent(PcDetailIntent.OpenMouse) })
        }
        if (ui.tofuFingerprint != null) {
            item(key = "security", contentType = "pc_security_card") {
                PcSecurityCard(fingerprint = ui.tofuFingerprint)
            }
        }
        item(key = "actions", contentType = "pc_management_card") {
            PcManagementCard(
                canDisconnect = ui.canDisconnect,
                disconnectLabelRes = ui.disconnectLabelRes,
                canForget = ui.canForget,
                onDisconnect = { onIntent(PcDetailIntent.Disconnect) },
                onInspect = { onIntent(PcDetailIntent.InspectHost) },
                onRequestForget = onRequestForget,
            )
        }
    }
}

@Composable
private fun PcDetailTopBar(
    name: String,
    subtitle: String,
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
            Text(text = subtitle, style = DishType.caption, color = DishTheme.colors.muted)
        }
    }
}

@Composable
private fun PcStatusAndSlotsCard(
    ui: PcDetailUi,
    onIntent: (PcDetailIntent) -> Unit,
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
        DishEyebrow(text = stringResource(id = R.string.dish_session))
        Spacer(modifier = Modifier.height(DishSpace.s2))
        Text(text = ui.sessionSummary, style = DishType.detail, color = DishTheme.colors.onSurface)
        if (ui.showSlotMeter && ui.maxSlots > 0) {
            Spacer(modifier = Modifier.height(DishSpace.s4))
            DishSlotMeter(ownSlots = ui.ownSlots, otherSlots = ui.otherSlots, maxSlots = ui.maxSlots)
        }
        if (ui.boundControllers.isNotEmpty()) {
            Spacer(modifier = Modifier.height(DishSpace.s4))
            Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2)) {
                ui.boundControllers.forEach { controller ->
                    key(controller.slotId) {
                        PcBoundControllerRow(
                            controller = controller,
                            onOpen = { onIntent(PcDetailIntent.OpenController(controller.slotId)) },
                        )
                    }
                }
            }
        }
        val primary = ui.primaryAction
        if (primary != null) {
            Spacer(modifier = Modifier.height(DishSpace.s6))
            DishPrimaryButton(
                text = primary.label,
                onClick = { onIntent(PcDetailIntent.PrimaryAction) },
                enabled = primary.enabled,
            )
        }
    }
}

@Composable
private fun PcBoundControllerRow(
    controller: PcBoundControllerUi,
    onOpen: () -> Unit,
) {
    val borderColor = DishTheme.colors.outlineSubtle
    val border = remember(borderColor) { BorderStroke(1.dp, borderColor) }
    Surface(
        onClick = onOpen,
        shape = DishShape.control,
        color = DishTheme.colors.controlFill,
        border = border,
        modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = DishSize.target),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
            modifier = Modifier.fillMaxWidth().padding(horizontal = DishSpace.s6, vertical = DishSpace.s3),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = controller.name, style = DishType.detail, color = DishTheme.colors.onSurface)
                if (controller.detail.isNotBlank()) {
                    Text(text = controller.detail, style = DishType.caption, color = DishTheme.colors.muted)
                }
            }
            Icon(
                painter = painterResource(id = R.drawable.ic_chevron_right),
                contentDescription = null,
                tint = DishTheme.colors.muted,
                modifier = Modifier.size(DishSize.glyphSm),
            )
        }
    }
}

@Composable
private fun PcPointerCard(
    ui: PcDetailUi,
    onOpenMouse: () -> Unit,
) {
    DishCard {
        DishEyebrow(text = stringResource(id = R.string.dish_pointer))
        Spacer(modifier = Modifier.height(DishSpace.s2))
        Text(text = ui.pointerSummary, style = DishType.detail, color = DishTheme.colors.onSurface)
        if (ui.canOpenMouse || ui.openMouseDisabledReason != null) {
            Spacer(modifier = Modifier.height(DishSpace.s4))
            DishPrimaryButton(
                text = stringResource(id = R.string.dish_open_mouse),
                onClick = onOpenMouse,
                enabled = ui.canOpenMouse,
            )
            if (!ui.canOpenMouse && ui.openMouseDisabledReason != null) {
                Spacer(modifier = Modifier.height(DishSpace.s2))
                Text(text = ui.openMouseDisabledReason, style = DishType.caption, color = DishTheme.colors.muted)
            }
        }
    }
}

@Composable
private fun PcSecurityCard(fingerprint: String) {
    DishCard {
        DishEyebrow(text = stringResource(id = R.string.pc_detail_security_eyebrow))
        Spacer(modifier = Modifier.height(DishSpace.s2))
        Text(text = fingerprint, style = DishType.monoDetail, color = DishTheme.colors.muted)
    }
}

@Composable
private fun PcManagementCard(
    canDisconnect: Boolean,
    disconnectLabelRes: Int,
    canForget: Boolean,
    onDisconnect: () -> Unit,
    onInspect: () -> Unit,
    onRequestForget: () -> Unit,
) {
    DishCard {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(DishSpace.s4)) {
            if (canDisconnect) {
                DishSecondaryButton(
                    text = stringResource(id = disconnectLabelRes),
                    onClick = onDisconnect,
                )
            }
            DishSecondaryButton(
                text = stringResource(id = R.string.pc_detail_inspect),
                onClick = onInspect,
            )
            if (canForget) {
                TextButton(onClick = onRequestForget) {
                    Text(text = stringResource(id = R.string.dish_forget), color = DishTheme.colors.error)
                }
            }
        }
    }
}

@Composable
private fun ConfirmForgetPcDialog(
    pcName: String,
    boundControllerNames: List<String>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val body =
        if (boundControllerNames.isEmpty()) {
            stringResource(id = R.string.pc_forget_confirm_body_plain, pcName)
        } else {
            stringResource(
                id = R.string.pc_forget_confirm_body_bound,
                pcName,
                boundControllerNames.joinToString(separator = ", "),
            )
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(id = R.string.pc_forget_confirm_title, pcName)) },
        text = { Text(text = body) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(text = stringResource(id = R.string.dish_forget), color = DishTheme.colors.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(id = R.string.dish_cancel))
            }
        },
    )
}

private fun confirmForgetAndClose(
    dismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    dismiss()
    onConfirm()
}
