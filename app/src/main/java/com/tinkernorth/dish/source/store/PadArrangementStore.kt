// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.PadArrangement
import com.tinkernorth.dish.repository.PadArrangementRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

// How a person arranged the on-screen pad, per skin; a skin with none is laid out as the skin has it.
@Singleton
class PadArrangementStore
    @Inject
    constructor(
        private val repo: PadArrangementRepository,
    ) : AbstractStateSource<Map<GamepadSkin, PadArrangement>>(initialState = emptyMap()) {
        init {
            setState(repo.all())
        }

        fun arrangementFor(skin: GamepadSkin): PadArrangement = state.value[skin] ?: PadArrangement()

        fun arrangementOf(skin: GamepadSkin): Flow<PadArrangement> =
            state
                .map { all -> all[skin] ?: PadArrangement() }
                .distinctUntilChanged()

        fun save(
            skin: GamepadSkin,
            arrangement: PadArrangement,
        ) {
            val isTheSkinsOwn = arrangement == PadArrangement()
            if (isTheSkinsOwn) reset(skin) else keep(skin, arrangement)
        }

        fun reset(skin: GamepadSkin) {
            repo.remove(skin)
            setState { it - skin }
        }

        private fun keep(
            skin: GamepadSkin,
            arrangement: PadArrangement,
        ) {
            repo.put(skin, arrangement)
            setState { it + (skin to arrangement) }
        }
    }
