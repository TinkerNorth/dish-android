// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.kit

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import com.tinkernorth.dish.ui.theme.DishSpace

@Composable
internal fun PlayCardLiveActionsRow(
    liveActions: DishList<DishPlayLiveActionUi>,
    onLiveActionClick: (String) -> Unit,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(DishSpace.s3),
        modifier = Modifier.fillMaxWidth().padding(top = DishSpace.s4),
    ) {
        liveActions.forEach { liveAction ->
            DishActionButton(
                action = DishActionUi(liveAction.label, filled = liveAction.filled, enabled = liveAction.enabled),
                onClick = { onLiveActionClick(liveAction.id) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
internal fun PlayCardLegacyActionBar(
    ui: DishPlayCardUi,
    onSoundToggle: () -> Unit,
    onStopClick: () -> Unit,
    soundAndStopBar: @Composable (DishPlaySoundActionUi, DishActionUi) -> Unit,
) {
    val sound = ui.soundAction
    val stop = ui.stopAction
    when {
        sound == null && stop == null -> Spacer(modifier = Modifier.height(DishSpace.s2))
        sound != null && stop != null -> soundAndStopBar(sound, stop)
        sound != null ->
            DishPlaySoundToggleButton(
                action = sound,
                onClick = onSoundToggle,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = DishSpace.s4)
                        .semantics { traversalIndex = PLAY_CARD_TRAVERSAL_PRIMARY },
            )
        stop != null ->
            DishActionButton(
                action = stop,
                onClick = onStopClick,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = DishSpace.s4)
                        .semantics {
                            ui.stopSpokenDescription?.let { stateDescription = it }
                            traversalIndex = PLAY_CARD_TRAVERSAL_PRIMARY
                        },
            )
    }
}

private const val PLAY_CARD_TRAVERSAL_PRIMARY = 2f
