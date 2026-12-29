// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.fakes

import com.tinkernorth.dish.ui.connections.ConnectionsUiState
import com.tinkernorth.dish.ui.screens.ShellPlatformBridge

internal class FakeShellPlatformBridge : ShellPlatformBridge {
    val copiedClips = mutableListOf<Pair<String, String>>()
    val reportedShortcuts = mutableListOf<String>()
    val addressesById = mutableMapOf<String, String>()
    var clipboardAvailable: Boolean = true

    override fun string(resId: Int): String = "res:$resId"

    override fun string(
        resId: Int,
        vararg args: Any,
    ): String = "res:$resId:${args.joinToString(":")}"

    override fun copyToClipboard(
        label: String,
        text: String,
    ): Boolean {
        if (!clipboardAvailable) return false
        copiedClips.add(label to text)
        return true
    }

    override fun pcAddressForCopy(
        connectionsUi: ConnectionsUiState,
        connectionId: String,
    ): String? = addressesById[connectionId]

    override fun reportShortcutUsed(connectionId: String) {
        reportedShortcuts.add(connectionId)
    }
}
