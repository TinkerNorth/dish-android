// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.setup

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.core.model.DiscoveredServer
import com.tinkernorth.dish.source.connection.generatePin
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.ui.connections.PairPinDialog
import com.tinkernorth.dish.ui.connections.ParsedHostPort
import com.tinkernorth.dish.ui.connections.ParsedSatelliteAddress
import com.tinkernorth.dish.ui.connections.pairSubtitleRes
import com.tinkernorth.dish.ui.kit.DishSuspendCallback
import com.tinkernorth.dish.ui.screens.AddByAddressModalSheet
import com.tinkernorth.dish.ui.screens.AddHostTargetKind
import com.tinkernorth.dish.ui.screens.CustomConnectionSubmitResult
import com.tinkernorth.dish.ui.screens.resolveDarkTheme
import com.tinkernorth.dish.ui.theme.DishTheme
import kotlinx.coroutines.flow.StateFlow

internal class SetupConnectionPairingHost(
    private val context: Context,
    private val viewModel: SetupConnectionViewModel,
) {
    private var dialog: PairPinDialog? = null
    private var server: DiscoveredServer? = null
    private var activeClientPin: String? = null

    fun show(target: DiscoveredServer) {
        dialog?.dismiss()
        server = target
        val clientPin = generatePin()
        activeClientPin = clientPin
        val built =
            PairPinDialog(
                context,
                clientPin = clientPin,
                onRequestApproval = ::requestApprovalAgain,
                onCancel = ::cancelActivePairing,
            ) { pin -> submitServerPin(target, pin) }.apply {
                dishTitle = context.getString(R.string.pair_dialog_title)
                dishSubtitle = context.getString(pairSubtitleRes(target.name), target.name)
                setOnDismissListener { forget(this) }
            }
        dialog = built
        built.show()
        built.setAwaitingApproval(true)
        viewModel.requestApproval(target, clientPin)
    }

    fun dismiss() {
        dialog?.dismiss()
    }

    fun close() {
        val target = server
        dialog?.setOnDismissListener(null)
        dialog?.dismiss()
        dialog = null
        server = null
        activeClientPin = null
        target?.let(viewModel::cancelPairing)
    }

    fun showError(message: String): Boolean {
        val live = dialog ?: return false
        if (server == null) return false
        live.setBusy(false)
        live.setAwaitingApproval(false)
        live.showError(message)
        return true
    }

    private fun cancelActivePairing() {
        dialog?.let(::forget)
    }

    private fun requestApprovalAgain() {
        val target = server ?: return
        val clientPin = activeClientPin ?: return
        dialog?.setAwaitingApproval(true)
        dialog?.showError(null)
        viewModel.requestApproval(target, clientPin)
    }

    private fun submitServerPin(
        target: DiscoveredServer,
        pin: String,
    ) {
        dialog?.setBusy(true)
        dialog?.showError(null)
        viewModel.pairWithPin(target, pin)
    }

    private fun forget(dismissed: PairPinDialog) {
        if (dialog !== dismissed) return
        val target = server
        dialog = null
        server = null
        activeClientPin = null
        target?.let(viewModel::cancelPairing)
    }
}

@Composable
internal fun SetupCustomConnectionSheetHost(
    customConnectionKind: StateFlow<AddHostTargetKind?>,
    themePreferenceStore: ThemePreferenceStore,
    onSubmitSatellite: DishSuspendCallback<ParsedSatelliteAddress, CustomConnectionSubmitResult>,
    onSubmitMoonlight: DishSuspendCallback<ParsedHostPort, CustomConnectionSubmitResult>,
    onDismiss: () -> Unit,
) {
    val kind by customConnectionKind.collectAsStateWithLifecycle()
    val themeMode by themePreferenceStore.state.collectAsStateWithLifecycle()
    val sheetKind = kind ?: return
    DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
        AddByAddressModalSheet(
            initialKind = sheetKind,
            onSubmitSatellite = onSubmitSatellite,
            onSubmitMoonlight = onSubmitMoonlight,
            onDismiss = onDismiss,
        )
    }
}
