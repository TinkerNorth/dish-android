// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.source.system

import android.content.Context
import android.net.Uri
import androidx.annotation.DrawableRes
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.ConnectionSummary
import com.tinkernorth.dish.composer.LinkState
import com.tinkernorth.dish.source.notification.dishDeepLinkIntent
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pure specification for one ranked dynamic launcher shortcut pointing to a remembered PC.
 */
data class DynamicShortcutSpec(
    val shortcutId: String,
    val connectionId: String,
    val label: String,
    val kind: ConnectionKind,
    val rank: Int,
)

/**
 * Deterministic shortcut ID for a connection so dynamic updates and pinned-shortcut disablement
 * on Forget target the exact same launcher shortcut ID.
 */
fun pcShortcutId(connectionId: String): String = "pc:$connectionId"

/**
 * Computes how many dynamic shortcuts fit within Android's launcher budget alongside static ones.
 */
fun availableDynamicShortcutSlots(
    maxPerActivity: Int,
    staticCount: Int = STATIC_SHORTCUT_COUNT,
    budget: Int = MAX_DYNAMIC_SHORTCUTS,
): Int {
    val remaining = (maxPerActivity - staticCount).coerceAtLeast(0)
    return minOf(budget, remaining)
}

/**
 * Pure ranking for dynamic PC shortcuts:
 * 1. Live streaming (`Connected` / `Unstable`) with bound pads
 * 2. Live `Connected` / `Unstable`
 * 3. `Connecting` / `Ready`
 * 4. Remembered `Saved`
 * Excludes transient `Found` and broken `Stale` entries. Ties break deterministically by label
 * then ID. Respects the [maxCount] budget (default 4).
 */
fun buildDynamicShortcuts(
    connections: List<ConnectionSummary>,
    maxCount: Int = MAX_DYNAMIC_SHORTCUTS,
): List<DynamicShortcutSpec> {
    if (maxCount <= 0) return emptyList()
    return connections
        .asSequence()
        .filter(::isEligibleForShortcut)
        .sortedWith(
            compareBy<ConnectionSummary>(::shortcutPriorityTier)
                .thenByDescending { it.boundSlotIds.size }
                .thenBy { it.label.lowercase() }
                .thenBy { it.id },
        ).take(maxCount)
        .mapIndexed { index, summary ->
            DynamicShortcutSpec(
                shortcutId = pcShortcutId(summary.id),
                connectionId = summary.id,
                label = summary.label.ifBlank { summary.id },
                kind = summary.kind,
                rank = index,
            )
        }.toList()
}

/**
 * Computes shortcut IDs that existed in [previousKnownIds] but disappeared from [currentKnownIds]
 * so forgotten connections have their pinned home-screen shortcuts cleanly disabled.
 */
fun forgottenShortcutIds(
    previousKnownIds: Set<String>,
    currentKnownIds: Set<String>,
): List<String> = (previousKnownIds - currentKnownIds).sorted().map(::pcShortcutId)

private fun isEligibleForShortcut(summary: ConnectionSummary): Boolean = summary.live !in NON_SHORTCUT_LINK_STATES

private fun shortcutPriorityTier(summary: ConnectionSummary): Int =
    when (summary.live) {
        LinkState.Connected, LinkState.Unstable -> if (summary.boundSlotIds.isNotEmpty()) 0 else 1
        LinkState.Connecting, LinkState.Ready -> 2
        LinkState.Saved -> 3
        LinkState.Found, LinkState.Stale -> 4
    }

@DrawableRes
private fun shortcutIconFor(kind: ConnectionKind): Int =
    when (kind) {
        ConnectionKind.SATELLITE -> R.drawable.ic_satellite
        ConnectionKind.MOONLIGHT -> R.drawable.ic_pc_monitor
        ConnectionKind.BLUETOOTH -> R.drawable.ic_bluetooth
    }

/**
 * Builds a canonical `dish://connections/{id}` [ShortcutInfoCompat] for dynamic or pinned home-screen shortcuts.
 */
fun buildPcShortcutInfo(
    context: Context,
    connectionId: String,
    label: String,
    kind: ConnectionKind,
    rank: Int = 0,
): ShortcutInfoCompat {
    val intent = dishDeepLinkIntent(context, "dish://connections/${Uri.encode(connectionId)}")
    return ShortcutInfoCompat
        .Builder(context, pcShortcutId(connectionId))
        .setShortLabel(label.take(SHORT_LABEL_MAX_CHARS))
        .setLongLabel(label)
        .setIcon(IconCompat.createWithResource(context, shortcutIconFor(kind)))
        .setRank(rank)
        .setIntent(intent)
        .build()
}

fun reportPcShortcutUsed(
    context: Context,
    connectionId: String,
) {
    ShortcutManagerCompat.reportShortcutUsed(context, pcShortcutId(connectionId))
}

/**
 * Requests Android's system dialog to pin a remembered PC shortcut to the launcher home screen.
 */
fun requestPinPcShortcut(
    context: Context,
    connectionId: String,
    label: String,
    kind: ConnectionKind,
) {
    if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) return
    val info = buildPcShortcutInfo(context = context, connectionId = connectionId, label = label, kind = kind)
    ShortcutManagerCompat.requestPinShortcut(context, info, null)
}

/**
 * Process-scoped publisher of dynamic launcher shortcuts on [Dispatchers.IO].
 * Emits strictly on `distinctUntilChanged()` snapshots and disables pinned shortcuts when a
 * remembered connection is forgotten.
 */
@Singleton
class DishShortcutsController
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val hub: ConnectionCoordinator,
        private val scope: CoroutineScope,
    ) {
        private var knownConnectionIds: Set<String> = emptySet()

        fun start() {
            scope.launch(Dispatchers.IO) {
                hub.connections
                    .map(::snapshotShortcuts)
                    .distinctUntilChanged()
                    .collect(::applySnapshot)
            }
        }

        private fun snapshotShortcuts(connections: List<ConnectionSummary>): ShortcutSnapshot {
            val budget =
                availableDynamicShortcutSlots(
                    maxPerActivity = ShortcutManagerCompat.getMaxShortcutCountPerActivity(context),
                )
            val knownIds =
                connections
                    .asSequence()
                    .filter(::isEligibleForShortcut)
                    .mapTo(linkedSetOf(), ConnectionSummary::id)
            return ShortcutSnapshot(
                dynamic = buildDynamicShortcuts(connections, maxCount = budget),
                knownIds = knownIds,
            )
        }

        private fun applySnapshot(snapshot: ShortcutSnapshot) {
            val removed = forgottenShortcutIds(knownConnectionIds, snapshot.knownIds)
            knownConnectionIds = snapshot.knownIds
            if (removed.isNotEmpty()) {
                ShortcutManagerCompat.disableShortcuts(
                    context,
                    removed,
                    context.getString(R.string.shortcut_disabled_forgotten),
                )
            }
            val infos =
                snapshot.dynamic.map { spec ->
                    buildPcShortcutInfo(
                        context = context,
                        connectionId = spec.connectionId,
                        label = spec.label,
                        kind = spec.kind,
                        rank = spec.rank,
                    )
                }
            ShortcutManagerCompat.setDynamicShortcuts(context, infos)
        }

        private data class ShortcutSnapshot(
            val dynamic: List<DynamicShortcutSpec>,
            val knownIds: Set<String>,
        )
    }

const val STATIC_SHORTCUT_COUNT = 3
const val MAX_DYNAMIC_SHORTCUTS = 4
private const val SHORT_LABEL_MAX_CHARS = 15
private val NON_SHORTCUT_LINK_STATES = setOf(LinkState.Found, LinkState.Stale)
