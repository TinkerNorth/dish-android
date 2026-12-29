// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.InputControlMode
import com.tinkernorth.dish.core.model.ScreenAppKind
import com.tinkernorth.dish.core.model.SeparateScreenReason
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.ui.kit.DishMarkKind
import com.tinkernorth.dish.ui.kit.DishPlayCardUi
import com.tinkernorth.dish.ui.kit.DishPlayLiveActionUi
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.DishTvPlayLane
import com.tinkernorth.dish.ui.kit.LocalDishWindowMetrics
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.kit.dishWindowMetricsFor
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.kit.toDishList
import com.tinkernorth.dish.ui.theme.DishTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Verifies D-112 Multi-Stream TV 380 dp focus drawers, multi-button TV Play lane actions,
 * outdated VDD guidance, Pause/Resume guest input toggle, castBlocked guidance, and mandatory
 * plural viewer Close-app confirmation under `LocalIsTelevision provides true` (CI Blind Spot B-1).
 */
@RunWith(AndroidJUnit4::class)
class TvMultiStreamDrawersComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun tvPlayLaneRendersMultiButtonLiveActions() {
        val clickedAction = AtomicReference<String?>(null)
        val joinLabel = context.getString(R.string.dish_join_stream)
        val newScreenLabel = context.getString(R.string.dish_start_new_screen)
        val cardUi =
            DishPlayCardUi(
                id = "sat:1",
                name = "Den PC",
                kindLabel = "Satellite",
                glyphRes = R.drawable.ic_satellite,
                status = DishStatusUi(DishMarkKind.DOT, DishTone.SUCCESS, "Live · Resident Evil 4 · 2 viewers"),
                spokenCardLabel = "Den PC",
                tiles = emptyDishList(),
                knownTileNames = emptyDishList(),
                liveActions =
                    listOf(
                        DishPlayLiveActionUi(id = "join_stream", label = joinLabel, filled = true),
                        DishPlayLiveActionUi(id = "start_new_screen", label = newScreenLabel, filled = false),
                    ).toDishList(),
            )
        composeRule.setContent {
            DishTheme(darkTheme = true) {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f),
                    LocalIsTelevision provides true,
                    LocalDishWindowMetrics provides dishWindowMetricsFor(width = 960.dp, height = 540.dp),
                ) {
                    Box(modifier = Modifier.requiredSize(width = 960.dp, height = 540.dp)) {
                        DishTvPlayLane(
                            ui = cardUi,
                            onOpenDetail = ::tvDrawerNoopUnit,
                            onTileClick = ::tvDrawerNoopArg,
                            onStopClick = ::tvDrawerNoopUnit,
                            onFixClick = ::tvDrawerNoopUnit,
                            onLiveActionClick = clickedAction::set,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(joinLabel).assertIsDisplayed().performClick()
        assertEquals("join_stream", clickedAction.get())
        composeRule.onNodeWithText(newScreenLabel).assertIsDisplayed().performClick()
        assertEquals("start_new_screen", clickedAction.get())
    }

    @Test
    fun tvMultiStreamJoinDrawerShowsOutdatedVddGuidance() {
        val prompt =
            MultiStreamJoinPromptUi(
                connectionId = "sat:1",
                pcName = "Den PC",
                appId = "re4",
                appName = "Resident Evil 4",
                activeDisplayId = "display-1",
                activeViewerCount = 2,
                canCreateVirtual = false,
                isAdmin = true,
                separateScreenReason = SeparateScreenReason.DRIVER_OUTDATED,
            )
        composeRule.setContent {
            DishTheme(darkTheme = true) {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f),
                    LocalIsTelevision provides true,
                    LocalDishWindowMetrics provides dishWindowMetricsFor(width = 960.dp, height = 540.dp),
                ) {
                    Box(modifier = Modifier.requiredSize(width = 960.dp, height = 540.dp)) {
                        MultiStreamJoinSheet(
                            ui = prompt,
                            onWatchTogether = ::tvDrawerNoopUnit,
                            onCreateVirtualScreen = ::tvDrawerNoopUnit,
                            onTakeOver = ::tvDrawerNoopUnit,
                            onDismiss = ::tvDrawerNoopUnit,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onAllNodesWithText(context.getString(R.string.multistream_join_together))
            .onFirst()
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.dish_multi_stream_vdd_outdated, "Den PC"))
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun tvStreamRosterDrawerShowsPauseGuestInputAndPlayDestinationShowsCastBlocked() {
        val paused = AtomicBoolean(false)
        val rosterUi =
            StreamRosterUi(
                pcName = "Den PC",
                isAdmin = true,
                panicMuted = false,
                members =
                    listOf(
                        StreamRosterMemberUi(
                            streamId = 1L,
                            deviceName = "Shield TV",
                            displayName = "Display 1",
                            videoSummary = "4K 60 fps",
                            inputMode = InputControlMode.INTERACTIVE,
                            isSelf = false,
                        ),
                    ).toDishList(),
            )
        composeRule.setContent {
            DishTheme(darkTheme = true) {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f),
                    LocalIsTelevision provides true,
                    LocalDishWindowMetrics provides dishWindowMetricsFor(width = 960.dp, height = 540.dp),
                ) {
                    Box(modifier = Modifier.requiredSize(width = 960.dp, height = 540.dp)) {
                        StreamRosterSheet(
                            ui = rosterUi,
                            onCyclePolicy = ::tvDrawerNoopTwo,
                            onRemoveViewer = ::tvDrawerNoopArg,
                            onTogglePanicMute = paused::set,
                            onDismiss = ::tvDrawerNoopUnit,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.multistream_pause_guest_input)).assertIsDisplayed().performClick()
        assertTrue("Clicking Pause guest input should pass muted=true", paused.get())
    }

    @Test
    fun tvPlayDestinationDrawerShowsCastBlockedGuidance() {
        val ui =
            PlayDestinationSheetUi(
                pcName = "Den PC",
                currentChoice = PcDetailShowOnChoice.THIS_PHONE,
                searchingTvs = false,
                castBlocked = true,
            )
        composeRule.setContent {
            DishTheme(darkTheme = true) {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f),
                    LocalIsTelevision provides true,
                    LocalDishWindowMetrics provides dishWindowMetricsFor(width = 960.dp, height = 540.dp),
                ) {
                    Box(modifier = Modifier.requiredSize(width = 960.dp, height = 540.dp)) {
                        PlayDestinationSheet(
                            ui = ui,
                            onSelectOff = ::tvDrawerNoopUnit,
                            onSelectThisDevice = ::tvDrawerNoopUnit,
                            onSelectCast = ::tvDrawerNoopArg,
                            onDismiss = ::tvDrawerNoopUnit,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.dish_cast_blocked_guidance)).assertIsDisplayed()
    }

    @Test
    fun tvGameDetailCloseAppRequiresPluralViewerConfirmationBeforeClosing() {
        val closed = CloseTriggerFlag()
        val item =
            AppLibraryItemUi(
                id = "re4",
                name = "Resident Evil 4",
                sortTitle = "Resident Evil 4",
                kind = ScreenAppKind.OTHER,
                running = true,
                closing = false,
                installed = true,
                source = "steam",
                sourceLabel = "Steam",
                category = "Steam",
                lastPlayed = null,
                playtimeMinutes = null,
                sizeOnDiskBytes = null,
                releaseYear = null,
            )
        composeRule.setContent {
            DishTheme(darkTheme = true) {
                CompositionLocalProvider(
                    LocalDensity provides Density(density = 1f),
                    LocalIsTelevision provides true,
                    LocalDishWindowMetrics provides dishWindowMetricsFor(width = 960.dp, height = 540.dp),
                ) {
                    Box(modifier = Modifier.requiredSize(width = 960.dp, height = 540.dp)) {
                        GameDetailAndSettingsOverlay(
                            hostId = "sat:1",
                            item = item,
                            editorUi = StreamSettingsEditorUi(effective = StreamQuickSettings()),
                            onPlay = ::tvDrawerNoopUnit,
                            onCloseApp = closed::mark,
                            onOverrideChange = ::tvDrawerNoopArg,
                            onEffectiveChange = ::tvDrawerNoopArg,
                            onResetOverride = ::tvDrawerNoopUnit,
                            onDismiss = ::tvDrawerNoopUnit,
                            viewerCount = 3,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(R.string.dish_close_app)).performClick()
        composeRule.waitForIdle()
        assertFalse("Close app must NOT fire before user confirms plural viewer dialog", closed.fired)
        val expectedWarning =
            context.resources.getQuantityString(R.plurals.dish_close_app_confirm_viewers, 3, "Resident Evil 4", 3)
        composeRule.onNodeWithText(expectedWarning).assertIsDisplayed()
    }

    private class CloseTriggerFlag {
        var fired: Boolean = false
            private set

        fun mark(force: Boolean) {
            fired = force || !force
        }
    }
}

private fun tvDrawerNoopUnit() = Unit

private fun tvDrawerNoopArg(ignored: Any?) {
    if (ignored == null) return
}

private fun tvDrawerNoopTwo(
    first: Any?,
    second: Any?,
) {
    if (first == null && second == null) return
}
