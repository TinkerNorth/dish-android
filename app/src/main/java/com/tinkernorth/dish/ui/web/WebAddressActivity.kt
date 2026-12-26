// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.web

import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.databinding.ActivityWebAddressBinding
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.isAllowedWebUrl
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.screens.isReduceMotionEnabled
import com.tinkernorth.dish.ui.screens.resolveDarkTheme
import com.tinkernorth.dish.ui.theme.DishTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * In-app web address destination shown on Google TV / Android TV / Fire TV whenever an action
 * opens an external URL (D-92). Displays a QR code and the scheme-stripped address instead of
 * firing a browser intent.
 */
@AndroidEntryPoint
class WebAddressActivity : BaseGamepadHostActivity() {
    @Inject lateinit var themePreferenceStore: ThemePreferenceStore

    override val showsMicChip: Boolean get() = false

    override val showsStreamingPill: Boolean get() = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL).orEmpty().trim()
        if (!isAllowedWebUrl(url)) {
            finish()
            return
        }
        val title =
            intent
                .getStringExtra(EXTRA_TITLE)
                .orEmpty()
                .trim()
                .ifEmpty { getString(R.string.web_address_title_fallback) }
        val binding = setScaffoldContent(ActivityWebAddressBinding::inflate)
        binding.composeWebAddress.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.composeWebAddress.setContent {
            WebAddressActivityBody(
                title = title,
                url = url,
                themePreferenceStore = themePreferenceStore,
            )
        }
    }

    companion object {
        const val EXTRA_TITLE = "extra_web_title"
        const val EXTRA_URL = "extra_web_url"
    }
}

@Composable
private fun WebAddressActivityBody(
    title: String,
    url: String,
    themePreferenceStore: ThemePreferenceStore,
) {
    val themeMode by themePreferenceStore.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val reduceMotion = remember(context) { isReduceMotionEnabled(context) }
    DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
        CompositionLocalProvider(LocalDishReduceMotion provides reduceMotion) {
            WebAddressScreen(title = title, url = url)
        }
    }
}
