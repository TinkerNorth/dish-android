// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.core.model

// 4096 shards of 1,140 bytes: the largest frame the lane can carry.
const val MAX_FRAME_BYTES = 4_669_440

const val SOUND_CODEC = "opus"
const val SOUND_CHANNELS = 2
const val SOUND_SAMPLE_RATE = 48_000
const val SOUND_FRAME_US = 5_000

private const val STREAM_SALT_HEX_LEN = 32
private const val VIEWER_TAG_HEX_LEN = 16
private const val HIGHEST_PORT = 65_535
private const val U32_MAX = 0xFFFF_FFFFL

private fun streamVideoOf(dto: StreamVideoDto): StreamVideo? {
    val codec = videoCodecOf(dto.codec) ?: return null
    val hasAShape = dto.width > 0 && dto.height > 0 && dto.fps > 0
    return if (hasAShape) StreamVideo(codec, dto.width, dto.height, dto.fps) else null
}

// The one sound the viewer plays: anything else is a stream without sound.
private fun playsHere(dto: StreamAudioDto): Boolean {
    val hasOurShape = dto.channels == SOUND_CHANNELS && dto.sampleRate == SOUND_SAMPLE_RATE && dto.frameUs == SOUND_FRAME_US
    return dto.codec == SOUND_CODEC && hasOurShape
}

private fun isAnAddress(dto: ScreenStreamDto): Boolean = dto.id in 1..U32_MAX && dto.port in 1..HIGHEST_PORT

private fun isHexOf(
    length: Int,
    text: String,
): Boolean = text.length == length && text.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

private fun isKeyed(dto: ScreenStreamDto): Boolean = isHexOf(STREAM_SALT_HEX_LEN, dto.salt) && isHexOf(VIEWER_TAG_HEX_LEN, dto.viewerTag)

// Null for an offer the native viewer could not open as it stands: it is never opened by halves.
internal fun screenStreamOf(dto: ScreenStreamDto): ScreenStream? {
    val cipher = mediaCipherOf(dto.aead) ?: return null
    val video = dto.video?.let(::streamVideoOf)
    val showsWhatItNames = dto.video == null || video != null
    val isWhole = isAnAddress(dto) && isKeyed(dto) && dto.maxFrameBytes in 1..MAX_FRAME_BYTES
    if (!isWhole || !showsWhatItNames) return null
    return ScreenStream(
        id = dto.id,
        port = dto.port,
        saltHex = dto.salt,
        viewerTag = dto.viewerTag.lowercase(),
        cipher = cipher,
        video = video,
        hasSound = dto.audio?.let(::playsHere) == true,
        reportEveryFrames = dto.reportEveryFrames.coerceAtLeast(1),
        maxFrameBytes = dto.maxFrameBytes,
        captureStrategy = dto.captureStrategy?.takeIf { it.isNotBlank() },
    )
}
