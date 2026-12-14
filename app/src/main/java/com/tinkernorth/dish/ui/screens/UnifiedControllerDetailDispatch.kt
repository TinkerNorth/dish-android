// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import com.tinkernorth.dish.ui.main.ConfigureBindingsViewModel

internal fun dispatchUnifiedDetailIntent(
    slotId: String,
    controllerName: String,
    intent: ControllerDetailIntent,
    detailViewModel: ControllerDetailViewModel,
    bindingViewModel: ConfigureBindingsViewModel,
    callbacks: UnifiedDetailCallbacks,
) {
    if (dispatchBindingDraftIntent(intent, bindingViewModel, callbacks)) return
    if (dispatchImmediateControlIntent(slotId, intent, detailViewModel, bindingViewModel, callbacks)) return
    when (intent) {
        ControllerDetailIntent.UnbindConfirmed -> callbacks.onUnbindConfirmed(slotId)
        ControllerDetailIntent.OpenButtonRemap -> callbacks.onOpenButtonRemap(slotId)
        ControllerDetailIntent.CheckButtons -> callbacks.onCheckButtons(slotId, controllerName)
        ControllerDetailIntent.OpenSettingsForwardedFeatures -> callbacks.onOpenSettings()
        ControllerDetailIntent.RequestMicPermission -> requestMicPermissionSynced(detailViewModel, bindingViewModel, callbacks)
        else -> Unit
    }
}

private fun dispatchBindingDraftIntent(
    intent: ControllerDetailIntent,
    bindingViewModel: ConfigureBindingsViewModel,
    callbacks: UnifiedDetailCallbacks,
): Boolean {
    when (intent) {
        is ControllerDetailIntent.SelectDirectPath -> bindingViewModel.setDirect(intent.direct)
        is ControllerDetailIntent.SelectHost -> bindingViewModel.setHost(intent.hostId)
        is ControllerDetailIntent.SelectType -> bindingViewModel.setType(intent.typeId)
        ControllerDetailIntent.RetryTypeLoad -> bindingViewModel.retryTypeLoad()
        ControllerDetailIntent.ApplyBinding -> bindingViewModel.apply()
        ControllerDetailIntent.CancelApply -> bindingViewModel.cancelApply()
        ControllerDetailIntent.DiscardDraft -> bindingViewModel.discardDraft()
        ControllerDetailIntent.ManageConnections -> callbacks.onManageConnections()
        ControllerDetailIntent.CustomConnection -> callbacks.onCustomConnection()
        is ControllerDetailIntent.SelectMoonlightApp -> bindingViewModel.selectMoonlightApp(intent.app)
        is ControllerDetailIntent.OnMoonlightAction -> bindingViewModel.onMoonlightAction(intent.action)
        ControllerDetailIntent.ReconnectLostHost -> bindingViewModel.reconnectHost()
        ControllerDetailIntent.DismissUnsteadyHost -> bindingViewModel.dismissUnsteady()
        else -> return false
    }
    return true
}

private fun dispatchImmediateControlIntent(
    slotId: String,
    intent: ControllerDetailIntent,
    detailViewModel: ControllerDetailViewModel,
    bindingViewModel: ConfigureBindingsViewModel,
    callbacks: UnifiedDetailCallbacks,
): Boolean {
    when (intent) {
        is ControllerDetailIntent.SetMotion -> {
            detailViewModel.setMotion(slotId, intent.enabled)
            bindingViewModel.setMotion(intent.enabled)
        }
        is ControllerDetailIntent.SetRumble -> {
            detailViewModel.setRumble(slotId, intent.enabled)
            bindingViewModel.setRumble(intent.enabled)
        }
        is ControllerDetailIntent.SetTrackpadPick -> {
            detailViewModel.setTrackpadPick(slotId, intent.pick)
            bindingViewModel.setTrackpadPick(intent.pick)
        }
        is ControllerDetailIntent.SetMic -> toggleMicImmediate(slotId, intent.enabled, detailViewModel, bindingViewModel, callbacks)
        is ControllerDetailIntent.SetSpeaker -> {
            detailViewModel.setSpeaker(slotId, intent.enabled)
            bindingViewModel.setSpeaker(intent.enabled)
        }
        is ControllerDetailIntent.SetDeadzones -> detailViewModel.setDeadzones(slotId, intent.left, intent.right)
        ControllerDetailIntent.ResetDeadzones -> detailViewModel.resetDeadzones(slotId)
        else -> return false
    }
    return true
}

private fun toggleMicImmediate(
    slotId: String,
    enabled: Boolean,
    detailViewModel: ControllerDetailViewModel,
    bindingViewModel: ConfigureBindingsViewModel,
    callbacks: UnifiedDetailCallbacks,
) {
    val needsGrant = detailViewModel.setMic(slotId, enabled)
    bindingViewModel.setMic(enabled)
    if (needsGrant) callbacks.onRequestMicPermission()
}

private fun requestMicPermissionSynced(
    detailViewModel: ControllerDetailViewModel,
    bindingViewModel: ConfigureBindingsViewModel,
    callbacks: UnifiedDetailCallbacks,
) {
    detailViewModel.refreshMicPermission()
    bindingViewModel.requestMicPermission()
    callbacks.onRequestMicPermission()
}
