// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import androidx.compose.runtime.Immutable

/**
 * UI state rendered by [BindingEditorScreen].
 */
@Immutable
data class BindingEditorUi(
    val controllerName: String,
    val isBound: Boolean,
    val hosts: List<BindingHostOptionUi>,
    val selectedHostId: String?,
    val types: List<BindingTypeOptionUi>,
    val selectedTypeId: Int?,
    val selectedHostName: String?,
    val lastUsedHint: String?,
    val isDirty: Boolean,
    val canApply: Boolean,
    val applyingMessage: String? = null,
    val errorMessage: String? = null,
    val featurePreview: List<FeaturePreviewChipUi> = emptyList(),
)
