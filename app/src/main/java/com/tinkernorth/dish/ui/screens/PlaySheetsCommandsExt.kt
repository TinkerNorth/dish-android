// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.composer.dismissMultiStreamJoin
import com.tinkernorth.dish.composer.dismissTvTakeover
import com.tinkernorth.dish.composer.joinCreateVirtualScreen
import com.tinkernorth.dish.composer.joinTakeOver
import com.tinkernorth.dish.composer.joinWatchTogether
import com.tinkernorth.dish.composer.removeViewerStream
import com.tinkernorth.dish.composer.setRosterPanicMute
import com.tinkernorth.dish.composer.setStreamInputPolicy
import com.tinkernorth.dish.composer.sleepPc
import com.tinkernorth.dish.core.model.InputControlMode

fun PlaySheetsViewModel.setStreamInputPolicy(
    connectionId: String,
    streamId: Long,
    mode: InputControlMode,
) = launch.setStreamInputPolicy(connectionId, streamId, mode)

fun PlaySheetsViewModel.removeViewerStream(
    connectionId: String,
    streamId: Long,
) = launch.removeViewerStream(connectionId, streamId)

fun PlaySheetsViewModel.setRosterPanicMute(
    connectionId: String,
    muted: Boolean,
) = launch.setRosterPanicMute(connectionId, muted)

fun PlaySheetsViewModel.sleepPc(connectionId: String) = launch.sleepPc(connectionId)

fun PlaySheetsViewModel.joinWatchTogether() = launch.joinWatchTogether()

fun PlaySheetsViewModel.joinCreateVirtualScreen(
    width: Int,
    height: Int,
    refreshHz: Int,
    hdr10: Boolean,
) = launch.joinCreateVirtualScreen(width, height, refreshHz, hdr10)

fun PlaySheetsViewModel.joinTakeOver() = launch.joinTakeOver()

fun PlaySheetsViewModel.dismissMultiStreamJoin() = launch.dismissMultiStreamJoin()

fun PlaySheetsViewModel.confirmTvTakeover() = launch.confirmTvTakeover()

fun PlaySheetsViewModel.dismissTvTakeover() = launch.dismissTvTakeover()
