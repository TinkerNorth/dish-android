// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import com.tinkernorth.dish.repository.TrackpadPick
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.main.MoonlightAction
import com.tinkernorth.dish.ui.main.MoonlightAppUi
import com.tinkernorth.dish.ui.main.MoonlightSessionUi
import com.tinkernorth.dish.ui.main.TypeLoad

/**
 * Interactive Destination (`Sends to`) selection card model rendered on the unified binding page.
 */
@Immutable
data class BindingHostOptionUi(
    val id: String,
    val label: String,
    val kindLabel: String,
    val statusTone: DishTone = DishTone.MUTED,
    val statusLabel: String = "",
    val slotSummary: String = "",
)

/**
 * Interactive `Emulate as` selection row model on the unified binding page.
 */
@Immutable
data class BindingTypeOptionUi(
    val id: Int,
    val label: String,
    val lastUsedHere: Boolean = false,
)

/**
 * Flat read-only capability chip in `What reaches your game`.
 */
@Immutable
data class FeaturePreviewChipUi(
    val label: String,
    val active: Boolean,
)

/**
 * Inline warning/blocker banner shown when a selected non-Moonlight target or pad is unavailable.
 */
@Immutable
data class UnifiedBlockerUi(
    val title: String,
    val detail: String,
    val actionLabel: String? = null,
    val isUnsteady: Boolean = false,
)

/**
 * Unified single-page Controller & Binding UI state (D-82): combines inline Input path,
 * interactive Destination & Emulate-as radio cards, Moonlight session/blocker state, live
 * `What reaches your game` 12-feature preview, immediate `THIS CONTROLLER` controls, and draft footer.
 */
@Immutable
data class ControllerDetailUi(
    val slotId: String,
    val name: String,
    val transportLabel: String,
    val status: DishStatusUi,
    val controllerPresent: Boolean = true,
    val isBound: Boolean,
    val isStreaming: Boolean,
    val boundHostLabel: String?,
    val emulateLabel: String?,
    val motionAvailable: Boolean,
    val motionEnabled: Boolean,
    val motionOffInSettings: Boolean,
    val rumbleAvailable: Boolean,
    val rumbleEnabled: Boolean,
    val rumbleOffInSettings: Boolean,
    val trackpadChoices: List<TrackpadPick>,
    val trackpadPick: TrackpadPick,
    val touchpadOffInSettings: Boolean,
    val micAvailable: Boolean,
    val micEnabled: Boolean,
    val micNeedsPermission: Boolean,
    val micMuteHintVisible: Boolean = false,
    val speakerAvailable: Boolean,
    val speakerEnabled: Boolean,
    val usbDirectCapable: Boolean,
    val usbDirectEnabled: Boolean,
    val directVerified: Boolean = false,
    val directPollHz: Int = 0,
    val directNeedsReplug: Boolean = false,
    val hosts: List<BindingHostOptionUi> = emptyList(),
    val selectedHostId: String? = null,
    val selectedHostLabel: String? = null,
    val isBluetoothHost: Boolean = false,
    val isMoonlightHost: Boolean = false,
    val typeLoad: TypeLoad = TypeLoad.Ready,
    val types: List<BindingTypeOptionUi> = emptyList(),
    val selectedTypeId: Int? = null,
    val lastUsedHint: String? = null,
    val moonlightSession: MoonlightSessionUi? = null,
    val blocker: UnifiedBlockerUi? = null,
    val isDirty: Boolean = false,
    val canApply: Boolean = false,
    val applyingMessage: String? = null,
    val applyErrorMessage: String? = null,
    val showDeadzonesAndRemap: Boolean,
    val leftDeadzone: Float,
    val rightDeadzone: Float,
    val remapOverrideCount: Int,
    val features: List<FeaturePreviewChipUi>,
)

/**
 * User actions emitted by [ControllerDetailScreen].
 */
@Immutable
sealed interface ControllerDetailIntent {
    data object UnbindConfirmed : ControllerDetailIntent

    data object OpenButtonRemap : ControllerDetailIntent

    data object CheckButtons : ControllerDetailIntent

    data object OpenSettingsForwardedFeatures : ControllerDetailIntent

    data object RequestMicPermission : ControllerDetailIntent

    data class SelectDirectPath(
        val direct: Boolean,
    ) : ControllerDetailIntent

    data class SelectHost(
        val hostId: String,
    ) : ControllerDetailIntent

    data class SelectType(
        val typeId: Int,
    ) : ControllerDetailIntent

    data object RetryTypeLoad : ControllerDetailIntent

    data object ApplyBinding : ControllerDetailIntent

    data object CancelApply : ControllerDetailIntent

    data object DiscardDraft : ControllerDetailIntent

    data object ManageConnections : ControllerDetailIntent

    data object CustomConnection : ControllerDetailIntent

    data class SelectMoonlightApp(
        val app: MoonlightAppUi,
    ) : ControllerDetailIntent

    data class OnMoonlightAction(
        val action: MoonlightAction,
    ) : ControllerDetailIntent

    data object ReconnectLostHost : ControllerDetailIntent

    data object DismissUnsteadyHost : ControllerDetailIntent

    data class SetMotion(
        val enabled: Boolean,
    ) : ControllerDetailIntent

    data class SetRumble(
        val enabled: Boolean,
    ) : ControllerDetailIntent

    data class SetTrackpadPick(
        val pick: TrackpadPick,
    ) : ControllerDetailIntent

    data class SetMic(
        val enabled: Boolean,
    ) : ControllerDetailIntent

    data class SetSpeaker(
        val enabled: Boolean,
    ) : ControllerDetailIntent

    data class SetDeadzones(
        val left: Float,
        val right: Float,
    ) : ControllerDetailIntent

    data object ResetDeadzones : ControllerDetailIntent
}

@Stable
internal class UnifiedDetailCallbacks(
    val onOpenButtonRemap: (slotId: String) -> Unit,
    val onCheckButtons: (slotId: String, name: String) -> Unit,
    val onOpenSettings: () -> Unit,
    val onManageConnections: () -> Unit,
    val onCustomConnection: () -> Unit,
    val onRequestMicPermission: () -> Unit,
    val onUnbindConfirmed: (slotId: String) -> Unit,
)
