// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListPrefetchStrategy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import com.tinkernorth.dish.R
import com.tinkernorth.dish.ui.common.Posture
import com.tinkernorth.dish.ui.kit.DishHingeBounds
import com.tinkernorth.dish.ui.kit.DishText
import com.tinkernorth.dish.ui.kit.DishUpdateChipUi
import com.tinkernorth.dish.ui.kit.EmptyDishHingeBounds
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.dishBookHingeBounds
import com.tinkernorth.dish.ui.kit.dishSegmentTick
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Pure Compose 4-place Dish 1.0 shell (`Home`, `Controllers`, `Connections`, `Settings`).
 * Keeps per-tab [LazyListState] across tab switches with `LazyListPrefetchStrategy`, supports
 * N-5 active-tab scroll-to-top with reduced-motion and haptic awareness, handles hardware keyboard
 * shortcuts (`Ctrl+1..4`, `Ctrl+,`, `Ctrl+N`, `Alt+←`, `Esc`), and reads modal-open state lazily
 * inside `onPreviewKeyEvent` so opening sheets or dialogs never recomposes the shell (D-82).
 */
@Composable
internal fun DishMainShell(
    place: DishPlace,
    updateChip: DishUpdateChipUi?,
    hasOpenModal: () -> Boolean = { false },
    scrollToTopEvents: Flow<DishPlace> = emptyFlow(),
    snackbarHostState: SnackbarHostState,
    onIntent: (ShellIntent) -> Unit,
    sessionBarContent: @Composable (compactHeight: Boolean) -> Unit,
    placeContent: @Composable (
        place: DishPlace,
        listStateFor: (DishPlace) -> LazyListState,
        compactUpdateSlot: (@Composable () -> Unit)?,
    ) -> Unit,
) {
    val homeListState = rememberTabLazyListState()
    val controllersListState = rememberTabLazyListState()
    val connectionsListState = rememberTabLazyListState()
    val settingsListState = rememberTabLazyListState()
    val listStates =
        remember(homeListState, controllersListState, connectionsListState, settingsListState) {
            ShellListStates(homeListState, controllersListState, connectionsListState, settingsListState)
        }
    val listStateFor = remember(listStates) { listStates::forPlace }
    val reduceMotion = LocalDishReduceMotion.current
    val haptics = LocalHapticFeedback.current

    LaunchedEffect(scrollToTopEvents, listStates, reduceMotion, haptics) {
        scrollToTopEvents.collect { targetPlace ->
            scrollPlaceListToTop(
                listState = listStates.forPlace(targetPlace),
                reduceMotion = reduceMotion,
                onScrolled = haptics::dishSegmentTick,
            )
        }
    }

    DishMainShellChromeBox(
        place = place,
        updateChip = updateChip,
        hasOpenModal = hasOpenModal,
        listStateFor = listStateFor,
        snackbarHostState = snackbarHostState,
        onIntent = onIntent,
        sessionBarContent = sessionBarContent,
        placeContent = placeContent,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun rememberTabLazyListState(): LazyListState {
    val prefetchStrategy = remember { LazyListPrefetchStrategy(nestedPrefetchItemCount = TAB_NESTED_PREFETCH_COUNT) }
    return rememberLazyListState(prefetchStrategy = prefetchStrategy)
}

@Composable
private fun DishMainShellChromeBox(
    place: DishPlace,
    updateChip: DishUpdateChipUi?,
    hasOpenModal: () -> Boolean,
    listStateFor: (DishPlace) -> LazyListState,
    snackbarHostState: SnackbarHostState,
    onIntent: (ShellIntent) -> Unit,
    sessionBarContent: @Composable (compactHeight: Boolean) -> Unit,
    placeContent: @Composable (
        place: DishPlace,
        listStateFor: (DishPlace) -> LazyListState,
        compactUpdateSlot: (@Composable () -> Unit)?,
    ) -> Unit,
) {
    val textInputFocusState = remember { DishTextInputFocusState() }
    CompositionLocalProvider(LocalDishTextInputFocusState provides textInputFocusState) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .onPreviewKeyEvent { keyEvent ->
                        handleShellPreviewKeyEvent(
                            event = keyEvent,
                            isTextFieldFocused = textInputFocusState.isFocused,
                            hasOpenModal = hasOpenModal(),
                            onIntent = onIntent,
                        )
                    },
        ) {
            DishAppChrome(
                selectedPlace = place,
                updateChip = updateChip,
                snackbarHostState = snackbarHostState,
                onSelectPlace = { onIntent(ShellIntent.SelectPlace(it)) },
                onOpenUpdate = { onIntent(ShellIntent.OpenUpdateDownload) },
                onDismissUpdate = { onIntent(ShellIntent.DismissUpdateChip) },
                sessionBarContent = sessionBarContent,
            ) { compactUpdateSlot ->
                placeContent(place, listStateFor, compactUpdateSlot)
            }
        }
    }
}

private suspend fun scrollPlaceListToTop(
    listState: LazyListState,
    reduceMotion: Boolean,
    onScrolled: () -> Unit,
) {
    if (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) return
    onScrolled()
    if (reduceMotion) {
        listState.scrollToItem(0)
    } else {
        listState.animateScrollToItem(0)
    }
}

@Composable
internal fun EmptyDetailPane() {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.fillMaxSize().padding(DishSpace.s12),
    ) {
        DishText(
            text = stringResource(id = R.string.detail_select_item_placeholder),
            style = DishType.detail,
            color = DishTheme.colors.muted,
        )
    }
}

internal fun mapHomeIntent(intent: HomeIntent): ShellIntent =
    when (intent) {
        HomeIntent.AddController -> ShellIntent.AddController
        HomeIntent.AddConnection -> ShellIntent.SelectPlace(DishPlace.CONNECTIONS)
        HomeIntent.CustomConnection -> ShellIntent.OpenAddAddressSheet
        HomeIntent.RefreshConnections -> ShellIntent.ScanConnections
        HomeIntent.GrantLocalNetworkPermission -> ShellIntent.RequestLocalNetworkPermission
        HomeIntent.OpenLocalNetworkSettings -> ShellIntent.OpenAppSettings
        HomeIntent.SeeAllControllers -> ShellIntent.SelectPlace(DishPlace.CONTROLLERS)
        HomeIntent.ManageConnections -> ShellIntent.SelectPlace(DishPlace.CONNECTIONS)
        is HomeIntent.OpenController -> ShellIntent.SelectController(intent.slotId)
        is HomeIntent.ControllerPrimary -> ShellIntent.ControllerPrimary(intent.slotId)
        is HomeIntent.ControllerSecondary -> ShellIntent.ControllerSecondary(intent.slotId)
        is HomeIntent.ControllerFix -> ShellIntent.ControllerFix(intent.slotId)
        is HomeIntent.ControllerContextMenu -> ShellIntent.ControllerContextMenu(intent.slotId, intent.actionId)
        is HomeIntent.OpenConnection -> ShellIntent.SelectConnection(intent.connectionId)
        is HomeIntent.ConnectionPrimary -> ShellIntent.ConnectionPrimary(intent.connectionId)
        is HomeIntent.ConnectionSecondary -> ShellIntent.ConnectionSecondary(intent.connectionId)
        is HomeIntent.ConnectionContextMenu -> ShellIntent.PcContextMenu(intent.connectionId, intent.actionId)
    }

internal fun bookHingeBoundsFor(posture: Posture): DishHingeBounds =
    when (posture) {
        is Posture.Book ->
            dishBookHingeBounds(
                isBookPosture = true,
                leftPx = posture.hingeBounds.left.toFloat(),
                topPx = posture.hingeBounds.top.toFloat(),
                rightPx = posture.hingeBounds.right.toFloat(),
                bottomPx = posture.hingeBounds.bottom.toFloat(),
            )
        Posture.Flat, is Posture.Tabletop -> EmptyDishHingeBounds
    }

private const val TAB_NESTED_PREFETCH_COUNT = 3
