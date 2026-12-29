// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishErrorBanner
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishPrimaryButton
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.requestFocusWithRetry
import com.tinkernorth.dish.ui.kit.tvLeftEdgeOpensDrawer
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

internal enum class PcDetailFirstFocus {
    PAIRING_BANNER,
    TOFU_ALERT,
    PRIMARY_ACTION,
    MANAGEMENT,
}

internal enum class PcManagementFirstAction {
    DISCONNECT,
    EDIT_ADDRESS,
    COPY_ADDRESS,
    INSPECT,
}

internal fun pcDetailFirstFocusFor(ui: PcDetailUi): PcDetailFirstFocus =
    when {
        ui.activePairingPin != null -> PcDetailFirstFocus.PAIRING_BANNER
        ui.identityChanged -> PcDetailFirstFocus.TOFU_ALERT
        ui.primaryAction != null -> PcDetailFirstFocus.PRIMARY_ACTION
        else -> PcDetailFirstFocus.MANAGEMENT
    }

internal fun pcManagementFirstActionFor(
    canDisconnect: Boolean,
    canEditAddress: Boolean,
    canCopyAddress: Boolean,
): PcManagementFirstAction =
    when {
        canDisconnect -> PcManagementFirstAction.DISCONNECT
        canEditAddress -> PcManagementFirstAction.EDIT_ADDRESS
        canCopyAddress -> PcManagementFirstAction.COPY_ADDRESS
        else -> PcManagementFirstAction.INSPECT
    }

internal val LocalTvFirstFocusRequester = compositionLocalOf<FocusRequester?> { null }

internal fun Modifier.pcFocusIf(
    matches: Boolean,
    requester: FocusRequester?,
): Modifier = if (matches && requester != null) focusRequester(requester) else this

internal fun LazyListScope.pcDetailHeaderAlerts(
    ui: PcDetailUi,
    firstFocusTarget: PcDetailFirstFocus,
    firstFocusRequester: FocusRequester,
    onIntent: (PcDetailIntent) -> Unit,
) {
    val activePin = ui.activePairingPin
    if (activePin != null) {
        item(key = "active_pairing_banner", contentType = "active_pairing_banner") {
            PcActivePairingAlertItem(
                pin = activePin,
                buttonFocusRequester = if (firstFocusTarget == PcDetailFirstFocus.PAIRING_BANNER) firstFocusRequester else null,
                onIntent = onIntent,
            )
        }
    }
    if (ui.identityChanged) {
        item(key = "tofu_alert", contentType = "error_banner") {
            PcTofuAlertItem(
                focusRequester = if (firstFocusTarget == PcDetailFirstFocus.TOFU_ALERT) firstFocusRequester else null,
                onIntent = onIntent,
            )
        }
    }
}

@Composable
private fun PcActivePairingAlertItem(
    pin: String,
    buttonFocusRequester: FocusRequester?,
    onIntent: (PcDetailIntent) -> Unit,
) {
    PcActivePairingBannerCard(
        pin = pin,
        onReopen = { onIntent(PcDetailIntent.ReopenPairing) },
        buttonFocusRequester = buttonFocusRequester,
    )
}

@Composable
private fun PcTofuAlertItem(
    focusRequester: FocusRequester?,
    onIntent: (PcDetailIntent) -> Unit,
) {
    DishErrorBanner(
        message = stringResource(id = R.string.dish_its_key_no_longer_matches),
        actionLabel = stringResource(id = R.string.dish_pair_again),
        onAction = { onIntent(PcDetailIntent.PairAgain) },
        modifier = Modifier.tvLeftEdgeOpensDrawer().pcFocusIf(focusRequester != null, focusRequester),
    )
}

internal fun LazyListScope.pcDetailOptionalSections(
    ui: PcDetailUi,
    isTv: Boolean,
    liveTelemetryCard: (@Composable () -> Unit)?,
    livePictureSection: (@Composable () -> Unit)?,
    pointerCard: @Composable () -> Unit,
    securityCard: @Composable (String) -> Unit,
    onIntent: (PcDetailIntent) -> Unit,
) {
    if (ui.showLiveTelemetry && liveTelemetryCard != null) {
        item(key = "live_telemetry", contentType = "pc_telemetry_card") { liveTelemetryCard() }
    }
    if (!isTv) {
        item(key = "pointer", contentType = "pc_pointer_card") { pointerCard() }
    }
    val screenAndSound = ui.screenAndSound
    if (screenAndSound != null) {
        item(key = "screen_and_sound", contentType = "pc_screen_and_sound_card") {
            PcScreenAndSoundCard(
                ui = screenAndSound,
                onIntent = onIntent,
                livePictureSection = livePictureSection,
            )
        }
    }
    if (screenAndSound == null && (ui.canConfigureStreamQuality || ui.canOpenLibrary)) {
        item(key = "stream_quality_and_library", contentType = "pc_stream_quality_card") {
            PcStreamQualityAndLibraryCard(
                canConfigureStreamQuality = ui.canConfigureStreamQuality,
                canOpenLibrary = ui.canOpenLibrary,
                streamQualitySummary = ui.streamQualitySummary,
                onIntent = onIntent,
            )
        }
    }
    val fingerprint = ui.tofuFingerprint
    if (fingerprint != null) {
        item(key = "security", contentType = "pc_security_card") { securityCard(fingerprint) }
    }
}

@Composable
internal fun TvPcDetailFocusEffect(
    connectionId: String,
    bodyRequester: FocusRequester,
    fallbackRequester: FocusRequester,
) {
    val tabActive = LocalTvTabActive.current
    val drawerExpanded = LocalTvDrawerExpanded.current
    val drawerClosedToken = LocalTvDrawerClosedToken.current
    LaunchedEffect(connectionId, tabActive, drawerExpanded, drawerClosedToken) {
        if (tabActive && !drawerExpanded) {
            if (!bodyRequester.requestFocusWithRetry()) {
                fallbackRequester.requestFocusWithRetry()
            }
        }
    }
}

@Composable
internal fun PcActivePairingBannerCard(
    pin: String,
    onReopen: () -> Unit,
    buttonFocusRequester: FocusRequester? = null,
) {
    DishCard(bandTone = DishTone.PRIMARY, modifier = Modifier.tvLeftEdgeOpensDrawer()) {
        DishEyebrow(text = stringResource(id = R.string.pair_sheet_confirm_on_pc_eyebrow))
        Spacer(modifier = Modifier.height(DishSpace.s2))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth(),
        ) {
            DishText(
                text = pin,
                style = DishType.numeric,
                color = DishTheme.colors.primary,
            )
            DishPrimaryButton(
                text = stringResource(id = R.string.pc_action_pair),
                onClick = onReopen,
                modifier = Modifier.pcFocusIf(buttonFocusRequester != null, buttonFocusRequester),
            )
        }
        Spacer(modifier = Modifier.height(DishSpace.s2))
        DishText(
            text = stringResource(id = R.string.dish_confirm_code_on_the_pc),
            style = DishType.caption,
            color = DishTheme.colors.muted,
        )
    }
}

@Composable
internal fun PcStatusBoundControllersSection(
    ui: PcDetailUi,
    onOpenController: (String) -> Unit,
    onBindController: () -> Unit,
    rowRenderer: @Composable (PcBoundControllerUi, () -> Unit) -> Unit,
) {
    if (ui.boundControllers.isEmpty() && !ui.canBindController) return
    Spacer(modifier = Modifier.height(DishSpace.s5))
    DishEyebrow(text = stringResource(id = R.string.pc_detail_active_bindings))
    if (ui.boundControllers.isNotEmpty()) {
        Spacer(modifier = Modifier.height(DishSpace.s3))
        Column(verticalArrangement = Arrangement.spacedBy(DishSpace.s2)) {
            ui.boundControllers.forEach { controller ->
                key(controller.slotId) {
                    rowRenderer(controller) { onOpenController(controller.slotId) }
                }
            }
        }
    }
    if (ui.canBindController) {
        Spacer(modifier = Modifier.height(DishSpace.s4))
        DishTonalButton(
            text = stringResource(id = R.string.pc_detail_bind_controller),
            iconRes = R.drawable.ic_add,
            onClick = onBindController,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
