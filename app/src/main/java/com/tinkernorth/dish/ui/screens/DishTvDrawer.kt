// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.ui.kit.DishIcon
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishToastHost
import com.tinkernorth.dish.ui.kit.LocalDishWindowMetrics
import com.tinkernorth.dish.ui.kit.LocalTvOpenDrawer
import com.tinkernorth.dish.ui.kit.TV_HALO_GUTTER
import com.tinkernorth.dish.ui.kit.TV_SAFE_HORIZONTAL
import com.tinkernorth.dish.ui.kit.TV_SAFE_VERTICAL
import com.tinkernorth.dish.ui.kit.currentDishWindowMetrics
import com.tinkernorth.dish.ui.kit.dishTvFocusVisual
import com.tinkernorth.dish.ui.kit.dishWindowMetricsFor
import com.tinkernorth.dish.ui.kit.requestFocusQuietly
import com.tinkernorth.dish.ui.kit.requestFocusWithRetry
import com.tinkernorth.dish.ui.theme.DishColorRipple
import com.tinkernorth.dish.ui.theme.DishShape
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** The four TV places in fixed order (`D-97` amending `D-92`): Home, Controllers, Connections, Settings. */
internal val TV_NAV_PLACES: List<DishPlace> =
    listOf(
        DishPlace.HOME,
        DishPlace.CONTROLLERS,
        DishPlace.CONNECTIONS,
        DishPlace.SETTINGS,
    )

/** Total leading offset reserved by the collapsed TV drawer (`48 + 56 + 36 = 140 dp`). */
internal val TV_DRAWER_CONTENT_START: Dp = 140.dp

/** Content container start offset reserving [TV_HALO_GUTTER] (`16 dp`) inside the list for unclipped halos (`124 dp`). */
internal val TV_DRAWER_CONTAINER_START: Dp = TV_DRAWER_CONTENT_START - TV_HALO_GUTTER

internal val LocalTvShellDetailOpen = compositionLocalOf { false }
internal val LocalTvShellHasOpenModal = compositionLocalOf<() -> Boolean> { { false } }
internal val LocalTvShellModalOpenFlow = compositionLocalOf<Flow<Boolean>> { flowOf(false) }
internal val LocalTvDrawerExpanded = compositionLocalOf { false }
internal val LocalTvDrawerClosedToken = compositionLocalOf { 0 }

internal fun isTvShellDetailOpen(
    place: DishPlace,
    selectedConnectionId: String?,
): Boolean = place == DishPlace.CONNECTIONS && selectedConnectionId != null

internal fun isTvShellDetailOpen(chrome: ShellNavigationState): Boolean =
    chrome.selectedLibraryConnectionId != null ||
        (chrome.place == DishPlace.CONNECTIONS && chrome.selectedConnectionId != null) ||
        (
            chrome.place == DishPlace.CONTROLLERS &&
                (
                    chrome.selectedSlotId != null ||
                        chrome.editingBindingSlotId != null ||
                        chrome.showingRemapForSlotId != null
                )
        )

internal enum class TvDrawerBackAction {
    OPEN_DRAWER,
    CLOSE_DRAWER,
    PASS_THROUGH,
}

internal fun tvDrawerBackActionFor(
    drawerExpanded: Boolean,
    hasOpenDetail: Boolean,
    hasOpenModal: Boolean,
): TvDrawerBackAction =
    when {
        drawerExpanded && hasOpenDetail -> TvDrawerBackAction.CLOSE_DRAWER
        !drawerExpanded && !hasOpenDetail && !hasOpenModal -> TvDrawerBackAction.OPEN_DRAWER
        else -> TvDrawerBackAction.PASS_THROUGH
    }

/**
 * TV 3-place modal navigation drawer built directly on Compose Foundation primitives (D-92):
 * - Collapsed: `56 dp` icon-only column (`48 dp` from left, `75 dp` from top, `12 dp` gap).
 * - Expanded: `256 dp` labelled rows over `surface` + full-screen `scrim`; the page underneath
 *   never shifts (`140 dp` start offset, leaving `772 dp` on a `960 × 540 dp` TV canvas).
 * - Focus: exterior `2 dp` `primary` ring `2 dp` outside, NEVER scales; the active place keeps
 *   its `primaryFill` / `onPrimaryFill` pill while focused.
 * - D-pad / Back:
 *   - `DPAD_LEFT` from the leading edge of content opens the drawer on the active place.
 *   - `Back` from top-level content (when no detail/modal is open) opens the drawer; `Back` while
 *     the drawer is open falls through so Android leaves Dish cleanly.
 *   - `DPAD_RIGHT` or selecting a row closes the drawer and returns focus to content.
 */
@Composable
internal fun DishTvDrawerShell(
    selectedPlace: DishPlace,
    snackbarHostState: SnackbarHostState,
    hasOpenModal: () -> Boolean,
    hasOpenDetail: Boolean,
    onSelectPlace: (DishPlace) -> Unit,
    content: @Composable () -> Unit,
) {
    val activePlace = if (selectedPlace in TV_NAV_PLACES) selectedPlace else DishPlace.HOME
    var drawerExpanded by remember { mutableStateOf(false) }
    var drawerClosedToken by remember { mutableIntStateOf(0) }
    val drawerRequesters = remember { TvDrawerFocusRequesters(TV_NAV_PLACES.associateWith { FocusRequester() }) }
    val focusManager = LocalFocusManager.current
    val textInputFocus = LocalDishTextInputFocusState.current
    val modalOpenFlow = LocalTvShellModalOpenFlow.current
    val modalOpen by modalOpenFlow.collectAsStateWithLifecycle(initialValue = hasOpenModal())

    TvDrawerFocusEffects(
        activePlace = activePlace,
        drawerExpanded = drawerExpanded,
        modalOpen = modalOpen,
        drawerRequesters = drawerRequesters,
        onContentFocusNeeded = { drawerClosedToken += 1 },
    )

    val openDrawer = remember { { drawerExpanded = true } }
    val closeDrawerToContent = remember { { drawerExpanded = false } }

    // Back from top-level content opens the drawer; Back over PC Detail while the drawer is open
    // closes only the drawer without popping PC Detail underneath; Back in the drawer at top-level
    // falls through so Android exits Dish cleanly.
    val backAction = tvDrawerBackActionFor(drawerExpanded, hasOpenDetail, modalOpen)
    BackHandler(enabled = backAction != TvDrawerBackAction.PASS_THROUGH) {
        drawerExpanded = backAction == TvDrawerBackAction.OPEN_DRAWER
    }

    val contentKeyHandler =
        remember(drawerExpanded, focusManager, textInputFocus, openDrawer) {
            TvContentLeftEdgeHandler(
                isDrawerExpanded = { drawerExpanded },
                isTextFieldFocused = { textInputFocus?.isFocused == true },
                focusManager = focusManager,
                onOpenDrawer = openDrawer,
            )
        }

    val selectPlaceAndClose =
        remember(onSelectPlace, closeDrawerToContent) {
            { place: DishPlace ->
                onSelectPlace(place)
                closeDrawerToContent()
            }
        }

    TvDrawerShellLayout(
        visualState = TvDrawerVisualState(activePlace, drawerExpanded, drawerClosedToken),
        drawerRequesters = drawerRequesters,
        contentKeyHandler = contentKeyHandler,
        snackbarHostState = snackbarHostState,
        onOpenDrawer = openDrawer,
        onCloseDrawerToContent = closeDrawerToContent,
        onSelectPlace = selectPlaceAndClose,
        content = content,
    )
}

@Composable
private fun TvDrawerFocusEffects(
    activePlace: DishPlace,
    drawerExpanded: Boolean,
    modalOpen: Boolean,
    drawerRequesters: TvDrawerFocusRequesters,
    onContentFocusNeeded: () -> Unit,
) {
    var wasDrawerExpanded by remember { mutableStateOf(false) }
    var wasModalOpen by remember { mutableStateOf(false) }

    LaunchedEffect(drawerExpanded, activePlace) {
        if (drawerExpanded) {
            wasDrawerExpanded = true
            drawerRequesters.of(activePlace).requestFocusWithRetry()
        } else if (wasDrawerExpanded) {
            wasDrawerExpanded = false
            onContentFocusNeeded()
        }
    }

    LaunchedEffect(modalOpen, drawerExpanded) {
        if (modalOpen) {
            wasModalOpen = true
        } else if (wasModalOpen) {
            wasModalOpen = false
            if (!drawerExpanded) {
                onContentFocusNeeded()
            }
        }
    }
}

@Immutable
private data class TvDrawerVisualState(
    val activePlace: DishPlace,
    val drawerExpanded: Boolean,
    val drawerClosedToken: Int,
)

@Composable
private fun TvDrawerShellLayout(
    visualState: TvDrawerVisualState,
    drawerRequesters: TvDrawerFocusRequesters,
    contentKeyHandler: TvContentLeftEdgeHandler,
    snackbarHostState: SnackbarHostState,
    onOpenDrawer: () -> Unit,
    onCloseDrawerToContent: () -> Unit,
    onSelectPlace: (DishPlace) -> Unit,
    content: @Composable () -> Unit,
) {
    val backdropState = remember { TvAmbientBackdropState() }
    val baseMetrics = currentDishWindowMetrics()
    val tvContentMetrics =
        remember(baseMetrics) {
            dishWindowMetricsFor(
                width = (baseMetrics.width - TV_DRAWER_CONTENT_START).coerceAtLeast(320.dp),
                height = baseMetrics.height,
            )
        }
    Box(modifier = Modifier.fillMaxSize()) {
        TvShellAmbientBackdropLayer(target = backdropState.target)
        CompositionLocalProvider(
            LocalContentColor provides DishTheme.colors.onSurface,
            LocalTvDrawerExpanded provides visualState.drawerExpanded,
            LocalTvDrawerClosedToken provides visualState.drawerClosedToken,
            LocalTvOpenDrawer provides contentKeyHandler::openFromLeft,
            LocalTvAmbientBackdropState provides backdropState,
            LocalDishWindowMetrics provides tvContentMetrics,
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(start = TV_DRAWER_CONTAINER_START)
                        .onKeyEvent(contentKeyHandler::handle),
            ) {
                content()
            }
        }
        if (visualState.drawerExpanded) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .focusProperties { canFocus = false }
                        .background(DishTheme.colors.scrim)
                        .clickable(interactionSource = null, indication = null, onClick = onCloseDrawerToContent),
            )
        }
        TvDrawerColumn(
            activePlace = visualState.activePlace,
            expanded = visualState.drawerExpanded,
            requesters = drawerRequesters,
            onExpand = onOpenDrawer,
            onCloseToContent = onCloseDrawerToContent,
            onSelectPlace = onSelectPlace,
        )
        DishToastHost(
            hostState = snackbarHostState,
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = TV_SAFE_HORIZONTAL, vertical = TV_SAFE_VERTICAL),
        )
    }
}

@Composable
private fun TvDrawerColumn(
    activePlace: DishPlace,
    expanded: Boolean,
    requesters: TvDrawerFocusRequesters,
    onExpand: () -> Unit,
    onCloseToContent: () -> Unit,
    onSelectPlace: (DishPlace) -> Unit,
) {
    val surfaceModifier = if (expanded) Modifier.background(DishTheme.colors.surface) else Modifier
    val endPadding = if (expanded) TV_DRAWER_OPEN_END_PADDING else 0.dp
    Column(
        verticalArrangement = Arrangement.spacedBy(TV_DRAWER_ROW_GAP),
        modifier =
            Modifier
                .fillMaxHeight()
                .then(surfaceModifier)
                .padding(
                    start = TV_SAFE_HORIZONTAL,
                    top = TV_DRAWER_TOP_OFFSET,
                    end = endPadding,
                    bottom = TV_SAFE_VERTICAL,
                ).selectableGroup(),
    ) {
        TV_NAV_PLACES.forEachIndexed { index, place ->
            val keyHandler =
                remember(index, expanded, requesters, onCloseToContent) {
                    TvDrawerRowKeyHandler(
                        index = index,
                        expanded = expanded,
                        requesters = requesters,
                        onCloseToContent = onCloseToContent,
                    )
                }
            TvDrawerPlaceItem(
                place = place,
                selected = place == activePlace,
                expanded = expanded,
                focusRequester = requesters.of(place),
                onExpand = onExpand,
                onKeyEvent = keyHandler::handle,
                onClick = { onSelectPlace(place) },
            )
        }
    }
}

@Composable
private fun TvDrawerPlaceItem(
    place: DishPlace,
    selected: Boolean,
    expanded: Boolean,
    focusRequester: FocusRequester,
    onExpand: () -> Unit,
    onKeyEvent: (KeyEvent) -> Boolean,
    onClick: () -> Unit,
) {
    val colors = DishTheme.colors
    val label = stringResource(id = place.labelRes)
    val interactionSource = remember { MutableInteractionSource() }
    val fillColor = if (selected) colors.primaryFill else Color.Transparent
    val iconTint = if (selected) colors.onPrimaryFill else colors.muted
    val textColor = if (selected) colors.onPrimaryFill else colors.onSurface
    val ripple = remember(textColor) { DishColorRipple(color = textColor) }
    val rowWidth = if (expanded) TV_DRAWER_OPEN_ROW_WIDTH else TV_DRAWER_CLOSED_ROW_WIDTH

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(TV_DRAWER_ICON_LABEL_GAP),
        modifier =
            Modifier
                .width(rowWidth)
                .size(width = rowWidth, height = TV_DRAWER_ROW_HEIGHT)
                .focusProperties { canFocus = expanded }
                .focusRequester(focusRequester)
                .onFocusChanged { handleDrawerItemFocus(it, expanded, onExpand) }
                .onPreviewKeyEvent(onKeyEvent)
                .dishTvFocusVisual(
                    interactionSource = interactionSource,
                    cornerRadius = TV_DRAWER_PILL_RADIUS,
                    scaleOnFocus = false,
                ).clip(DishShape.pill)
                .background(fillColor)
                .selectable(
                    selected = selected,
                    interactionSource = interactionSource,
                    indication = ripple,
                    role = Role.Tab,
                    onClick = onClick,
                ).semantics {
                    contentDescription = label
                }.padding(horizontal = TV_DRAWER_ROW_PADDING_H),
    ) {
        DishIcon(
            iconRes = place.iconRes,
            tint = iconTint,
            size = TV_DRAWER_ICON_SIZE,
        )
        if (expanded) {
            DishText(
                text = label,
                style = DishType.heading,
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun handleDrawerItemFocus(
    focusState: FocusState,
    expanded: Boolean,
    onExpand: () -> Unit,
) {
    if (focusState.isFocused && !expanded) {
        onExpand()
    }
}

internal fun shouldOpenTvDrawerOnLeft(
    drawerExpanded: Boolean,
    textFieldFocused: Boolean,
): Boolean = !drawerExpanded && !textFieldFocused

@Stable
private class TvContentLeftEdgeHandler(
    private val isDrawerExpanded: () -> Boolean,
    private val isTextFieldFocused: () -> Boolean,
    private val focusManager: FocusManager,
    private val onOpenDrawer: () -> Unit,
) {
    fun openFromLeft() {
        if (shouldOpenTvDrawerOnLeft(isDrawerExpanded(), isTextFieldFocused())) {
            onOpenDrawer()
        }
    }

    fun handle(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown || event.key != Key.DirectionLeft) return false
        if (!shouldOpenTvDrawerOnLeft(isDrawerExpanded(), isTextFieldFocused())) return false
        val moved = focusManager.moveFocus(FocusDirection.Left)
        if (!moved) {
            onOpenDrawer()
            return true
        }
        return true
    }
}

@Immutable
private class TvDrawerFocusRequesters(
    private val byPlace: Map<DishPlace, FocusRequester>,
) {
    fun of(place: DishPlace): FocusRequester = byPlace.getValue(place)
}

private class TvDrawerRowKeyHandler(
    private val index: Int,
    private val expanded: Boolean,
    private val requesters: TvDrawerFocusRequesters,
    private val onCloseToContent: () -> Unit,
) {
    fun handle(event: KeyEvent): Boolean {
        if (!expanded || event.type != KeyEventType.KeyDown) return false
        return when (event.key) {
            Key.DirectionRight -> {
                onCloseToContent()
                true
            }
            Key.DirectionUp -> {
                val prev = (index - 1).coerceAtLeast(0)
                requesters.of(TV_NAV_PLACES[prev]).requestFocusQuietly()
                true
            }
            Key.DirectionDown -> {
                val next = (index + 1).coerceAtMost(TV_NAV_PLACES.lastIndex)
                requesters.of(TV_NAV_PLACES[next]).requestFocusQuietly()
                true
            }
            Key.DirectionLeft -> true
            else -> false
        }
    }
}

private val TV_DRAWER_TOP_OFFSET = 75.dp
private val TV_DRAWER_CLOSED_ROW_WIDTH = 56.dp
private val TV_DRAWER_OPEN_ROW_WIDTH = 256.dp
private val TV_DRAWER_ROW_HEIGHT = 48.dp
private val TV_DRAWER_PILL_RADIUS = 24.dp
private val TV_DRAWER_ROW_GAP = 12.dp
private val TV_DRAWER_ROW_PADDING_H = 16.dp
private val TV_DRAWER_ICON_LABEL_GAP = 12.dp
private val TV_DRAWER_ICON_SIZE = 24.dp
private val TV_DRAWER_OPEN_END_PADDING = 24.dp
