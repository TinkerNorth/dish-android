// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel
import com.tinkernorth.dish.ui.main.onMoonlightAction
import com.tinkernorth.dish.ui.main.selectMoonlightApp

/**
 * Dispatches 100% immediate-apply hardware intents from [ControllerDetailScreen] (D-88).
 */
internal fun dispatchControllerDetailIntent(
    slotId: String,
    controllerName: String,
    intent: ControllerDetailIntent,
    detailViewModel: ControllerDetailViewModel,
    callbacks: ControllerDetailCallbacks,
) {
    if (dispatchHardwareFeatureIntent(slotId, intent, detailViewModel, callbacks)) return
    when (intent) {
        ControllerDetailIntent.OpenBinding -> callbacks.onOpenBinding(slotId)
        ControllerDetailIntent.OpenButtonRemap -> callbacks.onOpenButtonRemap(slotId)
        ControllerDetailIntent.CheckButtons -> callbacks.onCheckButtons(slotId, controllerName)
        ControllerDetailIntent.OpenSettingsForwardedFeatures -> callbacks.onOpenSettings()
        ControllerDetailIntent.RequestMicPermission -> {
            detailViewModel.refreshMicPermission()
            callbacks.onRequestMicPermission()
        }
        is ControllerDetailIntent.SetDeadzones -> detailViewModel.setDeadzones(slotId, intent.left, intent.right)
        ControllerDetailIntent.ResetDeadzones -> detailViewModel.resetDeadzones(slotId)
        else -> Unit
    }
}

private fun dispatchHardwareFeatureIntent(
    slotId: String,
    intent: ControllerDetailIntent,
    detailViewModel: ControllerDetailViewModel,
    callbacks: ControllerDetailCallbacks,
): Boolean {
    when (intent) {
        is ControllerDetailIntent.SelectDirectPath -> detailViewModel.setUsbDirect(slotId, intent.direct)
        is ControllerDetailIntent.SetMotion -> detailViewModel.setMotion(slotId, intent.enabled)
        is ControllerDetailIntent.SetRumble -> detailViewModel.setRumble(slotId, intent.enabled)
        is ControllerDetailIntent.SetLightBar -> detailViewModel.setLightBar(slotId, intent.followGame)
        is ControllerDetailIntent.SetTrackpadPick -> detailViewModel.setTrackpadPick(slotId, intent.pick)
        is ControllerDetailIntent.SetMic -> {
            if (detailViewModel.setMic(slotId, intent.enabled)) callbacks.onRequestMicPermission()
        }
        is ControllerDetailIntent.SetSpeaker -> detailViewModel.setSpeaker(slotId, intent.enabled)
        is ControllerDetailIntent.SetPadSkin -> detailViewModel.setPadSkinOverride(intent.skin)
        is ControllerDetailIntent.SetPadTitleBar -> detailViewModel.setPadTitleBar(intent.shown)
        ControllerDetailIntent.OpenPadArrange -> callbacks.onOpenPadArrange()
        else -> return false
    }
    return true
}

/**
 * Dispatches strictly Draft, quick-fix, and live-play intents from [EditBindingScreen] (D-88).
 */
internal fun dispatchEditBindingIntent(
    slotId: String,
    intent: EditBindingIntent,
    detailViewModel: ControllerDetailViewModel,
    bindingViewModel: ConfigureBindingsViewModel,
    callbacks: EditBindingCallbacks,
) {
    if (dispatchDraftPickerIntent(intent, bindingViewModel, callbacks)) return
    when (intent) {
        EditBindingIntent.OpenControllerSettings -> callbacks.onOpenControllerSettings(slotId)
        EditBindingIntent.SwitchToDirect -> bindingViewModel.setDirect(true)
        EditBindingIntent.RequestMicPermission -> {
            detailViewModel.refreshMicPermission()
            bindingViewModel.requestMicPermission()
            callbacks.onRequestMicPermission()
        }
        EditBindingIntent.OpenGamepad -> callbacks.onOpenGamepad(slotId)
        EditBindingIntent.OpenTouchpad -> callbacks.onOpenTouchpad(slotId)
        EditBindingIntent.UnbindConfirmed -> callbacks.onUnbindConfirmed(slotId)
        else -> Unit
    }
}

private fun dispatchDraftPickerIntent(
    intent: EditBindingIntent,
    bindingViewModel: ConfigureBindingsViewModel,
    callbacks: EditBindingCallbacks,
): Boolean {
    when (intent) {
        is EditBindingIntent.SelectHost -> bindingViewModel.setHost(intent.hostId)
        is EditBindingIntent.SelectType -> bindingViewModel.setType(intent.typeId)
        EditBindingIntent.RetryTypeLoad -> bindingViewModel.retryTypeLoad()
        EditBindingIntent.ApplyBinding -> bindingViewModel.apply()
        EditBindingIntent.CancelApply -> bindingViewModel.cancelApply()
        EditBindingIntent.DiscardDraft -> bindingViewModel.discardDraft()
        EditBindingIntent.ManageConnections -> callbacks.onManageConnections()
        EditBindingIntent.CustomConnection -> callbacks.onCustomConnection()
        is EditBindingIntent.SelectMoonlightApp -> bindingViewModel.selectMoonlightApp(intent.app)
        is EditBindingIntent.OnMoonlightAction -> bindingViewModel.onMoonlightAction(intent.action)
        EditBindingIntent.ReconnectLostHost -> bindingViewModel.reconnectHost()
        EditBindingIntent.DismissUnsteadyHost -> bindingViewModel.dismissUnsteady()
        else -> return false
    }
    return true
}
