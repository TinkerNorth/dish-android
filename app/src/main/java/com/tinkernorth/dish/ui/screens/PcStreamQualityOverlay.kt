// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.sparseOverrideFrom
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.MoonlightVendor
import com.tinkernorth.dish.source.store.MoonlightHostFacts
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTextButton
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.requestFocusWithRetry
import com.tinkernorth.dish.ui.kit.tvLeftEdgeOpensDrawer
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

internal fun MainShellController.openPcStreamQuality(connectionId: String) {
    navViewModel.update { it.copy(streamQualityConnectionId = connectionId) }
}

internal fun MainShellController.dismissPcStreamQuality() {
    navViewModel.update { it.copy(streamQualityConnectionId = null) }
}

@Composable
internal fun PcStreamQualityAndLibraryCard(
    canConfigureStreamQuality: Boolean,
    canOpenLibrary: Boolean,
    streamQualitySummary: String?,
    onIntent: (PcDetailIntent) -> Unit,
) {
    DishCard(modifier = Modifier.tvLeftEdgeOpensDrawer()) {
        if (canConfigureStreamQuality) {
            DishEyebrow(text = stringResource(id = R.string.dish_stream_quality))
            if (!streamQualitySummary.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(DishSpace.s2))
                DishText(text = streamQualitySummary, style = DishType.detail, color = DishTheme.colors.muted)
            }
            Spacer(modifier = Modifier.height(DishSpace.s4))
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (canConfigureStreamQuality) {
                DishTonalButton(
                    text = stringResource(id = R.string.dish_stream_quality),
                    onClick = { onIntent(PcDetailIntent.OpenStreamQuality) },
                )
            }
            if (canOpenLibrary) {
                DishTonalButton(
                    text = stringResource(id = R.string.dish_all_apps),
                    onClick = { onIntent(PcDetailIntent.OpenAppLibrary) },
                )
            }
        }
    }
}

/** Per-PC Tier 2 Stream Quality overlay (ModalBottomSheet on Phone/Tablet, 380/340 dp drawer on TV/Handheld). */
@Composable
internal fun PcStreamQualityOverlayLeaf(
    connectionId: String,
    sources: MainShellComposeSources,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val streamDeps = LocalMainShellStreamDeps.current ?: return
    val isMoonlight = connectionId.startsWith(MoonlightHost.ID_PREFIX)
    val panel by streamDeps.streamSettings.panelState.collectAsStateWithLifecycle()
    val global by streamDeps.streamSettings.globalState.collectAsStateWithLifecycle()
    val perPcMap by streamDeps.streamSettings.perPcOverrides.collectAsStateWithLifecycle()
    val hostFeatures by sources.hostFeatures.state.collectAsStateWithLifecycle()
    val moonlightFacts by streamDeps.moonlightHostFacts.state.collectAsStateWithLifecycle()

    val sparse = perPcMap[connectionId] ?: StreamSettingsOverride.EMPTY
    val resolved =
        remember(connectionId, panel, global, sparse, streamDeps) {
            streamDeps.streamSettings.resolve(hostId = connectionId, appId = null, panel = panel)
        }
    val capabilities =
        remember(connectionId, isMoonlight, panel, hostFeatures, moonlightFacts, streamDeps) {
            val moonlightVendor =
                sources.controller.deps.moonlight
                    .rememberedHost(connectionId)
                    ?.vendor
            capabilitiesForHost(
                connectionId = connectionId,
                isMoonlight = isMoonlight,
                streamDeps = streamDeps,
                hostFeatures = hostFeatures[connectionId],
                moonlightInfo = moonlightFacts[connectionId],
                moonlightVendor = moonlightVendor,
            )
        }
    val autoSummary = remember(context, panel) { formatAutoDisplaySummary(context, panel) }
    val editorUi =
        remember(resolved, sparse, autoSummary, capabilities) {
            StreamSettingsEditorUi(
                effective = resolved.effective,
                sparseOverride = sparse,
                autoDisplaySummary = autoSummary,
                capabilities = capabilities,
                showResetAll = !sparse.isEmpty,
                resolvedWidth = resolved.targetWidth,
                resolvedHeight = resolved.targetHeight,
                resolvedRefreshHz = resolved.targetRefreshHz,
            )
        }
    PcStreamQualityOverlayChrome(
        editorUi = editorUi,
        onEffectiveChange = { applyPcEffectiveOverride(streamDeps, connectionId, it, global) },
        onOverrideChange = { streamDeps.streamSettings.perPcStore.updateOverride(connectionId, it) },
        onResetAll = { streamDeps.streamSettings.perPcStore.reset(connectionId) },
        onDismiss = onDismiss,
    )
}

private fun applyPcEffectiveOverride(
    streamDeps: MainShellStreamDeps,
    connectionId: String,
    desired: StreamQuickSettings,
    global: StreamQuickSettings,
) {
    val next = sparseOverrideFrom(desired = desired, parent = global)
    streamDeps.streamSettings.perPcStore.updateOverride(connectionId, next)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PcStreamQualityOverlayChrome(
    editorUi: StreamSettingsEditorUi,
    onEffectiveChange: (StreamQuickSettings) -> Unit,
    onOverrideChange: (StreamSettingsOverride) -> Unit,
    onResetAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isTv = LocalIsTelevision.current
    if (isTv || LocalIsHandheld.current) {
        PcStreamQualityDrawer(
            editorUi = editorUi,
            isTv = isTv,
            onEffectiveChange = onEffectiveChange,
            onOverrideChange = onOverrideChange,
            onResetAll = onResetAll,
            onDismiss = onDismiss,
        )
    } else {
        val sheetState =
            rememberBottomSheetState(
                initialValue = SheetValue.Hidden,
                enabledValues = STREAM_QUALITY_SHEET_VALUES,
            )
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            containerColor = DishTheme.colors.surfaceFloating,
        ) {
            StreamSettingsEditorPanel(
                ui = editorUi,
                onEffectiveChange = onEffectiveChange,
                onOverrideChange = onOverrideChange,
                onResetAll = onResetAll,
                modifier = Modifier.fillMaxWidth().padding(horizontal = DishSpace.s6, vertical = DishSpace.s4),
            )
        }
    }
}

@Composable
private fun PcStreamQualityDrawer(
    editorUi: StreamSettingsEditorUi,
    isTv: Boolean,
    onEffectiveChange: (StreamQuickSettings) -> Unit,
    onOverrideChange: (StreamSettingsOverride) -> Unit,
    onResetAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    BackHandler(enabled = true, onBack = onDismiss)
    val colors = DishTheme.colors
    val firstFocus = remember { FocusRequester() }
    val scrimInteraction = remember { MutableInteractionSource() }
    val panelInteraction = remember { MutableInteractionSource() }
    val drawerWidth = if (isTv) DishLayout.tvDrawerWidth else DishLayout.handheldDrawerWidth
    LaunchedEffect(Unit) { firstFocus.requestFocusWithRetry() }
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(colors.scrim)
                .onPreviewKeyEvent { handlePcQualityDismissKey(it, onDismiss) },
    ) {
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
                    .width(drawerWidth)
                    .fillMaxHeight()
                    .padding(DishSpace.s4)
                    .clip(DishShape.card)
                    .drawDishSurface(shape = DishShape.card, fillColor = colors.surfaceFloating, borderColor = colors.outline)
                    .clickable(interactionSource = panelInteraction, indication = null, onClick = ::noopQualityOverlayClick)
                    .focusGroup()
                    .padding(DishSpace.s6),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth(),
            ) {
                DishText(text = stringResource(id = R.string.dish_stream_quality), style = DishType.heading, color = colors.onSurface)
                DishTextButton(
                    text = stringResource(id = R.string.dish_close),
                    onClick = onDismiss,
                    modifier = Modifier.focusRequester(firstFocus),
                )
            }
            StreamSettingsEditorPanel(
                ui = editorUi,
                onEffectiveChange = onEffectiveChange,
                onOverrideChange = onOverrideChange,
                onResetAll = onResetAll,
                title = "",
                modifier = Modifier.weight(1f),
            )
        }
    }
}

internal fun capabilitiesForHost(
    connectionId: String,
    isMoonlight: Boolean,
    streamDeps: MainShellStreamDeps,
    hostFeatures: HostFeatureSet?,
    moonlightInfo: MoonlightHostFacts?,
    moonlightVendor: MoonlightVendor?,
): StreamCapabilitiesUi {
    val panel = streamDeps.viewerDeviceSource.panel()
    val decoders = streamDeps.viewerDeviceSource.decoders(panel)
    return if (isMoonlight) {
        moonlightStreamCapabilities(panel, decoders, moonlightInfo, moonlightVendor)
    } else {
        satelliteStreamCapabilities(panel, decoders, hostFeatures, hasConnection = connectionId.isNotBlank())
    }
}

private fun handlePcQualityDismissKey(
    event: KeyEvent,
    onDismiss: () -> Unit,
): Boolean {
    val dismiss = event.key == Key.Back || event.key == Key.Escape || event.key == Key.ButtonB
    if (!dismiss || event.type != KeyEventType.KeyDown) return false
    onDismiss()
    return true
}

private fun noopQualityOverlayClick() = Unit

@OptIn(ExperimentalMaterial3Api::class)
private val STREAM_QUALITY_SHEET_VALUES = setOf(SheetValue.Hidden, SheetValue.Expanded)
