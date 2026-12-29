// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.ConnectionKind
import com.tinkernorth.dish.composer.effectiveTrackpadPick
import com.tinkernorth.dish.composer.trackpadPickChoices
import com.tinkernorth.dish.core.model.CONTROLLER_TYPE_XBOX
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.GamepadSkin
import com.tinkernorth.dish.core.model.GlobalFeatureSettings
import com.tinkernorth.dish.core.model.RemapButton
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.StickDeadzones
import com.tinkernorth.dish.core.model.TrackpadPick
import com.tinkernorth.dish.core.model.VIRTUAL_SLOT_ID
import com.tinkernorth.dish.hotpath.input.PhysicalGamepadRegistry
import com.tinkernorth.dish.hotpath.input.Transport
import com.tinkernorth.dish.source.store.ButtonRemapStore
import com.tinkernorth.dish.source.store.ControllerDeadzoneStore
import com.tinkernorth.dish.source.store.LastPadSkinStore
import com.tinkernorth.dish.source.store.LightBarEnabledStore
import com.tinkernorth.dish.source.store.MicEnabledStore
import com.tinkernorth.dish.source.store.MotionEnabledStore
import com.tinkernorth.dish.source.store.PadSkinPreferenceStore
import com.tinkernorth.dish.source.store.PadTitleBarStore
import com.tinkernorth.dish.source.store.RumbleEnabledStore
import com.tinkernorth.dish.source.store.SlotToggleStores
import com.tinkernorth.dish.source.store.SpeakerEnabledStore
import com.tinkernorth.dish.source.system.MicPermissionGate
import com.tinkernorth.dish.source.usb.PathChoice
import com.tinkernorth.dish.source.usb.PhysicalPadSources
import com.tinkernorth.dish.ui.main.ControllerRow
import com.tinkernorth.dish.ui.main.EmulateAsDisplay
import com.tinkernorth.dish.ui.main.InputPathMode
import com.tinkernorth.dish.ui.main.LogicalControllerIdentity
import com.tinkernorth.dish.ui.main.SlotInputType
import com.tinkernorth.dish.ui.main.controllerEmulateAsDisplay
import com.tinkernorth.dish.ui.main.hasLiveUsbModel
import com.tinkernorth.dish.ui.main.identityForDevice
import com.tinkernorth.dish.ui.main.inlineDirectUsbTwinFor
import com.tinkernorth.dish.ui.main.isSlotStreaming
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import javax.inject.Inject

data class UnboundUndoToken(
    val slotId: String,
    val connectionId: String,
    val emulatedType: Int,
)

@Stable
class OnScreenPadStores
    @Inject
    constructor(
        val skinPreference: PadSkinPreferenceStore,
        val titleBar: PadTitleBarStore,
        val lastSkin: LastPadSkinStore,
    )

@HiltViewModel
class ControllerDetailViewModel
    internal constructor(
        @ApplicationContext private val context: Context,
        private val hub: ConnectionCoordinator,
        private val pads: PhysicalPadSources,
        private val toggles: SlotToggleStores,
        private val deadzones: ControllerDeadzoneStore,
        private val remaps: ButtonRemapStore,
        private val capabilityComposer: CapabilityComposer,
        private val onScreenPad: OnScreenPadStores?,
        private val micPermission: MicPermissionGate,
    ) : ViewModel() {
        @Inject
        constructor(
            @ApplicationContext context: Context,
            hub: ConnectionCoordinator,
            pads: PhysicalPadSources,
            toggles: SlotToggleStores,
            deadzones: ControllerDeadzoneStore,
            remaps: ButtonRemapStore,
            capabilityComposer: CapabilityComposer,
            micPermission: MicPermissionGate,
            onScreenPad: OnScreenPadStores,
        ) : this(context, hub, pads, toggles, deadzones, remaps, capabilityComposer, onScreenPad, micPermission)

        internal constructor(
            context: Context,
            hub: ConnectionCoordinator,
            pads: PhysicalPadSources,
            toggles: SlotToggleStores,
            deadzones: ControllerDeadzoneStore,
            remaps: ButtonRemapStore,
            capabilityComposer: CapabilityComposer,
            micPermission: MicPermissionGate,
        ) : this(context, hub, pads, toggles, deadzones, remaps, capabilityComposer, null, micPermission)

        private val fallbackSkinOverride = PadSkinPreferenceStore(null)

        val globalFeatures: StateFlow<GlobalFeatureSettings> get() = toggles.global.state
        val deadzoneMap: StateFlow<Map<String, StickDeadzones>> get() = deadzones.state
        val remapMap: StateFlow<Map<String, Map<RemapButton, RemapButton>>> get() = remaps.state
        val motionState: StateFlow<Map<String, Boolean>> get() = toggles.motion.state
        val rumbleState: StateFlow<Map<String, Boolean>> get() = toggles.rumble.state
        val lightBarState: StateFlow<Map<String, Boolean>> get() = toggles.lightBar.state
        val micState: StateFlow<Map<String, Boolean>> get() = toggles.mic.state
        val speakerState: StateFlow<Map<String, Boolean>> get() = toggles.speaker.state
        val trackpadState: StateFlow<Map<String, TrackpadPick>> get() = toggles.trackpadPick.state
        val padSkinOverride: StateFlow<GamepadSkin?> get() = onScreenPad?.skinPreference?.state ?: fallbackSkinOverride.state
        val padTitleBarShown: StateFlow<Boolean>
            get() = onScreenPad?.titleBar?.state ?: fallbackTitleBarState
        val micPermissionGranted: StateFlow<Boolean> get() = micPermission.state
        val devices: StateFlow<Map<Int, PhysicalGamepadRegistry.Device>> get() = pads.registry.devices

        /** Current motion toggle value for [slotId] (with store default). */
        fun currentMotionFor(slotId: String): Boolean = toggles.motion.state.value[slotId] ?: MotionEnabledStore.DEFAULT_ENABLED

        /** Current rumble toggle value for [slotId] (with store default). */
        fun currentRumbleFor(slotId: String): Boolean = toggles.rumble.state.value[slotId] ?: RumbleEnabledStore.DEFAULT_ENABLED

        /** Current light-bar toggle value for [slotId] (with store default). */
        fun currentLightBarFor(slotId: String): Boolean = toggles.lightBar.state.value[slotId] ?: LightBarEnabledStore.DEFAULT_ENABLED

        /** Current mic toggle value for [slotId] (with store default). */
        fun currentMicFor(slotId: String): Boolean = toggles.mic.state.value[slotId] ?: MicEnabledStore.DEFAULT_ENABLED

        /** Current speaker toggle value for [slotId] (with store default). */
        fun currentSpeakerFor(slotId: String): Boolean = toggles.speaker.state.value[slotId] ?: SpeakerEnabledStore.DEFAULT_ENABLED

        /** Slot-scoped deadzone projection so detail leaves ignore edits to other slots. */
        fun deadzoneFor(slotId: String): Flow<StickDeadzones> =
            deadzones.state
                .map { it[slotId] ?: StickDeadzones() }
                .distinctUntilChanged()

        /** Slot-scoped motion toggle projection. */
        fun motionFor(slotId: String): Flow<Boolean> =
            toggles.motion.state
                .map { it[slotId] ?: MotionEnabledStore.DEFAULT_ENABLED }
                .distinctUntilChanged()

        /** Slot-scoped rumble toggle projection. */
        fun rumbleFor(slotId: String): Flow<Boolean> =
            toggles.rumble.state
                .map { it[slotId] ?: RumbleEnabledStore.DEFAULT_ENABLED }
                .distinctUntilChanged()

        /** Slot-scoped per-controller light bar follow-game projection. */
        fun lightBarFor(slotId: String): Flow<Boolean> =
            toggles.lightBar.state
                .map { it[slotId] ?: LightBarEnabledStore.DEFAULT_ENABLED }
                .distinctUntilChanged()

        /** Slot-scoped microphone toggle projection. */
        fun micFor(slotId: String): Flow<Boolean> =
            toggles.mic.state
                .map { it[slotId] ?: MicEnabledStore.DEFAULT_ENABLED }
                .distinctUntilChanged()

        /** Slot-scoped speaker toggle projection. */
        fun speakerFor(slotId: String): Flow<Boolean> =
            toggles.speaker.state
                .map { it[slotId] ?: SpeakerEnabledStore.DEFAULT_ENABLED }
                .distinctUntilChanged()

        /** Slot-scoped Steam Controller trackpad pick projection. */
        fun trackpadFor(slotId: String): Flow<TrackpadPick?> =
            toggles.trackpadPick.state
                .map { it[slotId] }
                .distinctUntilChanged()

        /** Slot-scoped button remap overrides projection. */
        fun remapsFor(slotId: String): Flow<Map<RemapButton, RemapButton>> =
            remaps.state
                .map { it[slotId].orEmpty() }
                .distinctUntilChanged()

        /** Captures the hardware identity behind [slotId] so selections follow USB twin swaps. */
        fun identityFor(slotId: String): LogicalControllerIdentity {
            val devices = pads.registry.devices.value
            val dev = slotId.toIntOrNull()?.let(devices::get)
            return identityForDevice(slotId, dev, hasInlineUsbTwin = hasInlineUsbTwinFor(slotId))
        }

        /** True when a Bluetooth-classified pad has an unambiguous same-model wired USB twin. */
        fun hasInlineUsbTwinFor(slotId: String): Boolean {
            val devices = pads.registry.devices.value
            val dev = slotId.toIntOrNull()?.let(devices::get) ?: return false
            return inlineDirectUsbTwinFor(dev, devices.values, pads.usb.controllers.value.values) != null
        }

        /** True when a wired USB controller owned by this same `(vid, pid)` framework slot is present. */
        fun hasLiveUsbModelFor(slotId: String): Boolean {
            val devices = pads.registry.devices.value
            val dev = slotId.toIntOrNull()?.let(devices::get) ?: return false
            return hasLiveUsbModel(dev, devices.values, pads.usb.controllers.value.values)
        }

        fun detailFor(row: ControllerRow): ControllerDetailUi {
            val card = controllerCardUiFrom(context, row)
            val slot = row.slot
            val env = resolveDetailEnvironment(row)
            val controllerCaps = row.motionCap.controller
            val global = toggles.global.state.value
            val dz = deadzones.deadzonesFor(slot.id)
            val path = row.pathCard
            return ControllerDetailUi(
                slotId = slot.id,
                name = slot.name,
                transportLabel = card.transportLabel,
                status = card.status,
                isOnScreen = env.isOnScreen,
                isBound = env.isBound,
                isStreaming = env.isStreaming,
                boundHostLabel = slot.boundStatus?.label,
                emulateLabel = resolveDetailEmulateLabel(context, slot, env.isBound),
                bindingFact = card.bindingFact,
                supportsLabel = card.supportsLabel,
                capabilityGlyphs = card.capabilityGlyphs,
                supportsFallbackText = card.supportsFallbackText,
                motionSupported = Feature.MOTION in controllerCaps,
                motionEnabled = toggles.motion.isEnabled(slot.id),
                motionOffInSettings = !global.motionEnabled,
                rumbleSupported = Feature.RUMBLE in controllerCaps,
                rumbleEnabled = toggles.rumble.isEnabled(slot.id),
                rumbleOffInSettings = !global.rumbleEnabled,
                lightBarSupported = Feature.LIGHTBAR in controllerCaps,
                lightBarFollowsGame = toggles.lightBar.isEnabled(slot.id),
                lightBarOffInSettings = !global.lightBarFollowsGame,
                trackpadChoices = env.trackpadChoices,
                trackpadPick = env.effectivePick,
                touchpadOffInSettings = !global.touchpadEnabled,
                micSupported = env.micSupported,
                micEnabled = env.micEnabled,
                micNeedsPermission = env.micSupported && env.micEnabled && !micPermission.granted,
                micMuteHintVisible = env.micSupported && env.micEnabled && micPermission.granted,
                speakerSupported = env.speakerSupported,
                speakerEnabled = toggles.speaker.isEnabled(slot.id),
                usbDirectCapable = env.usbDirectCapable,
                usbDirectEnabled = path?.currentMode == InputPathMode.Direct,
                directVerified = path?.recognized == true,
                directPollHz = path?.directPollHz ?: 0,
                directNeedsReplug = path?.needsReplug == true,
                padSkinOverride = padSkinOverride.value,
                padTitleBarShown = padTitleBarShown.value,
                showDeadzonesAndRemap = env.isPhysical && !env.isOnScreen,
                leftDeadzone = dz.left,
                rightDeadzone = dz.right,
                remapOverrideCount = remaps.mapFor(slot.id).size,
            )
        }

        private fun resolveDetailEnvironment(row: ControllerRow): DetailEnvironment {
            val slot = row.slot
            val caps = row.motionCap
            val trackpadModel = capabilityComposer.steamTrackpadsFor(slot.id)
            val isPhysical = slot.inputType == SlotInputType.PHYSICAL
            val isUsb = row.pathCard?.transport == Transport.Usb || hasInlineUsbTwinFor(slot.id)
            val allowAudio = !(isPhysical && !isUsb)
            return DetailEnvironment(
                isPhysical = isPhysical,
                isOnScreen = slot.id == VIRTUAL_SLOT_ID || slot.inputType == SlotInputType.VIRTUAL,
                isBound = slot.boundConnectionId != null,
                isStreaming = !slot.isDisconnecting && isSlotStreaming(slot.boundStatus, row.slotAssignment),
                trackpadChoices = trackpadPickChoices(trackpadModel),
                effectivePick =
                    effectiveTrackpadPick(
                        stored = toggles.trackpadPick.pickFor(slot.id),
                        model = trackpadModel,
                        typeHasPad = caps.typeOk(Feature.TOUCHPAD),
                        hostMouse = caps.destinationOk(Feature.MOUSE),
                    ),
                micSupported = allowAudio && Feature.MIC in caps.controller,
                micEnabled = toggles.mic.isEnabled(slot.id),
                speakerSupported = allowAudio && Feature.SPEAKER in caps.controller,
                usbDirectCapable = isPhysical && isUsb && (row.pathCard?.directAvailable == true || hasInlineUsbTwinFor(slot.id)),
            )
        }

        private data class DetailEnvironment(
            val isPhysical: Boolean,
            val isOnScreen: Boolean,
            val isBound: Boolean,
            val isStreaming: Boolean,
            val trackpadChoices: List<TrackpadPick>,
            val effectivePick: TrackpadPick,
            val micSupported: Boolean,
            val micEnabled: Boolean,
            val speakerSupported: Boolean,
            val usbDirectCapable: Boolean,
        )

        fun setMotion(
            slotId: String,
            enabled: Boolean,
        ) = toggles.motion.setEnabled(slotId, enabled)

        fun setRumble(
            slotId: String,
            enabled: Boolean,
        ) = toggles.rumble.setEnabled(slotId, enabled)

        fun setLightBar(
            slotId: String,
            followGame: Boolean,
        ) = toggles.lightBar.setEnabled(slotId, followGame)

        fun setTrackpadPick(
            slotId: String,
            pick: TrackpadPick,
        ) = toggles.trackpadPick.setPick(slotId, pick)

        fun setMic(
            slotId: String,
            enabled: Boolean,
        ): Boolean {
            toggles.mic.setEnabled(slotId, enabled)
            return enabled && !micPermission.granted
        }

        fun setSpeaker(
            slotId: String,
            enabled: Boolean,
        ) = toggles.speaker.setEnabled(slotId, enabled)

        fun setPadSkinOverride(skin: GamepadSkin?) {
            val target = onScreenPad?.skinPreference ?: fallbackSkinOverride
            target.setPreferredSkin(skin)
            if (skin != null) onScreenPad?.lastSkin?.played(skin)
        }

        fun setPadTitleBar(shown: Boolean) {
            onScreenPad?.titleBar?.setShown(shown)
        }

        fun padArrangeSkin(): GamepadSkin? = padSkinOverride.value ?: onScreenPad?.lastSkin?.state?.value

        fun setUsbDirect(
            slotId: String,
            direct: Boolean,
        ) {
            val deviceId = slotId.toIntOrNull() ?: return
            val device = pads.registry.devices.value[deviceId] ?: return
            if (device.transport == Transport.Bluetooth && !hasInlineUsbTwinFor(slotId)) return
            pads.usb.setPathChoice(device.vendorId, device.productId, if (direct) PathChoice.Direct else PathChoice.Standard)
        }

        /** Persists stick deadzones AND pushes them immediately to native `SlotTable::setDeadzones` (M-13). */
        fun setDeadzones(
            slotId: String,
            left: Float,
            right: Float,
        ) {
            deadzones.setDeadzones(slotId, left, right)
            val resolved = deadzones.deadzonesFor(slotId)
            slotId.toIntOrNull()?.let { deviceId ->
                pads.native.setDeviceDeadzones(deviceId, resolved.left, resolved.left, resolved.right, resolved.right)
            }
        }

        fun resetDeadzones(slotId: String) {
            deadzones.reset(slotId)
            val resolved = deadzones.deadzonesFor(slotId)
            slotId.toIntOrNull()?.let { deviceId ->
                pads.native.setDeviceDeadzones(deviceId, resolved.left, resolved.left, resolved.right, resolved.right)
            }
        }

        fun setRemap(
            slotId: String,
            source: RemapButton,
            target: RemapButton,
        ) = remaps.setMapping(slotId, source, target)

        fun resetRemaps(slotId: String) = remaps.reset(slotId)

        /** Unbinds immediately and returns an [UnboundUndoToken] so idle Unbind can offer Undo (D-71). */
        fun unbindWithUndo(slotId: String): UnboundUndoToken? {
            val connectionId = hub.bindings.value[slotId] ?: return null
            val rememberedType = hub.satTypes.value[connectionId to slotId] ?: CONTROLLER_TYPE_XBOX
            hub.unbind(slotId)
            return UnboundUndoToken(slotId = slotId, connectionId = connectionId, emulatedType = rememberedType)
        }

        fun undoUnbind(token: UnboundUndoToken) {
            val summary = hub.summary(token.connectionId) ?: return
            if (summary.kind == ConnectionKind.BLUETOOTH) {
                hub.bind(token.slotId, token.connectionId, CONTROLLER_TYPE_XBOX)
            } else {
                hub.bind(token.slotId, token.connectionId, token.emulatedType)
            }
        }

        fun refreshMicPermission() = micPermission.refresh()

        private companion object {
            val fallbackTitleBarState = kotlinx.coroutines.flow.MutableStateFlow(false)
        }
    }

internal fun featureMatrixChips(
    context: Context,
    caps: SlotCapabilities,
): List<FeaturePreviewChipUi> =
    CANONICAL_TWELVE_FEATURES.map { entry ->
        FeaturePreviewChipUi(
            label = context.getString(entry.labelRes),
            active = entry.feature in caps.live,
        )
    }

private fun resolveDetailEmulateLabel(
    context: Context,
    slot: com.tinkernorth.dish.ui.main.ControllerSlot,
    isBound: Boolean,
): String? {
    if (!isBound) return null
    return when (val em = controllerEmulateAsDisplay(slot)) {
        EmulateAsDisplay.NotSet -> null
        is EmulateAsDisplay.ResourceLabel -> context.getString(em.resId)
        is EmulateAsDisplay.RawLabel -> em.text
    }
}

private data class CanonicalFeature(
    @param:StringRes val labelRes: Int,
    val feature: Feature,
)

private val CANONICAL_TWELVE_FEATURES =
    listOf(
        CanonicalFeature(R.string.dish_motion, Feature.MOTION),
        CanonicalFeature(R.string.binding_func_touchpad, Feature.TOUCHPAD),
        CanonicalFeature(R.string.binding_func_rumble, Feature.RUMBLE),
        CanonicalFeature(R.string.feature_trigger_rumble, Feature.TRIGGER_RUMBLE),
        CanonicalFeature(R.string.feature_trigger_effects, Feature.TRIGGER_EFFECTS),
        CanonicalFeature(R.string.feature_lightbar, Feature.LIGHTBAR),
        CanonicalFeature(R.string.feature_player_leds, Feature.PLAYER_LEDS),
        CanonicalFeature(R.string.feature_extended_buttons, Feature.EXTENDED_BUTTONS),
        CanonicalFeature(R.string.feature_mic_mute_led, Feature.MIC),
        CanonicalFeature(R.string.binding_func_mic, Feature.MIC),
        CanonicalFeature(R.string.binding_func_speaker, Feature.SPEAKER),
        CanonicalFeature(R.string.feature_haptic_audio, Feature.HAPTIC_AUDIO),
    )
