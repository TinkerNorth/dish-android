// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.main

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.PadArrangement
import com.tinkernorth.dish.core.model.PadControl
import com.tinkernorth.dish.core.model.PadOrientation
import com.tinkernorth.dish.core.model.largerSize
import com.tinkernorth.dish.core.model.padOrientationFor
import com.tinkernorth.dish.core.model.smallerSize
import com.tinkernorth.dish.source.store.LastPadSkinStore
import com.tinkernorth.dish.source.store.PadArrangementStore
import com.tinkernorth.dish.ui.common.ArrangeTouch
import com.tinkernorth.dish.ui.common.GamepadLayout
import com.tinkernorth.dish.ui.common.PadFrame
import com.tinkernorth.dish.ui.common.boundsOf
import com.tinkernorth.dish.ui.common.controlAt
import com.tinkernorth.dish.ui.common.padPointNear
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject

// The arranger: a finger picks a control and moves it, the title bar's actions size it and hide it,
// and each change a person settles on is kept for the on-screen pad. Opened with no style, it shows
// the one the pad last played as; a style chosen here is kept in its saved state, so the arranger
// opens on it again after Android ends the app's process.
@HiltViewModel
class PadArrangeViewModel
    @Inject
    constructor(
        private val arrangements: PadArrangementStore,
        lastSkin: LastPadSkinStore,
        private val savedState: SavedStateHandle,
    ) : ViewModel() {
        // Where the finger took hold of the control, from its centre, so it does not jump to the finger.
        private data class Hold(
            val control: PadControl,
            val offsetX: Float,
            val offsetY: Float,
            val moved: Boolean = false,
        )

        private val startingSkin = skinNamed(savedState.get<String>(EXTRA_GAMEPAD_SKIN)) ?: lastSkin.state.value

        private val _uiState =
            MutableStateFlow(
                PadArrangeUiState(
                    skin = startingSkin,
                    arrangement = arrangements.arrangementFor(startingSkin),
                ),
            )
        val uiState: StateFlow<PadArrangeUiState> = _uiState.asStateFlow()

        private var frame: PadFrame? = null
        private var currentOrientation: PadOrientation = PadOrientation.LANDSCAPE
        private var hold: Hold? = null

        internal fun onPadFrame(next: PadFrame) {
            frame = next
            val nextOrientation = padOrientationFor(next.width, next.height, next.density)
            val orientationChanged = nextOrientation != currentOrientation
            currentOrientation = nextOrientation
            if (orientationChanged) {
                hold = null
                _uiState.update { state ->
                    state.copy(
                        arrangement = arrangements.arrangementFor(state.skin, currentOrientation),
                        selection = null,
                    )
                }
            } else {
                _uiState.update { it.copy(selection = selectionOf(it.selection?.control, it.skin, it.arrangement)) }
            }
        }

        internal fun onArrangeTouch(touch: ArrangeTouch) {
            when (touch) {
                is ArrangeTouch.Press -> pressAt(touch.x, touch.y)
                is ArrangeTouch.Drag -> dragTo(touch.x, touch.y)
                ArrangeTouch.Release -> release()
            }
        }

        fun grow() {
            val selection = _uiState.value.selection ?: return
            if (!selection.canGrow) return
            val arrangement = _uiState.value.arrangement
            val asked = arrangement.placementOf(selection.control).sizePercent
            commit(arrangement.withSize(selection.control, largerSize(asked)))
        }

        // From the size drawn, so a control held below the size asked for shrinks at the first step.
        fun shrink() {
            val selection = _uiState.value.selection ?: return
            if (!selection.canShrink) return
            commit(_uiState.value.arrangement.withSize(selection.control, smallerSize(selection.sizePercent)))
        }

        fun toggleHidden() {
            val selection = _uiState.value.selection ?: return
            commit(_uiState.value.arrangement.withHidden(selection.control, !selection.hidden))
        }

        fun chooseSkin(skin: GamepadSkin) {
            if (skin == _uiState.value.skin) return
            hold = null
            savedState[EXTRA_GAMEPAD_SKIN] = skin.name
            _uiState.update {
                it.copy(
                    skin = skin,
                    arrangement = arrangements.arrangementFor(skin, currentOrientation),
                    selection = null,
                )
            }
        }

        fun reset() {
            hold = null
            arrangements.reset(_uiState.value.skin, currentOrientation)
            _uiState.update { it.copy(arrangement = PadArrangement(), selection = null) }
        }

        private fun pressAt(
            x: Float,
            y: Float,
        ) {
            val layout = currentLayout() ?: return
            val control = layout.controlAt(x, y)
            val bounds = control?.let(layout::boundsOf)
            hold = if (control != null && bounds != null) Hold(control, x - bounds.centerX, y - bounds.centerY) else null
            _uiState.update { it.copy(selection = selectionOf(control, it.skin, it.arrangement)) }
        }

        private fun dragTo(
            x: Float,
            y: Float,
        ) {
            val held = hold ?: return
            val room = frame ?: return
            val bounds = currentLayout()?.boundsOf(held.control) ?: return
            val centre = padPointNear(bounds, x - held.offsetX, y - held.offsetY, room.safeArea)
            hold = held.copy(moved = true)
            show(_uiState.value.arrangement.withCentre(held.control, centre))
        }

        private fun release() {
            val held = hold ?: return
            hold = null
            if (held.moved) save()
        }

        private fun commit(arrangement: PadArrangement) {
            show(arrangement)
            save()
        }

        private fun show(arrangement: PadArrangement) {
            _uiState.update {
                it.copy(arrangement = arrangement, selection = selectionOf(it.selection?.control, it.skin, arrangement))
            }
        }

        private fun save() {
            val state = _uiState.value
            arrangements.save(state.skin, state.arrangement, currentOrientation)
        }

        private fun currentLayout(): GamepadLayout? {
            val state = _uiState.value
            return frame?.let { arrangedLayout(it, state.skin, state.arrangement) }
        }

        private fun selectionOf(
            control: PadControl?,
            skin: GamepadSkin,
            arrangement: PadArrangement,
        ): PadSelection? = control?.let { padSelection(it, skin, arrangement, frame) }

        companion object {
            const val EXTRA_GAMEPAD_SKIN = "extra_gamepad_skin"
        }
    }

private fun skinNamed(name: String?): GamepadSkin? = GamepadSkin.entries.firstOrNull { it.name == name }
