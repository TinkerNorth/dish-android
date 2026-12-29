// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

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
    )

internal fun displaysCatalogOf(dto: DisplaysCatalogDto): DisplaysCatalog =
    DisplaysCatalog(
        displays = dto.displays.filter { it.id.isNotEmpty() }.map(::displaySourceOf),
        virtualDisplayDriver =
            VirtualDisplayDriverInfo(
                available = dto.virtualDisplayDriver.installed,
                driverName = dto.virtualDisplayDriver.id?.takeIf(String::isNotBlank),
                maxVirtualDisplays = dto.maxVirtualDisplays,
                activeVirtualDisplays = dto.activeVirtualDisplays,
            ),
    )

internal fun multiStreamParsedOf(
    dto: MultiStreamMetaDto,
    selfDeviceId: String? = null,
    selfStreamId: Long? = null,
): MultiStreamParsed {
    val displays = dto.displays.filter { it.id.isNotEmpty() }.map(::displaySourceOf)
    val displayNames = displays.associate { it.id to it.name }
    val validStreams = dto.streams.filter { it.streamId > 0L }
    val callerIsAdmin =
        dto.streams.any { it.deviceId.isNotBlank() } ||
            dto.displays.any { !it.friendlyName.isNullOrBlank() } ||
            validStreams.any { it.ownerRole.equals("admin", ignoreCase = true) && it.deviceId.isBlank() }
    val activeStreams =
        validStreams.map { entry ->
            activeStreamInfoOf(entry, displayNames, selfDeviceId, selfStreamId)
        }
    val roster =
        validStreams.map { entry ->
            rosterMemberInfoOf(entry, displayNames, selfDeviceId, selfStreamId)
        }
    val meta =
        MultiStreamMeta(
            supported = true,
            callerRole = if (callerIsAdmin) "admin" else "guest",
            panicMuted = dto.panicMutedGuests,
            virtualDisplayDriver =
                VirtualDisplayDriverInfo(
                    available = dto.maxVirtualDisplays > 0,
                    maxVirtualDisplays = dto.maxVirtualDisplays,
                    activeVirtualDisplays = dto.activeVirtualDisplays,
                ),
        )
    val capacity =
        StreamCapacity(
            activeStreams = validStreams.size,
            maxStreams = dto.maxStreams.coerceAtLeast(1),
            encoderSessionsUsed = validStreams.count { it.hasVideo },
            encoderSessionsMax = dto.maxStreams.coerceAtLeast(1),
            activeVirtualDisplays = dto.activeVirtualDisplays,
            maxVirtualDisplays = dto.maxVirtualDisplays,
        )
    return MultiStreamParsed(meta, capacity, displays, activeStreams, roster)
}

internal fun streamCreateOfferOf(dto: StreamCreateReplyDto): StreamCreateOffer? {
    val entry = dto.stream ?: return null
    if (!dto.ok || entry.streamId <= 0L) return null
    return StreamCreateOffer(
        streamId = entry.streamId,
        port = dto.port,
        saltHex = dto.salt,
        viewerTag = dto.viewerTag,
        aead = dto.aead?.takeIf(String::isNotBlank),
        video = entry.video?.let(::streamVideoOf),
        hasSound = entry.hasAudio && entry.audioChannels > 0,
        audioChannels = entry.audioChannels,
        soundStrategy = hostSoundStrategyOf(entry.soundStrategy),
        reportEveryFrames = dto.reportEveryFrames,
        maxFrameBytes = dto.maxFrameBytes,
    )
}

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

private fun isSelfStream(
    entry: ActiveStreamInfoDto,
    selfDeviceId: String?,
    selfStreamId: Long?,
): Boolean =
    (selfStreamId != null && entry.streamId == selfStreamId) ||
        (!selfDeviceId.isNullOrBlank() && entry.deviceId == selfDeviceId)

private fun videoSummaryOf(video: StreamVideoDto?): String {
    val v = video ?: return ""
    if (v.height <= 0 || v.fps <= 0) return ""
    return "${v.height}p ${v.fps}fps"
}

private fun activeStreamInfoOf(
    dto: ActiveStreamInfoDto,
    displayNames: Map<String, String>,
    selfDeviceId: String?,
    selfStreamId: Long?,
): ActiveStreamInfo =
    ActiveStreamInfo(
        id = dto.streamId,
        deviceId = dto.deviceId,
        deviceName = dto.deviceName,
        displayId = dto.displaySourceId,
        displayName = displayNames[dto.displaySourceId] ?: dto.displaySourceId,
        inputMode = inputControlModeOf(dto.inputPolicy),
        isSelf = isSelfStream(dto, selfDeviceId, selfStreamId),
        videoSummary = videoSummaryOf(dto.video),
    )

private fun rosterMemberInfoOf(
    dto: ActiveStreamInfoDto,
    displayNames: Map<String, String>,
    selfDeviceId: String?,
    selfStreamId: Long?,
): RosterMemberInfo =
    RosterMemberInfo(
        streamId = dto.streamId,
        deviceId = dto.deviceId,
        deviceName = dto.deviceName,
        role = dto.ownerRole,
        displayId = dto.displaySourceId,
        displayName = displayNames[dto.displaySourceId] ?: dto.displaySourceId,
        inputMode = inputControlModeOf(dto.inputPolicy),
        isSelf = isSelfStream(dto, selfDeviceId, selfStreamId),
        videoSummary = videoSummaryOf(dto.video),
    )
