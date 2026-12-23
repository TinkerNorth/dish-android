// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.repository.TrackpadPick
import com.tinkernorth.dish.ui.kit.DishCapabilityGlyphUi
import com.tinkernorth.dish.ui.kit.DishFactRowUi
import com.tinkernorth.dish.ui.kit.DishList
import com.tinkernorth.dish.ui.kit.DishStatusUi
import com.tinkernorth.dish.ui.kit.DishTone
import com.tinkernorth.dish.ui.kit.emptyDishList
import com.tinkernorth.dish.ui.main.MoonlightAction
import com.tinkernorth.dish.ui.main.MoonlightAppUi
import com.tinkernorth.dish.ui.main.MoonlightSessionUi
import com.tinkernorth.dish.ui.main.TypeLoad

/**
 * Interactive Destination (`Sends to`) selection card model rendered on [EditBindingScreen].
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
 * Interactive `Emulate as` selection row model on [EditBindingScreen].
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
 * Dedicated hardware Controller Detail UI state (D-88): 100% immediate apply — zero draft state,
 * zero Save button, zero leave guard. Holds top Binding summary card, immediate Input path,
 * per-controller features (including per-controller Light bar), On-screen pad settings (skin,
 * PadArrange, title bar), hardware capabilities readout, and dead zones / remap / Check buttons.
 */
@Immutable
data class ControllerDetailUi(
    val slotId: String,
    val name: String,
    val transportLabel: String,
    val status: DishStatusUi,
    val isOnScreen: Boolean = false,
    val isBound: Boolean,
    val isStreaming: Boolean,
    val boundHostLabel: String?,
    val emulateLabel: String?,
    val bindingFact: DishFactRowUi,
    val supportsLabel: String = "",
    val capabilityGlyphs: DishList<DishCapabilityGlyphUi> = emptyDishList(),
    val supportsFallbackText: String = "",
    val motionSupported: Boolean,
    val motionEnabled: Boolean,
    val motionOffInSettings: Boolean,
    val rumbleSupported: Boolean,
    val rumbleEnabled: Boolean,
    val rumbleOffInSettings: Boolean,
    val lightBarSupported: Boolean = false,
    val lightBarFollowsGame: Boolean = true,
    val lightBarOffInSettings: Boolean = false,
    val trackpadChoices: List<TrackpadPick>,
    val trackpadPick: TrackpadPick,
    val touchpadOffInSettings: Boolean,
    val micSupported: Boolean,
    val micEnabled: Boolean,
    val micNeedsPermission: Boolean,
    val micMuteHintVisible: Boolean = false,
    val speakerSupported: Boolean,
    val speakerEnabled: Boolean,
    val usbDirectCapable: Boolean,
    val usbDirectEnabled: Boolean,
    val directVerified: Boolean = false,
    val directPollHz: Int = 0,
    val directNeedsReplug: Boolean = false,
    val padSkinOverride: GamepadSkin? = null,
    val padTitleBarShown: Boolean = false,
    val showDeadzonesAndRemap: Boolean,
    val leftDeadzone: Float,
    val rightDeadzone: Float,
    val remapOverrideCount: Int,
)

/**
 * 100% immediate-apply user actions emitted by [ControllerDetailScreen].
 */
@Immutable
sealed interface ControllerDetailIntent {
    data object OpenBinding : ControllerDetailIntent

    data object OpenButtonRemap : ControllerDetailIntent

    data object CheckButtons : ControllerDetailIntent

    data object OpenSettingsForwardedFeatures : ControllerDetailIntent

    data object RequestMicPermission : ControllerDetailIntent

    data class SelectDirectPath(
        val direct: Boolean,
    ) : ControllerDetailIntent

    data class SetMotion(
        val enabled: Boolean,
    ) : ControllerDetailIntent

    data class SetRumble(
        val enabled: Boolean,
    ) : ControllerDetailIntent

    data class SetLightBar(
        val followGame: Boolean,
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

    data class SetPadSkin(
        val skin: GamepadSkin?,
    ) : ControllerDetailIntent

    data class SetPadTitleBar(
        val shown: Boolean,
    ) : ControllerDetailIntent

    data object OpenPadArrange : ControllerDetailIntent

    data class SetDeadzones(
        val left: Float,
        val right: Float,
    ) : ControllerDetailIntent

    data object ResetDeadzones : ControllerDetailIntent
}

@Stable
internal class ControllerDetailCallbacks(
    val onOpenBinding: (slotId: String) -> Unit,
    val onOpenButtonRemap: (slotId: String) -> Unit,
    val onCheckButtons: (slotId: String, name: String) -> Unit,
    val onOpenSettings: () -> Unit,
    val onRequestMicPermission: () -> Unit,
    val onOpenPadArrange: () -> Unit,
)

/**
 * Dedicated Draft Edit Binding UI state (D-88): strictly Draft + `Bind` / `Apply` / `Unbind`
 * with `N-14` dirty-draft leave guard, quiet `Controller settings ›` link, inline USB Direct &
 * Mic quick-fixes inside `What reaches your game`, live play actions, and compact live telemetry.
 */
@Immutable
data class EditBindingUi(
    val slotId: String,
    val name: String,
    val transportLabel: String,
    val status: DishStatusUi,
    val controllerPresent: Boolean = true,
    val isBound: Boolean = false,
    val isStreaming: Boolean = false,
    val boundHostLabel: String? = null,
    val emulateLabel: String? = null,
    val hosts: DishList<BindingHostOptionUi> = emptyDishList(),
    val selectedHostId: String? = null,
    val selectedHostLabel: String? = null,
    val isBluetoothHost: Boolean = false,
    val isMoonlightHost: Boolean = false,
    val typeLoad: TypeLoad = TypeLoad.Ready,
    val types: DishList<BindingTypeOptionUi> = emptyDishList(),
    val selectedTypeId: Int? = null,
    val lastUsedHint: String? = null,
    val moonlightSession: MoonlightSessionUi? = null,
    val blocker: UnifiedBlockerUi? = null,
    val features: DishList<FeaturePreviewChipUi> = emptyDishList(),
    val canSwitchToDirect: Boolean = false,
    val micNeedsPermission: Boolean = false,
    val canOpenGamepad: Boolean = false,
    val canOpenTouchpad: Boolean = false,
    val liveDirections: DishList<String> = emptyDishList(),
    val liveSlotFact: DishFactRowUi? = null,
    val isDirty: Boolean = false,
    val canApply: Boolean = false,
    val applyingMessage: String? = null,
    val applyErrorMessage: String? = null,
)

/**
 * Draft and live-play actions emitted by [EditBindingScreen].
 */
@Immutable
sealed interface EditBindingIntent {
    data object OpenControllerSettings : EditBindingIntent

    data class SelectHost(
        val hostId: String,
    ) : EditBindingIntent

    data class SelectType(
        val typeId: Int,
    ) : EditBindingIntent

    data object RetryTypeLoad : EditBindingIntent

    data object SwitchToDirect : EditBindingIntent

    data object RequestMicPermission : EditBindingIntent

    data object OpenGamepad : EditBindingIntent

    data object OpenTouchpad : EditBindingIntent

    data object ApplyBinding : EditBindingIntent

    data object CancelApply : EditBindingIntent

    data object DiscardDraft : EditBindingIntent

    data object UnbindConfirmed : EditBindingIntent

    data object ManageConnections : EditBindingIntent

    data object CustomConnection : EditBindingIntent

    data class SelectMoonlightApp(
        val app: MoonlightAppUi,
    ) : EditBindingIntent

    data class OnMoonlightAction(
        val action: MoonlightAction,
    ) : EditBindingIntent

    data object ReconnectLostHost : EditBindingIntent

    data object DismissUnsteadyHost : EditBindingIntent
}

@Stable
internal class EditBindingCallbacks(
    val onOpenControllerSettings: (slotId: String) -> Unit,
    val onManageConnections: () -> Unit,
    val onCustomConnection: () -> Unit,
    val onRequestMicPermission: () -> Unit,
    val onOpenGamepad: (slotId: String) -> Unit,
    val onOpenTouchpad: (slotId: String) -> Unit,
    val onUnbindConfirmed: (slotId: String) -> Unit,
)
