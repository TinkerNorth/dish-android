// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.core.model.StickDeadzones
import com.tinkernorth.dish.source.store.LightBarEnabledStore
import com.tinkernorth.dish.source.store.MicEnabledStore
import com.tinkernorth.dish.source.store.MotionEnabledStore
import com.tinkernorth.dish.source.store.RumbleEnabledStore
import com.tinkernorth.dish.source.store.SpeakerEnabledStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Current motion toggle value for [slotId] (with store default). */
fun ControllerDetailViewModel.currentMotionFor(slotId: String): Boolean = motionState.value[slotId] ?: MotionEnabledStore.DEFAULT_ENABLED

/** Current rumble toggle value for [slotId] (with store default). */
fun ControllerDetailViewModel.currentRumbleFor(slotId: String): Boolean = rumbleState.value[slotId] ?: RumbleEnabledStore.DEFAULT_ENABLED

/** Current light-bar toggle value for [slotId] (with store default). */
fun ControllerDetailViewModel.currentLightBarFor(slotId: String): Boolean =
    lightBarState.value[slotId] ?: LightBarEnabledStore.DEFAULT_ENABLED

/** Current mic toggle value for [slotId] (with store default). */
fun ControllerDetailViewModel.currentMicFor(slotId: String): Boolean = micState.value[slotId] ?: MicEnabledStore.DEFAULT_ENABLED

/** Current speaker toggle value for [slotId] (with store default). */
fun ControllerDetailViewModel.currentSpeakerFor(slotId: String): Boolean = speakerState.value[slotId] ?: SpeakerEnabledStore.DEFAULT_ENABLED

/** Slot-scoped deadzone projection so detail leaves ignore edits to other slots. */
fun ControllerDetailViewModel.deadzoneFor(slotId: String): Flow<StickDeadzones> =
    deadzoneMap.map { it[slotId] ?: StickDeadzones() }.distinctUntilChanged()

/** Slot-scoped motion toggle projection. */
fun ControllerDetailViewModel.motionFor(slotId: String): Flow<Boolean> =
    motionState.map { it[slotId] ?: MotionEnabledStore.DEFAULT_ENABLED }.distinctUntilChanged()

/** Slot-scoped rumble toggle projection. */
fun ControllerDetailViewModel.rumbleFor(slotId: String): Flow<Boolean> =
    rumbleState.map { it[slotId] ?: RumbleEnabledStore.DEFAULT_ENABLED }.distinctUntilChanged()

/** Slot-scoped per-controller light bar follow-game projection. */
fun ControllerDetailViewModel.lightBarFor(slotId: String): Flow<Boolean> =
    lightBarState.map { it[slotId] ?: LightBarEnabledStore.DEFAULT_ENABLED }.distinctUntilChanged()

/** Slot-scoped microphone toggle projection. */
fun ControllerDetailViewModel.micFor(slotId: String): Flow<Boolean> =
    micState.map { it[slotId] ?: MicEnabledStore.DEFAULT_ENABLED }.distinctUntilChanged()
