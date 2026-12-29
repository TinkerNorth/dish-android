// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.settings

import android.os.Bundle
import androidx.activity.viewModels
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tinkernorth.dish.R
import com.tinkernorth.dish.databinding.ActivitySettingsBinding
import com.tinkernorth.dish.source.system.isTelevision
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.NotificationsAsk
import com.tinkernorth.dish.ui.common.NotificationsAsks
import com.tinkernorth.dish.ui.common.setupDishToolbar
import com.tinkernorth.dish.ui.kit.LocalDishReduceMotion
import com.tinkernorth.dish.ui.kit.LocalIsTelevision
import com.tinkernorth.dish.ui.screens.DishSettingsViewModel
import com.tinkernorth.dish.ui.screens.SettingsIntent
import com.tinkernorth.dish.ui.screens.SettingsNavigationCallbacks
import com.tinkernorth.dish.ui.screens.SettingsScreen
import com.tinkernorth.dish.ui.screens.dispatchSettingsIntent
import com.tinkernorth.dish.ui.screens.isReduceMotionEnabled
import com.tinkernorth.dish.ui.screens.resolveDarkTheme
import com.tinkernorth.dish.ui.system.requestAddDishQuickSettingsTile
import com.tinkernorth.dish.ui.theme.DishTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class SettingsActivity : BaseGamepadHostActivity() {
    @Inject lateinit var notificationsAsks: NotificationsAsks

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var notificationsAsk: NotificationsAsk
    private val viewModel: DishSettingsViewModel by viewModels()
    private val nav by lazy { DishNavigator(this) }

    private val settingsCallbacks by lazy { SettingsActivityNavigationCallbacks(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        notificationsAsk = notificationsAsks.register(this)
        binding = setScaffoldContent(ActivitySettingsBinding::inflate)
        setupDishToolbar(binding.toolbar)

        binding.composeSettings.setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
        binding.composeSettings.setContent {
            SettingsActivityComposeBody(viewModel = viewModel, onIntent = ::handleIntent)
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshNotificationState(notificationsAsk.routeNow())
    }

    private fun handleIntent(intent: SettingsIntent) {
        dispatchSettingsIntent(
            intent = intent,
            viewModel = viewModel,
            callbacks = settingsCallbacks,
        )
    }

    internal fun openUpdateDownloadFromActivity() {
        viewModel.checkOrDownloadUrl()?.let(::openExternalUrl)
    }

    internal fun openSetupWizardFromActivity() = nav.toSetupInput()

    internal fun openHelpFromActivity() = nav.toHelp()

    internal fun requestQsTileFromActivity() = requestAddDishQuickSettingsTile(this)

    internal fun turnOnNotificationsFromActivity() = notificationsAsk.turnOn()

    internal fun openDiagnosticsFromActivity() = nav.toDiagnostics()

    internal fun openPrivacyPolicyFromActivity() =
        openExternalUrl(getString(R.string.url_privacy_policy), getString(R.string.menu_privacy_policy))

    internal fun openLicensesFromActivity() = nav.toLicenses()

    internal fun openSupportDishFromActivity() = nav.toDonate()
}

private class SettingsActivityNavigationCallbacks(
    private val activity: SettingsActivity,
) : SettingsNavigationCallbacks {
    override fun openUpdateDownload() = activity.openUpdateDownloadFromActivity()

    override fun openSetupWizard() = activity.openSetupWizardFromActivity()

    override fun openHelp() = activity.openHelpFromActivity()

    override fun requestAddQuickSettingsTile() = activity.requestQsTileFromActivity()

    override fun turnOnNotifications() = activity.turnOnNotificationsFromActivity()

    override fun openDiagnostics() = activity.openDiagnosticsFromActivity()

    override fun openPrivacyPolicy() = activity.openPrivacyPolicyFromActivity()

    override fun openLicenses() = activity.openLicensesFromActivity()

    override fun openSupportDish() = activity.openSupportDishFromActivity()
}

@Composable
private fun SettingsActivityComposeBody(
    viewModel: DishSettingsViewModel,
    onIntent: (SettingsIntent) -> Unit,
) {
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val reduceMotion = remember(context) { isReduceMotionEnabled(context) }
    val isTv = remember(context) { context.isTelevision() }
    DishTheme(darkTheme = resolveDarkTheme(themeMode)) {
        CompositionLocalProvider(
            LocalDishReduceMotion provides reduceMotion,
            LocalIsTelevision provides isTv,
        ) {
            SettingsActivityContentLeaf(viewModel = viewModel, onIntent = onIntent)
        }
    }
}

@Composable
private fun SettingsActivityContentLeaf(
    viewModel: DishSettingsViewModel,
    onIntent: (SettingsIntent) -> Unit,
) {
    val ui by viewModel.ui.collectAsStateWithLifecycle()
    SettingsScreen(
        ui = ui,
        onIntent = onIntent,
        showTitle = false,
        extraBottomPadding = STANDALONE_PILL_CLEARANCE,
    )
}

private val STANDALONE_PILL_CLEARANCE = 96.dp
