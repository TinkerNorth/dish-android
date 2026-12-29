// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

internal fun streamCreateOfferOf(dto: StreamCreateReplyDto): StreamCreateOffer? {
    val entry = dto.stream ?: return null
    if (!dto.ok || entry.streamId <= 0L) return null
    val resolvedAudioCh = dto.audioChannels?.takeIf { it > 0 } ?: entry.audioChannels
    return StreamCreateOffer(
        streamId = entry.streamId,
        port = dto.port,
        saltHex = dto.salt,
        viewerTag = dto.viewerTag,
        aead = dto.aead?.takeIf(String::isNotBlank),
        video = entry.video?.let(::streamVideoOf),
        hasSound = entry.hasAudio && resolvedAudioCh > 0,
        audioChannels = resolvedAudioCh,
        capturedChannels = dto.capturedChannels?.takeIf { it > 0 },
        soundStrategy = hostSoundStrategyOf(entry.soundStrategy),
        reportEveryFrames = dto.reportEveryFrames,
        maxFrameBytes = dto.maxFrameBytes,
        fastPath = parseFastPathCode(dto.fastPath, defaultCode = 2),
        displayId = dto.displayId?.takeIf(String::isNotBlank) ?: entry.displaySourceId.takeIf(String::isNotBlank),
        inputPolicy = dto.inputPolicy?.let(::inputControlModeOf) ?: inputControlModeOf(entry.inputPolicy),
    )
}

internal fun streamPatchResultOf(dto: StreamPatchReplyDto): StreamPatchResult? {
    if (!dto.ok) return null
    val fastPath = parseFastPathCode(dto.fastPath, defaultCode = 1)
    val entry = dto.stream
    val audioCh = dto.audioChannels?.takeIf { it > 0 } ?: entry?.audioChannels ?: SOUND_CHANNELS
    val hasSound = entry?.hasAudio ?: (dto.audioChannels?.let { it > 0 } ?: false)
    val rotated =
        if (fastPath == 3 && hasRotatedCredentials(dto, entry)) {
            buildRotatedPatchOffer(dto, checkNotNull(entry), fastPath, hasSound, audioCh)
        } else {
            null
        }
    return StreamPatchResult(
        fastPath = fastPath,
        streamId = entry?.streamId ?: 0L,
        video = entry?.video?.let(::streamVideoOf),
        hasSound = hasSound,
        audioChannels = audioCh,
        capturedChannels = dto.capturedChannels?.takeIf { it > 0 },
        soundStrategy = hostSoundStrategyOf(entry?.soundStrategy),
        displayId = resolvePatchDisplayId(dto, entry),
        inputPolicy = resolvePatchInputPolicy(dto, entry),
        rotatedOffer = rotated,
    )
}

private fun hasRotatedCredentials(
    dto: StreamPatchReplyDto,
    entry: ActiveStreamInfoDto?,
): Boolean = entry != null && dto.port != null && !dto.salt.isNullOrBlank() && !dto.viewerTag.isNullOrBlank()

private fun buildRotatedPatchOffer(
    dto: StreamPatchReplyDto,
    entry: ActiveStreamInfoDto,
    fastPath: Int,
    hasSound: Boolean,
    audioCh: Int,
): StreamCreateOffer =
    StreamCreateOffer(
        streamId = entry.streamId,
        port = checkNotNull(dto.port),
        saltHex = checkNotNull(dto.salt),
        viewerTag = checkNotNull(dto.viewerTag),
        aead = dto.aead?.takeIf(String::isNotBlank),
        video = entry.video?.let(::streamVideoOf),
        hasSound = hasSound,
        audioChannels = audioCh,
        capturedChannels = dto.capturedChannels?.takeIf { it > 0 },
        soundStrategy = hostSoundStrategyOf(entry.soundStrategy),
        reportEveryFrames = dto.reportEveryFrames,
        maxFrameBytes = dto.maxFrameBytes,
        fastPath = fastPath,
        displayId = resolvePatchDisplayId(dto, entry),
        inputPolicy = resolvePatchInputPolicy(dto, entry) ?: InputControlMode.INTERACTIVE,
    )

private fun resolvePatchDisplayId(
    dto: StreamPatchReplyDto,
    entry: ActiveStreamInfoDto?,
): String? = dto.displayId?.takeIf(String::isNotBlank) ?: entry?.displaySourceId?.takeIf(String::isNotBlank)

private fun resolvePatchInputPolicy(
    dto: StreamPatchReplyDto,
    entry: ActiveStreamInfoDto?,
): InputControlMode? = dto.inputPolicy?.let(::inputControlModeOf) ?: entry?.inputPolicy?.let(::inputControlModeOf)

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
