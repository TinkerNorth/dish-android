// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.screen

import com.tinkernorth.dish.core.model.HostScreenPipeline
import com.tinkernorth.dish.core.model.RememberedScreenApps
import com.tinkernorth.dish.core.model.ScreenApp
import com.tinkernorth.dish.core.model.ScreenTelemetrySnapshot
import com.tinkernorth.dish.core.model.StreamFramePacing
import com.tinkernorth.dish.core.model.ViewerStatus
import com.tinkernorth.dish.core.model.toRememberedScreenApp

private const val MAX_REMEMBERED_LIBRARY_APPS = 500

fun ScreenController.viewerStatus(id: String): ViewerStatus? = registry.sessionOf(id)?.status()

fun ScreenController.readCursorInto(
    id: String,
    into: HardwareCursorState,
    rgbaScratch: ByteArray? = null,
): Boolean = registry.sessionOf(id)?.readCursorInto(into, rgbaScratch) == true

fun ScreenController.readCursor(
    id: String,
    rgbaScratch: ByteArray? = null,
): HardwareCursorState? = registry.sessionOf(id)?.readCursor(rgbaScratch)

fun ScreenController.telemetrySnapshot(
    id: String,
    pipeline: HostScreenPipeline? = null,
): ScreenTelemetrySnapshot? {
    val status = viewerStatus(id)
    val stream = screens.screenOf(id)?.state?.stream
    if (status == null && stream == null) return null
    return screenTelemetrySnapshotOf(status, stream, pipeline)
}

fun ScreenController.setLocalPicturePacing(
    id: String,
    pacing: StreamFramePacing,
) {
    registry.sessionOf(id)?.setLocalPicturePacing(pacing)
}

fun ScreenController.setUserLocalSoundMuted(
    id: String,
    muted: Boolean,
) {
    registry.sessionOf(id)?.setUserLocalSoundMuted(muted)
}

fun ScreenController.isUserLocalSoundMuted(id: String): Boolean = registry.sessionOf(id)?.isUserLocalSoundMuted() == true

fun ScreenController.rememberLibraryApps(
    id: String,
    apps: List<ScreenApp>,
) {
    val repo = memoryAppsRepository ?: return
    if (apps.isEmpty()) return
    val capped = apps.filterNot { it.hidden }.take(MAX_REMEMBERED_LIBRARY_APPS).map { it.toRememberedScreenApp() }
    repo.put(RememberedScreenApps(id = id, apps = capped))
}
