// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.tween
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Constraints
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.requestFocusWithRetry
import com.tinkernorth.dish.ui.theme.DishMotion

/** Whether the enclosing retained tab in [DishRetainedTabHost] is currently the active place. */
internal val LocalTvTabActive = compositionLocalOf { true }

private val LocalRetainedTabFocusRequesters = compositionLocalOf<RetainedTabFocusRequesters?> { null }

/**
 * Zero-teardown lazy-instantiated tab host for Dish's 4 top-level places:
 * - Instantiates each [DishPlace] on first visit and retains its slot subtree + `LazyColumn`
 *   reuse pool inside [rememberSaveableStateHolder].
 * - Clamps inactive tabs' [LifecycleOwner] to [Lifecycle.State.CREATED], automatically pausing all
 *   `collectAsStateWithLifecycle()` collectors while hidden.
 * - Cross-fades active vs outgoing tabs strictly in `Modifier.graphicsLayer { alpha = ... }` and
 *   skips `measure()` and `place()` completely for settled inactive tabs.
 */
@Composable
internal fun DishRetainedTabHost(
    activePlace: DishPlace,
    modifier: Modifier = Modifier,
    content: @Composable (DishPlace) -> Unit,
) {
    val saveableStateHolder = rememberSaveableStateHolder()
    val reduceMotion = LocalDishReduceMotion.current
    val isTv = LocalIsTelevision.current
    val drawerExpanded = LocalTvDrawerExpanded.current
    val drawerClosedToken = LocalTvDrawerClosedToken.current
    val tabFocusRequesters = remember { RetainedTabFocusRequesters(DishPlace.entries.associateWith { FocusRequester() }) }
    var visited by remember { mutableStateOf(setOf(activePlace)) }
    val effectiveVisited = if (activePlace in visited) visited else visited + activePlace
    SideEffect {
        if (visited != effectiveVisited) visited = effectiveVisited
    }
    if (isTv) {
        LaunchedEffect(activePlace, drawerExpanded, drawerClosedToken) {
            if (!drawerExpanded && activePlace != DishPlace.HOME) {
                tabFocusRequesters.of(activePlace).requestFocusWithRetry()
            }
        }
    }
    val progress = remember { Animatable(1f) }
    val transition = rememberRetainedTabTransition(activePlace = activePlace, reduceMotion = reduceMotion, progress = progress)
    val effectiveOutgoing = transition.effectiveOutgoing
    val measurePolicy = remember(activePlace, effectiveOutgoing) { RetainedTabMeasurePolicy(activePlace, effectiveOutgoing) }
    CompositionLocalProvider(LocalRetainedTabFocusRequesters provides tabFocusRequesters) {
        Layout(
            content = {
                for (tab in DishPlace.entries) {
                    if (tab in effectiveVisited) {
                        key(tab) {
                            RetainedTabSlot(
                                tab = tab,
                                isActive = tab == activePlace,
                                activePlace = activePlace,
                                outgoingPlace = effectiveOutgoing,
                                pendingStart = transition.pendingStart,
                                progressProvider = progress::value,
                            ) {
                                saveableStateHolder.SaveableStateProvider(key = tab) { content(tab) }
                            }
                        }
                    }
                }
            },
            measurePolicy = measurePolicy,
            modifier = modifier.fillMaxSize(),
        )
    }
}

@Composable
private fun rememberRetainedTabTransition(
    activePlace: DishPlace,
    reduceMotion: Boolean,
    progress: Animatable<Float, AnimationVector1D>,
): RetainedTabTransitionView {
    var settledPlace by remember { mutableStateOf(activePlace) }
    var outgoingPlace by remember { mutableStateOf<DishPlace?>(null) }
    LaunchedEffect(activePlace, reduceMotion) {
        if (settledPlace == activePlace) {
            outgoingPlace = null
            progress.snapTo(1f)
        } else {
            val previous = settledPlace
            if (reduceMotion) {
                outgoingPlace = null
                settledPlace = activePlace
                progress.snapTo(1f)
            } else {
                outgoingPlace = previous
                progress.snapTo(0f)
                settledPlace = activePlace
                progress.animateTo(1f, CrossfadeSpec)
                outgoingPlace = null
            }
        }
    }
    return resolveRetainedTabTransition(
        activePlace = activePlace,
        settledPlace = settledPlace,
        outgoingPlace = outgoingPlace,
        reduceMotion = reduceMotion,
    )
}

@Immutable
internal data class RetainedTabTransitionView(
    val effectiveOutgoing: DishPlace?,
    val pendingStart: Boolean,
)

internal fun resolveRetainedTabTransition(
    activePlace: DishPlace,
    settledPlace: DishPlace,
    outgoingPlace: DishPlace?,
    reduceMotion: Boolean,
): RetainedTabTransitionView {
    if (reduceMotion) return RetainedTabTransitionView(effectiveOutgoing = null, pendingStart = false)
    return if (activePlace != settledPlace) {
        RetainedTabTransitionView(effectiveOutgoing = settledPlace, pendingStart = true)
    } else {
        RetainedTabTransitionView(effectiveOutgoing = outgoingPlace, pendingStart = false)
    }
}

@Immutable
private class RetainedTabFocusRequesters(
    private val byPlace: Map<DishPlace, FocusRequester>,
) {
    fun of(place: DishPlace): FocusRequester = byPlace.getValue(place)
}

@Composable
private fun RetainedTabSlot(
    tab: DishPlace,
    isActive: Boolean,
    activePlace: DishPlace,
    outgoingPlace: DishPlace?,
    pendingStart: Boolean,
    progressProvider: () -> Float,
    content: @Composable () -> Unit,
) {
    val parentLifecycle = LocalLifecycleOwner.current.lifecycle
    val tabOwner = remember(tab, parentLifecycle) { TabLifecycleOwner() }
    val tabFocusRequester = LocalRetainedTabFocusRequesters.current?.of(tab) ?: remember { FocusRequester() }

    DisposableEffect(parentLifecycle, tabOwner) {
        val bridge = TabLifecycleBridge(tabOwner)
        tabOwner.setActive(active = isActive, parentState = parentLifecycle.currentState)
        parentLifecycle.addObserver(bridge)
        onDispose {
            parentLifecycle.removeObserver(bridge)
            tabOwner.destroy()
        }
    }

    SideEffect {
        tabOwner.setActive(active = isActive, parentState = parentLifecycle.currentState)
    }

    Box(
        modifier =
            Modifier
                .layoutId(tab)
                .fillMaxSize()
                .graphicsLayer {
                    val effectiveProgress = if (pendingStart) 0f else progressProvider()
                    alpha = tabAlphaFor(tab, activePlace, outgoingPlace, effectiveProgress)
                }.focusProperties {
                    if (!isActive) {
                        canFocus = false
                        onEnter = { cancelFocusChange() }
                    }
                }.focusGroup(),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .focusRequester(tabFocusRequester)
                    .focusRestorer()
                    .focusGroup(),
        ) {
            CompositionLocalProvider(
                LocalLifecycleOwner provides tabOwner,
                LocalTvTabActive provides isActive,
                content = content,
            )
        }
    }
}

internal fun tabAlphaFor(
    tab: DishPlace,
    activePlace: DishPlace,
    outgoingPlace: DishPlace?,
    progress: Float,
): Float =
    when (tab) {
        activePlace -> if (outgoingPlace != null) progress else 1f
        outgoingPlace -> 1f - progress
        else -> 0f
    }

internal fun nextTabLifecycleState(
    current: Lifecycle.State,
    active: Boolean,
    parentState: Lifecycle.State,
): Lifecycle.State? {
    if (current == Lifecycle.State.DESTROYED) return null
    val target =
        if (active || !parentState.isAtLeast(Lifecycle.State.CREATED)) {
            parentState
        } else {
            Lifecycle.State.CREATED
        }
    val illegalInitToDestroy = target == Lifecycle.State.DESTROYED && !current.isAtLeast(Lifecycle.State.CREATED)
    return if (illegalInitToDestroy || current == target) null else target
}

private class TabLifecycleOwner : LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    private var active: Boolean = false

    override val lifecycle: Lifecycle get() = registry

    fun setActive(
        active: Boolean,
        parentState: Lifecycle.State,
    ) {
        this.active = active
        sync(parentState)
    }

    fun sync(parentState: Lifecycle.State) {
        val next = nextTabLifecycleState(current = registry.currentState, active = active, parentState = parentState)
        if (next != null) {
            registry.currentState = next
        }
    }

    fun destroy() {
        if (registry.currentState != Lifecycle.State.DESTROYED && registry.currentState.isAtLeast(Lifecycle.State.CREATED)) {
            registry.currentState = Lifecycle.State.DESTROYED
        }
    }
}

private class TabLifecycleBridge(
    private val owner: TabLifecycleOwner,
) : LifecycleEventObserver {
    override fun onStateChanged(
        source: LifecycleOwner,
        event: Lifecycle.Event,
    ) {
        owner.sync(source.lifecycle.currentState)
    }
}

private class RetainedTabMeasurePolicy(
    private val activePlace: DishPlace,
    private val outgoingPlace: DishPlace?,
) : MeasurePolicy {
    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult {
        val childConstraints = Constraints.fixed(constraints.maxWidth, constraints.maxHeight)
        val outgoing = outgoingPlace?.let { out -> measurables.firstOrNull { it.layoutId == out }?.measure(childConstraints) }
        val active = measurables.firstOrNull { it.layoutId == activePlace }?.measure(childConstraints)
        return layout(constraints.maxWidth, constraints.maxHeight) {
            outgoing?.placeRelative(0, 0)
            active?.placeRelative(0, 0)
        }
    }
}

private val CrossfadeSpec = tween<Float>(durationMillis = DishMotion.FAST_MILLIS, easing = DishMotion.standard)
