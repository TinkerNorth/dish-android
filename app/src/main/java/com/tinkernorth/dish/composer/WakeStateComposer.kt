// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.architecture.abstracts.AbstractComposer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

data class WakeState(
    val streamingSlotCount: Int,
    val shouldKeepScreenOn: Boolean,
    val keepsAwake: Boolean,
    val isViewing: Boolean = false,
    val isPlayingSoundAlone: Boolean = false,
) {
    companion object {
        val Idle = WakeState(streamingSlotCount = 0, shouldKeepScreenOn = false, keepsAwake = false)
    }
}

@Singleton
class WakeStateComposer
    @Inject
    constructor(
        private val play: PlayComposer,
        scope: CoroutineScope,
    ) : AbstractComposer<WakeState>(scope, WakeState.Idle) {
        override fun upstream(): Flow<WakeState> = play.state.map(::wakeStateFor).distinctUntilChanged()
    }

internal fun wakeStateFor(play: PlayState): WakeState =
    WakeState(
        streamingSlotCount = play.playing.size,
        shouldKeepScreenOn = holdsTheScreenOn(play),
        keepsAwake = keepsThePhoneAwake(play),
        isViewing = play.isViewing,
        isPlayingSoundAlone = play.viewing == ViewingHere.SOUND,
    )
