// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.core.model.HostFeatureSet
import com.tinkernorth.dish.core.model.HostScreenPipeline
import com.tinkernorth.dish.core.model.STREAM_REFRESH_AUTO_HZ
import com.tinkernorth.dish.core.model.StreamFramePacing
import com.tinkernorth.dish.core.model.VideoCodec
import com.tinkernorth.dish.core.net.moonlight.MoonlightVendor
import com.tinkernorth.dish.source.screen.DecoderFacts
import com.tinkernorth.dish.source.screen.PanelFacts
import com.tinkernorth.dish.source.store.MoonlightHostFacts
import com.tinkernorth.dish.ui.kit.DishList
import java.util.Locale

/** Local device stream capability baseline for Settings global defaults and host intersections. */
internal fun localDeviceStreamCapabilities(
    panel: PanelFacts,
    decoders: List<DecoderFacts>,
): StreamCapabilitiesUi =
    StreamCapabilitiesUi(
        hdrSupported = panel.hdr10 && decoders.any { it.hdr10 },
        chroma444Supported = false,
        virtualDisplaySupported = true,
        pyrowaveSupported = false,
        sessionModeSupported = true,
        av1Supported = decoders.any { it.codec == VideoCodec.AV1 },
        hevcSupported = decoders.any { it.codec == VideoCodec.HEVC },
        liveReconfigureSupported = true,
        supportedRefreshPresetsHz = refreshPresetsForPanel(panel.refreshHz, panel.supportedRefreshRatesHz),
    )

/** Intersects local Android display/decoder capabilities with Satellite D-103 host capabilities. */
internal fun satelliteStreamCapabilities(
    panel: PanelFacts,
    decoders: List<DecoderFacts>,
    hostFeatures: HostFeatureSet?,
    hasConnection: Boolean = true,
): StreamCapabilitiesUi {
    val local = localDeviceStreamCapabilities(panel, decoders)
    val pipeline = hostFeatures?.screenPipeline
    val hostCodecs = reportedHostCodecs(pipeline)
    val hostHasAv1 = hostCodecs == null || VideoCodec.AV1.wire in hostCodecs
    val hostHasHevc = hostCodecs == null || VideoCodec.HEVC.wire in hostCodecs
    val hostVirtual = hasConnection && hostFeatures?.screen != false && pipeline?.virtualDisplaySupported != false
    return StreamCapabilitiesUi(
        hdrSupported = local.hdrSupported && hostSupportsHdr(pipeline),
        chroma444Supported = local.chroma444Supported && hostSupportsChroma444(pipeline),
        virtualDisplaySupported = hostVirtual,
        pyrowaveSupported = false,
        sessionModeSupported = true,
        av1Supported = local.av1Supported && hostHasAv1,
        hevcSupported = local.hevcSupported && hostHasHevc,
        liveReconfigureSupported = pipeline?.liveReconfigureSupported != false,
        supportedPacingModes = reportedHostPacingModes(pipeline?.pacingModes),
        supportedRefreshPresetsHz = capRefreshPresetsForHost(local.supportedRefreshPresetsHz, pipeline),
    )
}

/** Intersects local Android display/decoder capabilities with Moonlight host capabilities. */
internal fun moonlightStreamCapabilities(
    panel: PanelFacts,
    decoders: List<DecoderFacts>,
    moonlightInfo: MoonlightHostFacts?,
    moonlightVendor: MoonlightVendor?,
): StreamCapabilitiesUi {
    val local = localDeviceStreamCapabilities(panel, decoders)
    val virtualOk =
        moonlightInfo?.supportsVirtualDisplay == true ||
            moonlightVendor == MoonlightVendor.APOLLO ||
            moonlightVendor == MoonlightVendor.VIBEPOLLO
    return StreamCapabilitiesUi(
        hdrSupported = local.hdrSupported && (moonlightInfo == null || moonlightInfo.supportsHevcHdr10 || moonlightInfo.supportsAv1Hdr10),
        chroma444Supported = local.chroma444Supported && moonlightInfo?.supportsYuv444 == true,
        virtualDisplaySupported = virtualOk,
        pyrowaveSupported = false,
        sessionModeSupported = false,
        av1Supported = local.av1Supported && (moonlightInfo == null || moonlightInfo.supportsAv1),
        hevcSupported = local.hevcSupported && (moonlightInfo == null || moonlightInfo.supportsHevc),
        liveReconfigureSupported = true,
        isMoonlight = true,
        supportedRefreshPresetsHz = local.supportedRefreshPresetsHz,
    )
}

private fun hostSupportsHdr(pipeline: HostScreenPipeline?): Boolean =
    when {
        pipeline == null -> true
        pipeline.hdr10Supported -> true
        pipeline.encoders?.any { it.hdr10 } == true -> true
        pipeline.hdr10ExplicitlyUnsupported -> false
        else -> true
    }

private fun hostSupportsChroma444(pipeline: HostScreenPipeline?): Boolean =
    pipeline?.chroma444 == true || pipeline?.encoders?.any { it.chroma444 } == true

private fun capRefreshPresetsForHost(
    localPresets: DishList<Int>,
    pipeline: HostScreenPipeline?,
): DishList<Int> {
    val hostMaxHz = maxOf(pipeline?.virtualDisplayMaxRefreshHz ?: 0, pipeline?.physicalMaxRefreshHz ?: 0)
    return if (hostMaxHz > 0) {
        DishList(localPresets.filter { it == STREAM_REFRESH_AUTO_HZ || it <= hostMaxHz })
    } else {
        localPresets
    }
}

private fun reportedHostCodecs(pipeline: HostScreenPipeline?): Set<String>? {
    if (pipeline == null) return null
    val merged = linkedSetOf<String>()
    pipeline.codecs?.forEach { if (it.isNotBlank()) merged.add(it.lowercase(Locale.ROOT)) }
    pipeline.encoders?.forEach { if (it.codec.isNotBlank()) merged.add(it.codec.lowercase(Locale.ROOT)) }
    return merged.takeIf { it.isNotEmpty() }
}

private fun reportedHostPacingModes(wireModes: List<String>?): DishList<StreamFramePacing> {
    if (wireModes.isNullOrEmpty()) return StreamCapabilitiesUi.DEFAULT_PACING_MODES
    val parsed =
        StreamFramePacing.entries.filter { mode ->
            wireModes.any { it.equals(mode.wire, ignoreCase = true) }
        }
    return if (parsed.isNotEmpty()) DishList(parsed) else StreamCapabilitiesUi.DEFAULT_PACING_MODES
}
