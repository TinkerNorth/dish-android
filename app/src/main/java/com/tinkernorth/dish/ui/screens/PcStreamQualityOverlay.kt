// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.model.sparseOverrideFrom
import com.tinkernorth.dish.core.net.moonlight.MoonlightHost
import com.tinkernorth.dish.core.net.moonlight.MoonlightVendor
import com.tinkernorth.dish.source.store.MoonlightHostFacts
import com.tinkernorth.dish.ui.kit.DishCard
import com.tinkernorth.dish.ui.kit.DishEyebrow
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishTonalButton
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.drawDishSurface
import com.tinkernorth.dish.ui.kit.tvLeftEdgeOpensDrawer
import com.tinkernorth.dish.ui.theme.DishLayout
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType

internal fun MainShellController.openAppLibrary(connectionId: String) {
    navViewModel.update { it.copy(selectedLibraryConnectionId = connectionId) }
}

internal fun MainShellController.closeAppLibrary() {
    navViewModel.update { it.copy(selectedLibraryConnectionId = null) }
}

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
        val colors = DishTheme.colors
        val scrimInteraction = remember { MutableInteractionSource() }
        val panelInteraction = remember { MutableInteractionSource() }
        val drawerWidth = if (isTv) DishLayout.tvDrawerWidth else DishLayout.handheldDrawerWidth
        Box(modifier = Modifier.fillMaxSize().background(colors.scrim)) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .clickable(interactionSource = scrimInteraction, indication = null, onClick = onDismiss),
            )
            Box(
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
                StreamSettingsEditorPanel(
                    ui = editorUi,
                    onEffectiveChange = onEffectiveChange,
                    onOverrideChange = onOverrideChange,
                    onResetAll = onResetAll,
                )
            }
        }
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
    val presets = refreshPresetsForPanel(panel.refreshHz, panel.supportedRefreshRatesHz)
    val hasAv1 = decoders.any { it.codec == VideoCodec.AV1 }
    val hasHevc = decoders.any { it.codec == VideoCodec.HEVC }
    val localHdr = panel.hdr10 && decoders.any { it.hdr10 }
    val localChroma444 = decoders.any { it.chroma444 }
    return if (isMoonlight) {
        val virtualOk =
            moonlightInfo?.supportsVirtualDisplay == true ||
                moonlightVendor == MoonlightVendor.APOLLO ||
                moonlightVendor == MoonlightVendor.VIBEPOLLO
        StreamCapabilitiesUi(
            hdrSupported = localHdr && (moonlightInfo == null || moonlightInfo.supportsHevcHdr10 || moonlightInfo.supportsAv1Hdr10),
            chroma444Supported = localChroma444 && moonlightInfo?.supportsYuv444 == true,
            virtualDisplaySupported = virtualOk,
            pyrowaveSupported = false,
            sessionModeSupported = false,
            av1Supported = hasAv1 && (moonlightInfo == null || moonlightInfo.supportsAv1),
            hevcSupported = hasHevc && (moonlightInfo == null || moonlightInfo.supportsHevc),
            supportedRefreshPresetsHz = presets,
        )
    } else {
        StreamCapabilitiesUi(
            hdrSupported = localHdr,
            chroma444Supported = localChroma444,
            virtualDisplaySupported = hostFeatures?.screen != false && connectionId.isNotBlank(),
            pyrowaveSupported = false,
            sessionModeSupported = true,
            av1Supported = hasAv1,
            hevcSupported = hasHevc,
            supportedRefreshPresetsHz = presets,
        )
    }
}

private fun noopQualityOverlayClick() = Unit

@OptIn(ExperimentalMaterial3Api::class)
private val STREAM_QUALITY_SHEET_VALUES = setOf(SheetValue.Hidden, SheetValue.Expanded)
