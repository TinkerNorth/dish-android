// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

internal fun isSelfStream(
    entry: ActiveStreamInfoDto,
    selfDeviceId: String?,
    selfStreamId: Long?,
): Boolean =
    (selfStreamId != null && entry.streamId == selfStreamId) ||
        (!selfDeviceId.isNullOrBlank() && entry.deviceId == selfDeviceId)

internal fun videoSummaryOf(video: StreamVideoDto?): String {
    val v = video ?: return ""
    if (v.height <= 0 || v.fps <= 0) return ""
    return "${v.height}p ${v.fps}fps"
}

internal fun activeStreamInfoOf(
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
        hasVideo = dto.hasVideo,
        hasAudio = dto.hasAudio,
        audioChannels = dto.audioChannels.takeIf { it > 0 } ?: SOUND_CHANNELS,
    )

internal fun rosterMemberInfoOf(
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
