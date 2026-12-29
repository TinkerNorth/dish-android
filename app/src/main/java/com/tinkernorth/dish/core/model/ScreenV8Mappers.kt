// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

internal fun virtualDisplayDriverOf(dto: VirtualDisplayDriverDto): VirtualDisplayDriverInfo =
    VirtualDisplayDriverInfo(
        available = dto.available,
        driverName = dto.driverName?.takeIf(String::isNotBlank),
        maxVirtualDisplays = dto.maxVirtualDisplays,
        activeVirtualDisplays = dto.activeVirtualDisplays,
    )

internal fun displaySourceOf(dto: DisplaySourceDto): DisplaySourceInfo =
    DisplaySourceInfo(
        id = dto.id,
        name = dto.name,
        virtual = dto.virtual,
        width = dto.width,
        height = dto.height,
        refreshHz = dto.refreshHz,
        hdr10 = dto.hdr10,
        active = dto.active,
    )

internal fun displaysCatalogOf(dto: DisplaysCatalogDto): DisplaysCatalog =
    DisplaysCatalog(
        displays = dto.displays.filter { it.id.isNotEmpty() }.map(::displaySourceOf),
        virtualDisplayDriver = virtualDisplayDriverOf(dto.virtualDisplayDriver),
    )

internal fun multiStreamMetaOf(dto: MultiStreamMetaDto): MultiStreamMeta =
    MultiStreamMeta(
        supported = dto.supported,
        callerRole = dto.callerRole,
        panicMuted = dto.panicMuted,
        virtualDisplayDriver = virtualDisplayDriverOf(dto.virtualDisplayDriver),
    )

internal fun streamCapacityOf(dto: StreamCapacityDto): StreamCapacity =
    StreamCapacity(
        activeStreams = dto.activeStreams,
        maxStreams = dto.maxStreams,
        encoderSessionsUsed = dto.encoderSessionsUsed,
        encoderSessionsMax = dto.encoderSessionsMax,
        activeVirtualDisplays = dto.activeVirtualDisplays,
        maxVirtualDisplays = dto.maxVirtualDisplays,
    )

internal fun activeStreamInfoOf(dto: ActiveStreamInfoDto): ActiveStreamInfo =
    ActiveStreamInfo(
        id = dto.id,
        deviceId = dto.deviceId,
        deviceName = dto.deviceName,
        displayId = dto.displayId,
        displayName = dto.displayName,
        inputMode = inputControlModeOf(dto.inputMode),
        isSelf = dto.isSelf,
        videoSummary = dto.videoSummary,
    )

internal fun rosterMemberInfoOf(dto: RosterMemberDto): RosterMemberInfo =
    RosterMemberInfo(
        streamId = dto.streamId,
        deviceId = dto.deviceId,
        deviceName = dto.deviceName,
        role = dto.role,
        displayId = dto.displayId,
        displayName = dto.displayName,
        inputMode = inputControlModeOf(dto.inputMode),
        isSelf = dto.isSelf,
        videoSummary = dto.videoSummary,
    )

internal fun nativeDishTvMatchOf(dto: NativeDishTvMatchDto?): NativeDishTvMatch? {
    val d = dto ?: return null
    if (d.deviceId.isBlank() && d.name.isBlank()) return null
    return NativeDishTvMatch(
        deviceId = d.deviceId,
        name = d.name,
        online = d.online,
        platform = d.platform,
    )
}
