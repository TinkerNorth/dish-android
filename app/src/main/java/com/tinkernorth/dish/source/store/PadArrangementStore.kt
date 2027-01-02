// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.store

import com.tinkernorth.dish.architecture.abstracts.AbstractStateSource
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.PadArrangement
import com.tinkernorth.dish.core.model.PadArrangementKey
import com.tinkernorth.dish.core.model.PadOrientation
import com.tinkernorth.dish.repository.PadArrangementRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

// How a person arranged the on-screen pad, per skin and orientation bucket; an untouched bucket
// falls back to the skin's own layout.
@Singleton
class PadArrangementStore
    @Inject
    constructor(
        private val repo: PadArrangementRepository,
    ) : AbstractStateSource<Map<PadArrangementKey, PadArrangement>>(initialState = emptyMap()) {
        init {
            setState(repo.allByOrientation())
        }

        fun arrangementFor(
            skin: GamepadSkin,
            orientation: PadOrientation = PadOrientation.LANDSCAPE,
        ): PadArrangement = state.value[PadArrangementKey(skin, orientation)] ?: PadArrangement()

        fun arrangementOf(
            skin: GamepadSkin,
            orientation: PadOrientation = PadOrientation.LANDSCAPE,
        ): Flow<PadArrangement> {
            val key = PadArrangementKey(skin, orientation)
            return state
                .map { all -> all[key] ?: PadArrangement() }
                .distinctUntilChanged()
        }

        fun save(
            skin: GamepadSkin,
            arrangement: PadArrangement,
            orientation: PadOrientation = PadOrientation.LANDSCAPE,
        ) {
            if (repo.isUnreadable(skin, orientation)) return
            val isTheSkinsOwn = arrangement == PadArrangement()
            if (isTheSkinsOwn) reset(skin, orientation) else keep(skin, arrangement, orientation)
        }

        // Resets both orientation buckets for this skin (used by tests and full-skin reset).
        fun reset(skin: GamepadSkin) {
            for (orientation in PadOrientation.entries) {
                repo.remove(skin, orientation)
            }
            val keys = PadOrientation.entries.map { PadArrangementKey(skin, it) }.toSet()
            setState { it - keys }
        }

        fun reset(
            skin: GamepadSkin,
            orientation: PadOrientation,
        ) {
            repo.remove(skin, orientation)
            setState { it - PadArrangementKey(skin, orientation) }
        }

        private fun keep(
            skin: GamepadSkin,
            arrangement: PadArrangement,
            orientation: PadOrientation,
        ) {
            repo.put(skin, arrangement, orientation)
            if (!repo.isUnreadable(skin, orientation)) {
                setState { it + (PadArrangementKey(skin, orientation) to arrangement) }
            }
        }
    }
