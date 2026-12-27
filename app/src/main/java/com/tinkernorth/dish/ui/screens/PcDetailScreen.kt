// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishActionUi
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishChevronRight
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishOverlayDetailTopAppBarContainer
import com.tinkernorth.dish.ui.kit.DishPredictiveBackContainer
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishSecondaryButton
import com.tinkernorth.dish.ui.kit.DishSlotMeter
import com.tinkernorth.dish.ui.kit.DishStatusMark
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishWrapRow
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.TV_SAFE_VERTICAL
import com.tinkernorth.dish.ui.kit.dishFocusRing
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.rememberDishClearedContentPadding
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.kit.tvLeftEdgeOpensDrawer
import com.tinkernorth.dish.ui.theme.DishColorRipple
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
    val canPinShortcut: Boolean = false,
    val canBindController: Boolean = false,
    val canEditAddress: Boolean = false,
    val showLiveTelemetry: Boolean = false,
    val screenAndSound: PcScreenAndSoundUi? = null,
    val disconnectTvStaysNote: String? = null,
    val forgetAlsoStopsTvNote: String? = null,
    val scrollToScreenAndSoundToken: Int = 0,
    val activePairingPin: String? = null,
    val canOpenLibrary: Boolean = false,
    val canConfigureStreamQuality: Boolean = false,
    val streamQualitySummary: String? = null,
)

@Immutable
sealed interface PcDetailIntent {
    data object PrimaryAction : PcDetailIntent

    data object OpenMouse : PcDetailIntent

    data object Disconnect : PcDetailIntent

    data object PairAgain : PcDetailIntent

    data object ReopenPairing : PcDetailIntent

    data object ForgetConfirmed : PcDetailIntent

    data object InspectHost : PcDetailIntent

    data object PinToHomeScreen : PcDetailIntent

    data object BindController : PcDetailIntent

    data object EditAddress : PcDetailIntent

    data object CopyAddress : PcDetailIntent

    data class OpenController(
        val slotId: String,
    ) : PcDetailIntent

    data class PlayApp(
        val appId: String,
    ) : PcDetailIntent

    data class CloseApp(
        val appId: String,
    ) : PcDetailIntent

    data object OpenShowOnPicker : PcDetailIntent

    data object CloseShowOnPicker : PcDetailIntent

    data object SelectShowOnOff : PcDetailIntent

    data object SelectShowOnThisPhone : PcDetailIntent

    data class SelectShowOnCast(
        val targetId: String,
    ) : PcDetailIntent

    data object SelectSoundWithScreen : PcDetailIntent

    data object SelectSoundThisPhone : PcDetailIntent

    data object SelectSoundOff : PcDetailIntent

    data object OpenAppLibrary : PcDetailIntent

    data object OpenStreamQuality : PcDetailIntent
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
    liveTelemetryCard: (@Composable () -> Unit)? = null,
) {
    val isTv = LocalIsTelevision.current
    var confirmForget by rememberSaveable { mutableStateOf(false) }
    val listState = remember(ui.id) { LazyListState() }
    val subtitle = if (ui.address.isNullOrBlank()) ui.kindLabel else "${ui.kindLabel} · ${ui.address}"
    val screenAndSoundIndex = screenAndSoundItemIndexFor(ui, isTelevision = isTv)

    LaunchedEffect(ui.id, ui.scrollToScreenAndSoundToken) {
        if (ui.scrollToScreenAndSoundToken > 0 && screenAndSoundIndex != null) {
            listState.animateScrollToItem(screenAndSoundIndex)
        }
    }

    DishPredictiveBackContainer(
        enabled = showBackButton && !LocalTvDrawerExpanded.current,
        onBack = onBack,
        modifier = modifier.fillMaxSize(),
    ) {
        Box(contentAlignment = Alignment.TopCenter, modifier = Modifier.fillMaxSize()) {
            DishOverlayDetailTopAppBarContainer(
                title = ui.name,
                subtitle = subtitle,
                showBackButton = showBackButton && !isTv,
                backDescription = stringResource(id = R.string.action_back),
                onBack = onBack,
                resetKey = ui.id,
                subtitleOverflow = TextOverflow.MiddleEllipsis,
                modifier =
                    if (isTv) {
                        Modifier.fillMaxSize().padding(top = TV_SAFE_VERTICAL, end = TV_SAFE_HORIZONTAL)
                    } else {
                        Modifier.widthIn(max = DishLayout.contentMaxReading).fillMaxSize()
                    },
            ) { topBarPadding ->
                PcDetailBody(
                    ui = ui,
                    listState = listState,
                    topBarPadding = topBarPadding,
                    liveTelemetryCard = liveTelemetryCard,
                    onIntent = onIntent,
                    onRequestForget = { confirmForget = true },
                )
            }
        }
    }

    if (confirmForget) {
        val boundNames = remember(ui.boundControllerNames) { ui.boundControllerNames.toDishList() }
        ConfirmForgetPcDialog(
            pcName = ui.name,
            boundControllerNames = boundNames,
            alsoStopsTvNote = ui.forgetAlsoStopsTvNote,
            onDismiss = { confirmForget = false },
            onConfirm = {
                closeAndInvoke(
                    dismiss = { confirmForget = false },
                    action = { onIntent(PcDetailIntent.ForgetConfirmed) },
                )
            },
        )
    }
}

@Composable
private fun PcDetailBody(
    ui: PcDetailUi,
    listState: LazyListState,
    topBarPadding: Dp,
    liveTelemetryCard: (@Composable () -> Unit)?,
    onIntent: (PcDetailIntent) -> Unit,
    onRequestForget: () -> Unit,
) {
    val isTv = LocalIsTelevision.current
    val tvBodyFocusRequester = remember(ui.id) { FocusRequester() }
    val tvFirstControlFocusRequester = remember(ui.id) { FocusRequester() }
    if (isTv) TvPcDetailFocusEffect(ui.id, tvBodyFocusRequester, tvFirstControlFocusRequester)
    val contentPadding =
        rememberDishClearedContentPadding(
            start = if (isTv) 0.dp else DishSpace.s8,
            top = topBarPadding + DishSpace.s6,
            end = if (isTv) 0.dp else DishSpace.s8,
            baseBottom = if (isTv) TV_SAFE_VERTICAL else DishSpace.s6,
        )
    val firstFocusTarget = pcDetailFirstFocusFor(ui)
    val listModifier =
        if (isTv) {
            Modifier
                .fillMaxSize()
                .focusRequester(tvBodyFocusRequester)
                .focusRestorer(fallback = tvFirstControlFocusRequester)
                .focusGroup()
        } else {
            Modifier.fillMaxSize()
        }
    LazyColumn(
        state = listState,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(DishSpace.s6),
        modifier = listModifier,
    ) {
        pcDetailHeaderAlerts(ui, firstFocusTarget, tvFirstControlFocusRequester, onIntent)
        item(key = "status", contentType = "pc_status_slots_card") {
            val focusReq = if (firstFocusTarget == PcDetailFirstFocus.PRIMARY_ACTION) tvFirstControlFocusRequester else null
            CompositionLocalProvider(LocalTvFirstFocusRequester provides focusReq) {
                PcStatusAndSlotsCard(ui = ui, onIntent = onIntent)
            }
        }
        pcDetailOptionalSections(
            ui = ui,
            isTv = isTv,
            liveTelemetryCard = liveTelemetryCard,
            pointerCard = { PcPointerCard(ui = ui, onOpenMouse = { onIntent(PcDetailIntent.OpenMouse) }) },
            securityCard = { PcSecurityCard(fingerprint = it) },
            onIntent = onIntent,
        )
        item(key = "actions", contentType = "pc_management_card") {
            val focusReq = if (firstFocusTarget == PcDetailFirstFocus.MANAGEMENT) tvFirstControlFocusRequester else null
            CompositionLocalProvider(LocalTvFirstFocusRequester provides focusReq) {
                PcDetailManagementItem(ui = ui, onIntent = onIntent, onRequestForget = onRequestForget)
            }
        }
    }
}

@Composable
private fun PcDetailManagementItem(
    ui: PcDetailUi,
    onIntent: (PcDetailIntent) -> Unit,
    onRequestForget: () -> Unit,
) {
    if (ui.disconnectTvStaysNote != null && ui.canDisconnect) {
        PcManagementCardWithTvNote(ui, ui.disconnectTvStaysNote, onIntent, onRequestForget)
        return
    }
    val isTv = LocalIsTelevision.current
    PcManagementCard(
        canDisconnect = ui.canDisconnect,
        disconnectLabelRes = ui.disconnectLabelRes,
        canEditAddress = ui.canEditAddress,
        canCopyAddress = !isTv && !ui.address.isNullOrBlank(),
        canForget = ui.canForget,
        canPinShortcut = !isTv && ui.canPinShortcut,
        onDisconnect = { onIntent(PcDetailIntent.Disconnect) },
        onEditAddress = { onIntent(PcDetailIntent.EditAddress) },
        onCopyAddress = { onIntent(PcDetailIntent.CopyAddress) },
        onInspect = { onIntent(PcDetailIntent.InspectHost) },
        onPinShortcut = { onIntent(PcDetailIntent.PinToHomeScreen) },
        onRequestForget = onRequestForget,
    )
}

@Composable
private fun PcStatusAndSlotsCard(
    ui: PcDetailUi,
    onIntent: (PcDetailIntent) -> Unit,
) {
    val primaryActionFocusRequester = LocalTvFirstFocusRequester.current
    DishCard(modifier = Modifier.tvLeftEdgeOpensDrawer()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        ) {
            DishStatusMark(mark = ui.status.mark, tone = ui.status.tone)
            DishText(text = ui.status.label, style = DishType.detail, color = DishTheme.colors.onSurface)
        }
        if (ui.sessionSummary.isNotBlank()) {
            Spacer(modifier = Modifier.height(DishSpace.s4))
            DishEyebrow(text = stringResource(id = R.string.dish_session))
            Spacer(modifier = Modifier.height(DishSpace.s2))
            DishText(text = ui.sessionSummary, style = DishType.detail, color = DishTheme.colors.onSurface)
        }
        if (ui.showSlotMeter && ui.maxSlots > 0) {
            Spacer(modifier = Modifier.height(DishSpace.s4))
            DishSlotMeter(ownSlots = ui.ownSlots, otherSlots = ui.otherSlots, maxSlots = ui.maxSlots)
        }
        PcStatusBoundControllersSection(
            ui = ui,
            onOpenController = { onIntent(PcDetailIntent.OpenController(it)) },
            onBindController = { onIntent(PcDetailIntent.BindController) },
            rowRenderer = { controller, onOpen -> PcBoundControllerRow(controller = controller, onOpen = onOpen) },
        )
        val primary = ui.primaryAction
        if (primary != null) {
            Spacer(modifier = Modifier.height(DishSpace.s6))
            DishPrimaryButton(
                text = primary.label,
                onClick = { onIntent(PcDetailIntent.PrimaryAction) },
                enabled = primary.enabled,
                modifier = Modifier.pcFocusIf(primaryActionFocusRequester != null, primaryActionFocusRequester),
            )
        }
    }
}

@Composable
private fun PcBoundControllerRow(
    controller: PcBoundControllerUi,
    onOpen: () -> Unit,
) {
    val colors = DishTheme.colors
    val ripple = remember(colors.onSurface) { DishColorRipple(color = colors.onSurface) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier =
            Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = DishSize.target)
                .dishFocusRing(shape = DishShape.control, color = colors.primary)
                .clip(DishShape.control)
                .drawDishSurface(
                    shape = DishShape.control,
                    fillColor = colors.controlFill,
                    borderColor = colors.outlineSubtle,
                ).clickable(
                    interactionSource = null,
                    indication = ripple,
                    role = Role.Button,
                    onClick = onOpen,
                ).padding(horizontal = DishSpace.s6, vertical = DishSpace.s3),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            DishText(text = controller.name, style = DishType.detail, color = colors.onSurface)
            if (controller.detail.isNotBlank()) {
                DishText(text = controller.detail, style = DishType.caption, color = colors.muted)
            }
        }
        DishChevronRight(color = colors.muted)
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
        DishText(text = ui.pointerSummary, style = DishType.detail, color = DishTheme.colors.onSurface)
        if (ui.canOpenMouse || ui.openMouseDisabledReason != null) {
            Spacer(modifier = Modifier.height(DishSpace.s4))
            DishPrimaryButton(
                text = stringResource(id = R.string.dish_open_mouse),
                onClick = onOpenMouse,
                enabled = ui.canOpenMouse,
            )
            if (!ui.canOpenMouse && ui.openMouseDisabledReason != null) {
                Spacer(modifier = Modifier.height(DishSpace.s2))
                DishText(text = ui.openMouseDisabledReason, style = DishType.caption, color = DishTheme.colors.muted)
            }
        }
    }
}

@Composable
private fun PcSecurityCard(fingerprint: String) {
    DishCard {
        DishEyebrow(text = stringResource(id = R.string.pc_detail_security_eyebrow))
        Spacer(modifier = Modifier.height(DishSpace.s2))
        DishText(text = fingerprint, style = DishType.monoDetail, color = DishTheme.colors.muted)
    }
}

@Composable
private fun PcManagementCard(
    canDisconnect: Boolean,
    disconnectLabelRes: Int,
    canEditAddress: Boolean,
    canCopyAddress: Boolean,
    canForget: Boolean,
    canPinShortcut: Boolean,
    onDisconnect: () -> Unit,
    onEditAddress: () -> Unit,
    onCopyAddress: () -> Unit,
    onInspect: () -> Unit,
    onPinShortcut: () -> Unit,
    onRequestForget: () -> Unit,
) {
    val firstActionFocusRequester = LocalTvFirstFocusRequester.current
    val firstTarget = pcManagementFirstActionFor(canDisconnect, canEditAddress, canCopyAddress)
    DishCard(modifier = Modifier.tvLeftEdgeOpensDrawer()) {
        DishWrapRow(
            horizontalSpacing = DishSpace.s4,
            verticalSpacing = DishSpace.s3,
        ) {
            if (canDisconnect) {
                DishSecondaryButton(
                    text = stringResource(id = disconnectLabelRes),
                    onClick = onDisconnect,
                    modifier = Modifier.pcFocusIf(firstTarget == PcManagementFirstAction.DISCONNECT, firstActionFocusRequester),
                )
            }
            if (canEditAddress) {
                DishSecondaryButton(
                    text = stringResource(id = R.string.pc_detail_edit_address),
                    onClick = onEditAddress,
                    modifier = Modifier.pcFocusIf(firstTarget == PcManagementFirstAction.EDIT_ADDRESS, firstActionFocusRequester),
                )
            }
            if (canCopyAddress) {
                DishSecondaryButton(
                    text = stringResource(id = R.string.pc_detail_copy_address),
                    onClick = onCopyAddress,
                    modifier = Modifier.pcFocusIf(firstTarget == PcManagementFirstAction.COPY_ADDRESS, firstActionFocusRequester),
                )
            }
            DishSecondaryButton(
                text = stringResource(id = R.string.pc_detail_inspect),
                onClick = onInspect,
                modifier = Modifier.pcFocusIf(firstTarget == PcManagementFirstAction.INSPECT, firstActionFocusRequester),
            )
            if (canPinShortcut) {
                DishSecondaryButton(
                    text = stringResource(id = R.string.pc_detail_pin_shortcut),
                    onClick = onPinShortcut,
                )
            }
            if (canForget) {
                DishTextButton(
                    text = stringResource(id = R.string.dish_forget),
                    contentColor = DishTheme.colors.error,
                    onClick = onRequestForget,
                )
            }
        }
    }
}

@Composable
internal fun BindControllerPickerDialog(
    prompt: PendingBindControllerPicker,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            DishText(
                text = stringResource(id = R.string.pc_detail_bind_controller_title, prompt.pcName),
                style = DishType.heading,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2)) {
                prompt.options.forEach { option ->
                    key(option.slotId) {
                        PcBoundControllerRow(
                            controller = PcBoundControllerUi(slotId = option.slotId, name = option.name, detail = option.detail),
                            onOpen = { onSelect(option.slotId) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            DishTextButton(
                text = stringResource(id = R.string.dish_cancel),
                onClick = onDismiss,
            )
        },
    )
}

@Composable
internal fun ConfirmForgetPcDialog(
    pcName: String,
    boundControllerNames: DishList<String>,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    alsoStopsTvNote: String? = null,
) {
    val baseBody =
        if (boundControllerNames.isEmpty()) {
            stringResource(id = R.string.pc_forget_confirm_body_plain, pcName)
        } else {
            stringResource(
                id = R.string.pc_forget_confirm_body_bound,
                pcName,
                boundControllerNames.joinToString(separator = ", "),
            )
        }
    val body = if (alsoStopsTvNote != null) "$baseBody\n\n$alsoStopsTvNote" else baseBody
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { DishText(text = stringResource(id = R.string.pc_forget_confirm_title, pcName), style = DishType.heading) },
        text = { DishText(text = body, style = DishType.detail) },
        confirmButton = {
            DishTextButton(
                text = stringResource(id = R.string.dish_forget),
                contentColor = DishTheme.colors.error,
                onClick = onConfirm,
            )
        },
        dismissButton = {
            DishTextButton(
                text = stringResource(id = R.string.dish_cancel),
                onClick = onDismiss,
            )
        },
    )
}
