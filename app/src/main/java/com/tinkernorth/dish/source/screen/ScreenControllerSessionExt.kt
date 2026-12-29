// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.core.model.CastTargets
import com.tinkernorth.dish.core.model.DisplaysCatalog
import com.tinkernorth.dish.core.model.ResolvedStreamSettings
import com.tinkernorth.dish.core.model.ScreenResult
import com.tinkernorth.dish.core.model.StreamAudioRouteV8
import com.tinkernorth.dish.core.model.StreamSettingsOverride
import com.tinkernorth.dish.core.net.ScreenAnswer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

suspend fun ScreenController.switchStreamDisplay(
    id: String,
    displayId: String,
): ScreenResult = registry.onSession(id) { it.switchStreamDisplay(displayId) }

suspend fun ScreenController.setStreamAudioRoute(
    id: String,
    route: StreamAudioRouteV8,
): ScreenResult = registry.onSession(id) { it.setStreamAudioRoute(route) }

suspend fun ScreenController.refreshDisplays(id: String): ScreenAnswer<DisplaysCatalog> = fetchDisplays(id)

suspend fun ScreenController.refresh(id: String): ScreenResult = registry.onSession(id, PcScreenSession::read)

fun ScreenController.refreshAllConnected() {
    for (id in registry.sessionIds()) {
        controllerScope.launch { refresh(id) }
    }
}

fun ScreenController.refreshAsync(id: String) {
    if (registry.sessionOf(id) != null) {
        controllerScope.launch { refresh(id) }
    }
}

suspend fun ScreenController.applyLiveQuickSettings(
    id: String,
    resolved: ResolvedStreamSettings,
    liveOverride: StreamSettingsOverride = StreamSettingsOverride.EMPTY,
): ScreenResult = registry.onSession(id) { it.applyLiveQuickSettings(resolved, liveOverride) }

fun ScreenController.castTargets(id: String): Flow<ScreenAnswer<CastTargets>> =
    flow {
        while (true) {
            emit(queryCastTargets(id))
            delay(ScreenController.CAST_LOOK_EVERY_MS)
        }
    }
