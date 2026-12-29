// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.composer

import com.tinkernorth.dish.core.model.InputControlMode
import kotlinx.coroutines.launch

fun PlayLaunchCoordinator.dismissTvTakeover() = multiStream.dismissTakeover()

fun PlayLaunchCoordinator.joinWatchTogether() = multiStream.joinWatchTogether()

fun PlayLaunchCoordinator.joinCreateVirtualScreen(
    width: Int,
    height: Int,
    refreshHz: Int,
    hdr10: Boolean,
) = multiStream.joinCreateVirtualScreen(width, height, refreshHz, hdr10)

fun PlayLaunchCoordinator.joinTakeOver() = multiStream.joinTakeOver()

fun PlayLaunchCoordinator.dismissMultiStreamJoin() = multiStream.dismissJoin()

fun PlayLaunchCoordinator.refreshRoster(connectionId: String) {
    coordinatorScope.launch { screenControlPort.refreshRoster(connectionId) }
}

fun PlayLaunchCoordinator.setStreamInputPolicy(
    connectionId: String,
    streamId: Long,
    mode: InputControlMode,
) {
    coordinatorScope.launch { screenControlPort.setStreamInputPolicy(connectionId, streamId, mode) }
}

fun PlayLaunchCoordinator.removeViewerStream(
    connectionId: String,
    streamId: Long,
) {
    coordinatorScope.launch { screenControlPort.removeViewerStream(connectionId, streamId) }
}

fun PlayLaunchCoordinator.setRosterPanicMute(
    connectionId: String,
    muted: Boolean,
) {
    coordinatorScope.launch { screenControlPort.setRosterPanicMute(connectionId, muted) }
}

fun PlayLaunchCoordinator.sleepPc(connectionId: String) {
    coordinatorScope.launch { screenControlPort.putHostToSleep(connectionId) }
}
