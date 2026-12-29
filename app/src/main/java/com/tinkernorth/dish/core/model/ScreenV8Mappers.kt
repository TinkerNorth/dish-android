// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

internal fun displaySourceOf(dto: DisplaySourceDto): DisplaySourceInfo =
    DisplaySourceInfo(
        id = dto.id,
        name = dto.friendlyName?.takeIf(String::isNotBlank) ?: dto.label.ifBlank { dto.id },
        virtual = dto.kind.equals("virtual", ignoreCase = true),
        width = dto.width,
        height = dto.height,
        refreshHz = dto.refreshHz,
        hdr10 = dto.hdr10,
        active = dto.attachCount > 0,
        attachCount = dto.attachCount.coerceAtLeast(0),
    )

internal fun displaysCatalogOf(dto: DisplaysCatalogDto): DisplaysCatalog {
    val vdd = dto.virtualDisplayDriver
    val versionState = driverVersionStateOf(vdd.versionState)
    val driver =
        VirtualDisplayDriverInfo(
            available = vdd.installed,
            driverName = vdd.id?.takeIf(String::isNotBlank),
            version = vdd.version?.takeIf(String::isNotBlank),
            bundledVersion = vdd.bundledVersion?.takeIf(String::isNotBlank),
            versionState = versionState,
            maxVirtualDisplays = dto.maxVirtualDisplays,
            activeVirtualDisplays = dto.activeVirtualDisplays,
            maxDisplays = vdd.maxDisplays,
        )
    val canStart = dto.canStartSeparateScreen ?: dto.canCreateSeparateScreen ?: driver.canCreateVirtual
    val reason = separateScreenReasonOf(dto.virtualDisplayUnavailableReason ?: dto.separateScreenReason)
    return DisplaysCatalog(
        displays = dto.displays.filter { it.id.isNotEmpty() }.map(::displaySourceOf),
        virtualDisplayDriver = driver,
        canStartSeparateScreen = canStart,
        unavailableReason = reason,
    )
}

internal fun sessionSummaryOf(dto: SessionSummaryDto): SessionSummaryInfo =
    SessionSummaryInfo(
        displayId = dto.displayId,
        displayLabel = dto.displayLabel.ifBlank { dto.displayId },
        displayKind = dto.displayKind.ifBlank { "physical" },
        activeAppId = dto.activeApp?.id?.takeIf(String::isNotBlank),
        activeAppName = dto.activeApp?.name?.takeIf(String::isNotBlank),
        viewerCount = dto.viewerCount.coerceAtLeast(0),
        joinable = dto.joinable,
        isOwn = dto.isOwn,
        hasAudio = dto.hasAudio,
        includesCast = dto.includesCast,
        castTargetName = dto.castTargetName?.takeIf(String::isNotBlank),
    )

internal fun parseFastPathCode(
    element: JsonElement?,
    defaultCode: Int = 1,
): Int {
    val primitive = element?.jsonPrimitive ?: return defaultCode
    primitive.intOrNull?.let { return it }
    primitive.booleanOrNull?.let { return if (it) 1 else 0 }
    return defaultCode
}

internal fun multiStreamParsedOf(
    dto: MultiStreamMetaDto,
    selfDeviceId: String? = null,
    selfStreamId: Long? = null,
): MultiStreamParsed {
    val displays = dto.displays.filter { it.id.isNotEmpty() }.map(::displaySourceOf)
    val displayNames = displays.associate { it.id to it.name }
    val validStreams = dto.streams.filter { it.streamId > 0L }
    val sessions = dto.sessions.filter { it.displayId.isNotEmpty() }.map(::sessionSummaryOf)
    val callerRole = resolveCallerRole(dto, validStreams)
    val activeStreams = validStreams.map { activeStreamInfoOf(it, displayNames, selfDeviceId, selfStreamId) }
    val roster = validStreams.map { rosterMemberInfoOf(it, displayNames, selfDeviceId, selfStreamId) }
    val effectiveActiveStreams = computeEffectiveActiveStreamCount(dto, displays, validStreams, sessions)
    val otherVideoCount =
        dto.otherActiveVideoStreams
            ?: sessions.filterNot { it.isOwn }.sumOf { it.viewerCount }
    val separateReason = separateScreenReasonOf(dto.separateScreenReason ?: dto.virtualDisplayUnavailableReason)
    val canCreateVirtual =
        dto.canCreateVirtualDisplay
            ?: (dto.maxVirtualDisplays > 0 && dto.activeVirtualDisplays < dto.maxVirtualDisplays)
    val canStartSeparate =
        dto.canStartSeparateScreen
            ?: dto.canCreateSeparateScreen
            ?: (canCreateVirtual || dto.hasUnusedPhysicalDisplay == true)
    val meta =
        MultiStreamMeta(
            supported = dto.supported,
            callerRole = callerRole,
            panicMuted = dto.panicMutedGuests,
            virtualDisplayDriver =
                VirtualDisplayDriverInfo(
                    available = dto.maxVirtualDisplays > 0 && separateReason != SeparateScreenReason.DRIVER_OUTDATED,
                    versionState =
                        when (separateReason) {
                            SeparateScreenReason.DRIVER_OUTDATED -> DriverVersionState.OUTDATED
                            SeparateScreenReason.DRIVER_NOT_INSTALLED -> DriverVersionState.NOT_INSTALLED
                            SeparateScreenReason.DRIVER_UNHEALTHY -> DriverVersionState.UNHEALTHY
                            else -> if (dto.maxVirtualDisplays > 0) DriverVersionState.CURRENT else DriverVersionState.UNKNOWN
                        },
                    maxVirtualDisplays = dto.maxVirtualDisplays,
                    activeVirtualDisplays = dto.activeVirtualDisplays,
                ),
            canStartSeparateScreen = canStartSeparate,
            separateScreenReason = separateReason,
            capturedAudioChannels = dto.capturedAudioChannels?.takeIf { it > 0 },
            activeStreamCount = effectiveActiveStreams,
            otherActiveVideoStreams = otherVideoCount,
        )
    val capacity =
        StreamCapacity(
            activeStreams = effectiveActiveStreams,
            maxStreams = dto.maxStreams.coerceAtLeast(1),
            encoderSessionsUsed = maxOf(dto.activeVideoStreams ?: 0, validStreams.count { it.hasVideo }),
            encoderSessionsMax = dto.maxStreams.coerceAtLeast(1),
            activeVirtualDisplays = dto.activeVirtualDisplays,
            maxVirtualDisplays = dto.maxVirtualDisplays,
        )
    return MultiStreamParsed(meta, capacity, displays, activeStreams, roster, sessions)
}

internal fun streamsRosterOf(
    dto: MultiStreamMetaDto,
    selfDeviceId: String? = null,
    selfStreamId: Long? = null,
): StreamsRoster {
    val parsed = multiStreamParsedOf(dto, selfDeviceId = selfDeviceId, selfStreamId = selfStreamId)
    return StreamsRoster(
        epoch = dto.epoch,
        meta = parsed.meta,
        capacity = parsed.capacity,
        displays = parsed.displays,
        streams = parsed.streams,
        roster = parsed.roster,
        sessions = parsed.sessions,
    )
}

private fun resolveCallerRole(
    dto: MultiStreamMetaDto,
    validStreams: List<ActiveStreamInfoDto>,
): String {
    val explicit = dto.callerRole?.trim()?.lowercase()
    if (explicit == "admin" || explicit == "guest") return explicit
    val inferredAdmin =
        dto.streams.any { it.deviceId.isNotBlank() } ||
            dto.displays.any { !it.friendlyName.isNullOrBlank() } ||
            validStreams.any { it.ownerRole.equals("admin", ignoreCase = true) && it.deviceId.isBlank() }
    return if (inferredAdmin) "admin" else "guest"
}

private fun computeEffectiveActiveStreamCount(
    dto: MultiStreamMetaDto,
    displays: List<DisplaySourceInfo>,
    validStreams: List<ActiveStreamInfoDto>,
    sessions: List<SessionSummaryInfo>,
): Int {
    val explicit = dto.activeStreamCount ?: dto.activeViewerCount ?: 0
    val fromSessions = sessions.sumOf { it.viewerCount }
    val fromDisplays = displays.sumOf { it.attachCount }
    return maxOf(explicit, fromSessions, fromDisplays, validStreams.size)
}
