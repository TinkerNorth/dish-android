// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.source.audio

/**
 * One emulated pad's speaker endpoint, addressed the way MSG_SPEAKER_AUDIO arrives.
 *
 * Resolved once per plan, never per frame: 50 frames a second per stream land on the native
 * dispatch thread, which must not spend them walking connection maps.
 */
data class SpeakerTarget(
    val slotId: String,
    val sessionHandle: Int,
    val controllerIndex: Int,
    /** [PadAudioRoute.playbackDeviceId] for the slot: the pad's own endpoint, or the platform's choice. */
    val playbackDeviceId: Int,
    /** Which of the endpoint's lane pairs this voice writes. */
    val lane: PlayoutLane = PlayoutLane.SPEAKER,
    /**
     * The width to open the endpoint at: the wire's stereo, or the pad's own 4 (the haptic lane
     * needs 4; the speaker lane opens at 4 on the same pad so its stereo never lands on the
     * actuators).
     */
    val deviceChannels: Int = PlayoutLane.STEREO_CHANNELS,
)

/**
 * The two lane pairs of a DualSense's own render endpoint. Each is its own voice rather than a
 * mix into one track: the streams are independent on the wire (own seq, own silence
 * suppression), so pairing their windows would need a clock the push model has not got.
 */
enum class PlayoutLane(
    val pairOffset: Int,
) {
    SPEAKER(0),
    HAPTICS(2),
    ;

    companion object {
        const val STEREO_CHANNELS = 2
        const val QUAD_CHANNELS = 4
    }
}

/**
 * Everything the eligibility rule knows about one slot, flattened out of the capability model
 * and the connection hub so the rule itself stays pure.
 *
 * [speakerEnabled] is the composed answer, not the raw toggle, and is the same set the
 * descriptor's CAP_SPEAKER is projected from.
 */
data class SpeakerSlotInput(
    val slotId: String,
    val sessionHandle: Int,
    val controllerIndex: Int,
    val streaming: Boolean,
    val speakerEnabled: Boolean,
    val playbackDeviceId: Int = NO_AUDIO_DEVICE,
    /** The composed [com.tinkernorth.dish.core.model.Feature.HAPTIC_AUDIO] answer, like [speakerEnabled]. */
    val hapticEnabled: Boolean = false,
    /** [PadAudioRoute.playbackChannels]: 0 = unknown, which opens as stereo. */
    val playbackChannels: Int = 0,
)

/**
 * What the playback engine should be holding open right now, keyed by the address the frames
 * carry so the delivery path is one map lookup.
 */
data class SpeakerPlayoutPlan(
    val voices: Map<Long, SpeakerTarget>,
) {
    /** What decides whether the native dispatch thread is worth starting. */
    val playing: Boolean get() = voices.isNotEmpty()

    companion object {
        val IDLE = SpeakerPlayoutPlan(emptyMap())
    }
}

private const val INDEX_MASK = 0xFFFFFFFFL
private const val HANDLE_SHIFT = Int.SIZE_BITS + 1

/** (handle, controller index, lane) as one key; the unpack is never needed. */
fun speakerRouteKey(
    sessionHandle: Int,
    controllerIndex: Int,
    lane: PlayoutLane = PlayoutLane.SPEAKER,
): Long = speakerRouteKey(sessionHandle, controllerIndex, if (lane === PlayoutLane.HAPTICS) 1 else 0)

/** Primitive overload used on the 50 Hz audio dispatch thread (avoids Enum.ordinal). */
fun speakerRouteKey(
    sessionHandle: Int,
    controllerIndex: Int,
    laneCode: Int,
): Long =
    (sessionHandle.toLong() shl HANDLE_SHIFT) or
        ((laneCode and 1).toLong() shl Int.SIZE_BITS) or
        (controllerIndex.toLong() and INDEX_MASK)

/**
 * The speaker eligibility rule, in one place and with nothing else in it.
 *
 * A slot plays only where ALL of these hold: it is bound to a live satellite session that has
 * given it a controller index, the whole capability path carries a speaker and the user left it
 * on, and the emulated pad exists on the host (the descriptor applied). Each can move
 * independently at runtime, and any one of them going false has to close the track, which is why
 * this is a rule and not three scattered guards.
 *
 * Nothing here mirrors the microphone's privacy invariant, because the directions are not
 * symmetric: this stream is one the user's own PC sends to the user's own phone. The gate exists
 * so a slot the user switched off does not open an audio output, and so a track is never held for
 * a pad that is gone.
 */
fun speakerPlayoutPlanFor(slots: Collection<SpeakerSlotInput>): SpeakerPlayoutPlan {
    val voices = LinkedHashMap<Long, SpeakerTarget>()
    for (slot in slots) {
        if (!slot.isAddressable) continue
        val channels = slot.endpointChannels()

        if (slot.speakerEnabled) voices.putVoice(slot, PlayoutLane.SPEAKER, channels)
        // The haptic lane needs its pair to exist at the offset it writes.
        val hapticPairExists = channels >= PlayoutLane.QUAD_CHANNELS
        if (slot.hapticEnabled && hapticPairExists) voices.putVoice(slot, PlayoutLane.HAPTICS, channels)
    }
    return SpeakerPlayoutPlan(voices)
}

private val SpeakerSlotInput.isAddressable: Boolean
    get() = streaming && sessionHandle >= 0 && controllerIndex >= 0

// The endpoint's own width when the platform reported one, so a 4-channel pad gets its stereo on
// the speaker pair and not spread across the actuators.
private fun SpeakerSlotInput.endpointChannels(): Int = endpointChannelsOf(playbackChannels)

/** The width an endpoint is opened at: what the platform reported, else the wire's stereo. */
internal fun endpointChannelsOf(playbackChannels: Int): Int = if (playbackChannels > 0) playbackChannels else PlayoutLane.STEREO_CHANNELS

private fun MutableMap<Long, SpeakerTarget>.putVoice(
    slot: SpeakerSlotInput,
    lane: PlayoutLane,
    channels: Int,
) {
    this[speakerRouteKey(slot.sessionHandle, slot.controllerIndex, lane)] =
        SpeakerTarget(
            slotId = slot.slotId,
            sessionHandle = slot.sessionHandle,
            controllerIndex = slot.controllerIndex,
            playbackDeviceId = slot.playbackDeviceId,
            lane = lane,
            deviceChannels = channels,
        )
}
// How much silence to slip in front of a window to rebuild the anti-underrun cushion.
// The satellite sends nothing for a digitally silent window, so a live stream goes quiet for
// seconds at a time and the track drains. Resuming into a drained track leaves no cushion at all,
// which is the condition the two-window start threshold exists to prevent.
// Silence rather than a pause-and-re-prime: withholding windows until the threshold is met again
// would strand a sound shorter than the cushion, leaving a lone 20 ms blip unplayed until the next
// one arrived. Writing silence delays the resumed audio by the same 40 ms and can never swallow it.
// The signal is the track's own underrun counter, which keeps wrapping frame arithmetic out of the
// one path where a bug is audible.

/**
 * Samples of silence to write before the next window, or 0 to write it straight through.
 *
 * [lastSeenUnderruns] is what this session observed the last time it refilled. A counter that
 * has not moved means the track kept up; one that went backwards means it was reset under us
 * (a flush, or a new track on the same session), which is not an underrun to compensate for.
 */
fun refillSamples(
    playing: Boolean,
    underruns: Int,
    lastSeenUnderruns: Int,
    cushionSamples: Int,
): Int {
    // Not playing yet: the start threshold owns the cushion until it does.
    if (!playing) return 0
    if (cushionSamples <= 0) return 0
    return if (underruns > lastSeenUnderruns) cushionSamples else 0
}
