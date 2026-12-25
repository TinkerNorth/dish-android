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
import com.tinkernorth.dish.ui.screens.SettingsScreen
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
        if (handlePreferenceIntent(intent)) return
        handleNavigationIntent(intent)
    }

    private fun handlePreferenceIntent(intent: SettingsIntent): Boolean {
        when (intent) {
            is SettingsIntent.SetDeviceName -> viewModel.setDeviceName(intent.name)
            SettingsIntent.ResetDeviceName -> viewModel.resetDeviceName()
            is SettingsIntent.SetThemeMode -> viewModel.setThemeMode(intent.mode)
            is SettingsIntent.SetGlobalMotion -> viewModel.setGlobalMotion(intent.enabled)
            is SettingsIntent.SetGlobalRumble -> viewModel.setGlobalRumble(intent.enabled)
            is SettingsIntent.SetGlobalTouchpad -> viewModel.setGlobalTouchpad(intent.enabled)
            is SettingsIntent.SetGlobalLightBar -> viewModel.setGlobalLightBar(intent.mode)
            is SettingsIntent.SetDimTimeout -> viewModel.setDimTimeout(intent.timeout)
            is SettingsIntent.SetLeaveBehavior -> viewModel.setLeaveBehavior(intent.behavior)
            is SettingsIntent.SetUsbDefaultPath -> viewModel.setUsbDefaultPath(intent.path)
            is SettingsIntent.SetUsbAutoClaim -> viewModel.setUsbAutoClaim(intent.autoClaim)
            else -> return false
        }
        return true
    }

    private fun handleNavigationIntent(intent: SettingsIntent) {
        when (intent) {
            is SettingsIntent.SetAppUpdateChecks -> viewModel.setAppUpdateChecks(intent.enabled)
            SettingsIntent.CheckOrDownloadAppUpdate -> viewModel.checkOrDownloadUrl()?.let(::openExternalUrl)
            is SettingsIntent.SetControllerDbChecks -> viewModel.setControllerDbChecks(intent.enabled)
            SettingsIntent.CheckControllerDbNow -> viewModel.checkControllerDbNow()
            SettingsIntent.OpenSetupWizard -> nav.toSetupInput()
            SettingsIntent.OpenHelp -> nav.toHelp()
            SettingsIntent.RequestAddQuickSettingsTile -> requestAddDishQuickSettingsTile(this)
            SettingsIntent.TurnOnNotifications -> notificationsAsk.turnOn()
            SettingsIntent.OpenDiagnostics -> nav.toDiagnostics()
            is SettingsIntent.SetCrashReporting -> viewModel.setCrashReporting(intent.enabled)
            SettingsIntent.OpenPrivacyPolicy ->
                openExternalUrl(getString(R.string.url_privacy_policy), getString(R.string.menu_privacy_policy))
            SettingsIntent.OpenLicenses -> nav.toLicenses()
            SettingsIntent.OpenSupportDish -> nav.toDonate()
            else -> Unit
        }
    }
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
