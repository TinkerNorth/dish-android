// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onKeyEvent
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
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.dishBookHingeBounds
import com.tinkernorth.dish.ui.kit.dishSegmentTick
import com.tinkernorth.dish.ui.theme.DishSpace
import com.tinkernorth.dish.ui.theme.DishTheme
import com.tinkernorth.dish.ui.theme.DishType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Pure Compose 4-place Dish 1.0 shell (`Home`, `Controllers`, `Connections`, `Settings`).
 * Keeps per-tab [LazyListState] across tab switches (prefetching via Compose's default
 * `LazyLayoutCacheWindow` on each tab's `LazyColumn`), supports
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

@Composable
private fun rememberTabLazyListState(): LazyListState = rememberLazyListState()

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
    val isTv = LocalIsTelevision.current
    // NAV-AND-10: Home-first Back on Phone/Tablet — pressing Back at a non-Home tab root returns
    // to Home instead of exiting Dish. Registered before placeContent so detail/modal BackHandlers
    // take higher LIFO priority automatically.
    BackHandler(enabled = !isTv && place != DishPlace.HOME && !hasOpenModal()) {
        onIntent(ShellIntent.NavigateBack)
    }
    CompositionLocalProvider(
        LocalDishTextInputFocusState provides textInputFocusState,
        LocalTvShellHasOpenModal provides hasOpenModal,
    ) {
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
                            includeEscape = false,
                        )
                    }.onKeyEvent { keyEvent ->
                        handleShellBottomUpEscapeKey(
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
internal fun EmptyDetailPane(
    backEnabled: Boolean = false,
    onBack: () -> Unit = {},
) {
    BackHandler(enabled = backEnabled, onBack = onBack)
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
        HomeIntent.AddBinding -> ShellIntent.AddController
        HomeIntent.OpenConnections -> ShellIntent.SelectPlace(DishPlace.CONNECTIONS)
        HomeIntent.GrantLocalNetwork -> ShellIntent.RequestLocalNetworkPermission
        HomeIntent.OpenLocalNetworkSettings -> ShellIntent.OpenAppSettings
        HomeIntent.RefreshConnections -> ShellIntent.ScanConnections
        is HomeIntent.OpenBinding -> ShellIntent.OpenEditBinding(intent.slotId)
        is HomeIntent.BindingContextMenu -> ShellIntent.BindingContextMenu(intent.slotId, intent.actionId)
        is HomeIntent.OpenPlayDetail -> ShellIntent.SelectConnection(intent.connectionId, scrollToScreenAndSound = true)
        is HomeIntent.PlayTile -> ShellIntent.PlayTile(intent.connectionId, intent.appId)
        is HomeIntent.PlaySoundToggle -> ShellIntent.PlaySoundToggle(intent.connectionId, intent.currentlyOn)
        is HomeIntent.PlayStop -> ShellIntent.PlayStop(intent.connectionId)
        is HomeIntent.PlayFix -> ShellIntent.PlayFix(intent.connectionId)
        is HomeIntent.PlayContextMenu -> ShellIntent.PlayContextMenu(intent.connectionId, intent.actionId)
        is HomeIntent.OpenPlayDestination -> ShellIntent.OpenPlayDestination(intent.connectionId)
        is HomeIntent.PlayLiveAction -> ShellIntent.PlayLiveAction(intent.connectionId, intent.actionId)
        is HomeIntent.FocusPlayLane -> ShellIntent.RefreshPlayHost(intent.connectionId)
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
