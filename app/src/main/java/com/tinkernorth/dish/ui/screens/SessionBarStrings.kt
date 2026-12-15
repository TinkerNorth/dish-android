// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

/**
 * Text formatting callbacks so [mapSessionBar] stays 100% pure JVM testable without Android Context.
 */
data class SessionBarStrings(
    val streamingToSingle: (pcName: String, padCount: Int) -> String,
    val streamingToMultiple: (pcCount: Int, padCount: Int) -> String,
    val connectedMouseReady: (pcName: String) -> String,
    val padsCount: (count: Int) -> String,
    val mouseReadyDetail: String,
)
