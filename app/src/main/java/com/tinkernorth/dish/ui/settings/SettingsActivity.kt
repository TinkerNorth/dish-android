// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.settings

import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.view.View
import androidx.core.view.isVisible
import com.tinkernorth.dish.BuildConfig
import com.tinkernorth.dish.R
import com.tinkernorth.dish.databinding.ActivitySettingsBinding
import com.tinkernorth.dish.source.controllerdb.ControllerDbStatus
import com.tinkernorth.dish.source.controllerdb.ControllerDbUpdater
import com.tinkernorth.dish.source.notification.NotificationAccessSource
import com.tinkernorth.dish.source.store.CrashReportingStore
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.store.LeaveBehaviorStore
import com.tinkernorth.dish.source.store.NotificationAskStore
import com.tinkernorth.dish.source.store.PadTitleBarStore
import com.tinkernorth.dish.source.store.ThemeMode
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.source.system.TileSupport
import com.tinkernorth.dish.source.system.tileSupportFor
import com.tinkernorth.dish.source.update.UpdateNoticePhase
import com.tinkernorth.dish.source.update.UpdateNoticeStatus
import com.tinkernorth.dish.source.update.UpdateNotices
import com.tinkernorth.dish.ui.common.BaseGamepadHostActivity
import com.tinkernorth.dish.ui.common.DishNavigator
import com.tinkernorth.dish.ui.common.NotificationsAsk
import com.tinkernorth.dish.ui.common.NotificationsAsks
import com.tinkernorth.dish.ui.common.controllerDbCheckNowEnabled
import com.tinkernorth.dish.ui.common.controllerDbStatusText
import com.tinkernorth.dish.ui.common.observeWhileStarted
import com.tinkernorth.dish.ui.common.setupDishToolbar
import com.tinkernorth.dish.ui.donate.attachDonatePill
import com.tinkernorth.dish.ui.donate.bindDonateSettingsCard
import com.tinkernorth.dish.ui.update.updateStatusLine
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.combine
import javax.inject.Inject

@AndroidEntryPoint
class SettingsActivity : BaseGamepadHostActivity() {
    @Inject lateinit var crashReportingStore: CrashReportingStore

    @Inject lateinit var themePreferenceStore: ThemePreferenceStore

    @Inject lateinit var leaveBehaviorStore: LeaveBehaviorStore

    @Inject lateinit var padTitleBar: PadTitleBarStore

    @Inject lateinit var notificationAccess: NotificationAccessSource

    @Inject lateinit var notificationAsks: NotificationAskStore

    @Inject lateinit var notificationsAsks: NotificationsAsks

    @Inject lateinit var updateNotices: UpdateNotices

    @Inject lateinit var controllerDbUpdater: ControllerDbUpdater

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var notificationsAsk: NotificationsAsk
    private val nav by lazy { DishNavigator(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        notificationsAsk = notificationsAsks.register(this)
        binding = setScaffoldContent(ActivitySettingsBinding::inflate)
        setupDishToolbar(binding.toolbar)
        attachDonatePill()

        bindSectionLabels()
        bindSetupSection()
        bindAppearanceSection()
        bindPadSection()
        bindLeaveSection()
        bindNotificationsSection()
        bindDiagnosticsSection()
        bindAboutSection()
        bindDonateSettingsCard()
        bindCrashReportingSwitch()
        bindUpdateSection()
        bindControllerDbSection()
        binding.tvVersion.text = formatVersion()
    }

    private fun bindSectionLabels() {
        binding.sectionSetup.labelSection.setText(R.string.settings_section_setup)
        binding.sectionLeave.labelSection.setText(R.string.settings_section_leave)
        binding.sectionNotifications.labelSection.setText(R.string.settings_section_notifications)
        binding.sectionDiagnostics.labelSection.setText(R.string.settings_section_diagnostics)
        binding.sectionAbout.labelSection.setText(R.string.settings_section_about)
    }

    private fun bindSetupSection() {
        binding.cardRowSetupWizard.cardRowIcon.setImageResource(R.drawable.ic_route)
        binding.cardRowSetupWizard.cardRowTitle.setText(R.string.settings_setup_wizard_title)
        binding.cardRowSetupWizard.cardRowSubtitle.setText(R.string.settings_setup_wizard_body)
        binding.cardSetupWizard.setOnClickListener { nav.toSetupInput() }

        binding.cardRowHelp.cardRowIcon.setImageResource(R.drawable.ic_help)
        binding.cardRowHelp.cardRowTitle.setText(R.string.settings_help_title)
        binding.cardRowHelp.cardRowSubtitle.setText(R.string.settings_help_body)
        binding.cardHelp.setOnClickListener { nav.toHelp() }
    }

    private fun bindAppearanceSection() {
        val section = binding.appearanceSection
        section.sectionAppearance.labelSection.setText(R.string.settings_section_appearance)
        section.cardRowAppearance.cardRowIcon.setImageResource(R.drawable.ic_contrast)
        section.cardRowAppearance.cardRowTitle.setText(R.string.settings_appearance_title)
        section.cardRowAppearance.cardRowSubtitle.setText(R.string.settings_appearance_body)
        chooseChip(themePreferenceStore.state.value)
        section.chipGroupTheme.setOnCheckedStateChangeListener { _, checkedIds -> onThemeChipsChanged(checkedIds) }
    }

    private fun onThemeChipsChanged(checkedIds: List<Int>) {
        // selectionRequired guarantees one id, but a configuration-change rebind can briefly
        // observe an empty selection. Guard rather than crash.
        val mode = themeModeForChip(checkedIds.firstOrNull()) ?: return
        val alreadyChosen = mode == themePreferenceStore.state.value
        if (alreadyChosen) return
        themePreferenceStore.setMode(mode)
    }

    // The title bar switch is the way back once the pad's own menu has hidden the bar.
    private fun bindPadSection() {
        val section = binding.padSection
        section.sectionPad.labelSection.setText(R.string.settings_section_pad)
        section.cardRowPadTitleBar.cardRowIcon.setImageResource(R.drawable.ic_gamepad_virtual)
        section.cardRowPadTitleBar.cardRowTitle.setText(R.string.settings_pad_title_bar_title)
        section.cardRowPadTitleBar.cardRowSubtitle.setText(R.string.settings_pad_title_bar_body)
        // Observe-then-bind, as the crash reporting switch does.
        observeWhileStarted(padTitleBar.state) { shown -> showPadTitleBarShown(shown) }
        section.switchPadTitleBar.setOnCheckedChangeListener { _, isChecked -> padTitleBar.setShown(isChecked) }

        section.cardRowPadArrange.cardRowIcon.setImageResource(R.drawable.ic_tune)
        section.cardRowPadArrange.cardRowTitle.setText(R.string.pad_arrange_title)
        section.cardRowPadArrange.cardRowSubtitle.setText(R.string.settings_pad_arrange_body)
        section.cardPadArrange.setOnClickListener { nav.toPadArrange() }
    }

    private fun showPadTitleBarShown(shown: Boolean) {
        val switch = binding.padSection.switchPadTitleBar
        val alreadyShowing = switch.isChecked == shown
        if (alreadyShowing) return
        switch.isChecked = shown
    }

    private fun bindLeaveSection() {
        binding.cardRowLeave.cardRowIcon.setImageResource(R.drawable.ic_float_tile)
        binding.cardRowLeave.cardRowTitle.setText(R.string.settings_leave_title)
        binding.cardRowLeave.cardRowSubtitle.setText(R.string.settings_leave_body)
        binding.chipLeaveTile.visibility = if (tileSupport().canFloat) View.VISIBLE else View.GONE
        showLeaveBehavior(chosenLeaveBehavior())
        binding.chipGroupLeave.setOnCheckedStateChangeListener { _, checkedIds -> onLeaveChipsChanged(checkedIds) }
    }

    private fun bindNotificationsSection() {
        val row = binding.cardNotifications.cardRowNotifications
        row.cardRowIcon.setImageResource(R.drawable.ic_notifications)
        row.cardRowTitle.setText(R.string.settings_notifications_title)
        row.cardRowSubtitle.setText(R.string.settings_notifications_body)
        binding.cardNotifications.btnNotifications.setOnClickListener { notificationsAsk.turnOn() }
        observeWhileStarted(combine(notificationAccess.state, notificationAsks.state, ::Pair)) { showNotifications() }
    }

    // Android's answer to a refused prompt shows only in whether it still offers a rationale, so the
    // card is read again whenever the screen comes back as well as when a switch moves.
    private fun showNotifications() {
        val row = notificationsRowFor(notificationAccess.state.value, notificationsAsk.routeNow())
        val card = binding.cardNotifications
        card.tvNotificationsState.setText(row.stateRes)
        card.btnNotifications.setText(row.actionRes)
    }

    // The way back from Android's settings: what a person switched there is read at once, not
    // when the process next notices.
    override fun onResume() {
        super.onResume()
        notificationAccess.refresh()
        showNotifications()
    }

    private fun chosenLeaveBehavior(): LeaveBehavior = leaveBehaviorShown(leaveBehaviorStore.state.value, tileSupport())

    private fun tileSupport(): TileSupport =
        tileSupportFor(Build.VERSION.SDK_INT, packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE))

    private fun showLeaveBehavior(behavior: LeaveBehavior) {
        binding.chipGroupLeave.check(chipForLeaveBehavior(behavior))
        binding.tvLeaveDetail.text = leaveDetailText(leaveDetailFor(behavior, tileSupport()))
    }

    private fun leaveDetailText(detail: LeaveDetail): String =
        when (detail) {
            is LeaveDetail.Plain -> getString(detail.textRes)
            is LeaveDetail.WithMinutes -> resources.getQuantityString(detail.textRes, detail.minutes, detail.minutes)
        }

    private fun onLeaveChipsChanged(checkedIds: List<Int>) {
        val behavior = leaveBehaviorForChip(checkedIds.firstOrNull()) ?: return
        val alreadyShown = behavior == leaveBehaviorShown(leaveBehaviorStore.state.value, tileSupport())
        if (alreadyShown) return
        leaveBehaviorStore.setBehavior(behavior)
        showLeaveBehavior(behavior)
    }

    private fun bindDiagnosticsSection() {
        binding.cardRowDiagnostics.cardRowIcon.setImageResource(R.drawable.ic_bug)
        binding.cardRowDiagnostics.cardRowTitle.setText(R.string.settings_diagnostics_title)
        binding.cardRowDiagnostics.cardRowSubtitle.setText(R.string.settings_diagnostics_body)
        binding.cardDiagnostics.setOnClickListener { nav.toDiagnostics() }

        binding.cardRowCrash.cardRowIcon.setImageResource(R.drawable.ic_bug)
        binding.cardRowCrash.cardRowTitle.setText(R.string.settings_crash_reporting_title)
        binding.cardRowCrash.cardRowSubtitle.setText(R.string.settings_crash_reporting_body)
    }

    private fun bindAboutSection() {
        binding.cardRowPrivacy.cardRowIcon.setImageResource(R.drawable.ic_shield)
        binding.cardRowPrivacy.cardRowTitle.setText(R.string.menu_privacy_policy)
        binding.cardRowPrivacy.cardRowSubtitle.apply {
            setTextAppearance(R.style.TextAppearance_Dish_Body_Mono)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        binding.cardRowPrivacy.cardRowSubtitle.text = privacyPolicyHost()
        binding.cardPrivacyPolicy.setOnClickListener { openExternalUrl(getString(R.string.url_privacy_policy)) }

        binding.cardRowOpenSourceLicenses.cardRowIcon.setImageResource(R.drawable.ic_license)
        binding.cardRowOpenSourceLicenses.cardRowTitle.setText(R.string.settings_open_source_licenses_title)
        binding.cardRowOpenSourceLicenses.cardRowSubtitle.setText(R.string.settings_open_source_licenses_body)
        binding.cardOpenSourceLicenses.setOnClickListener { nav.toLicenses() }
    }

    private fun privacyPolicyHost(): String = hostOf(getString(R.string.url_privacy_policy))

    private fun bindCrashReportingSwitch() {
        // Observe-then-bind: opposite order would re-write the persisted preference on the first frame.
        observeWhileStarted(crashReportingStore.state) { enabled -> showCrashReportingEnabled(enabled) }
        binding.switchCrashReporting.setOnCheckedChangeListener { _, isChecked ->
            crashReportingStore.setEnabled(isChecked)
        }
    }

    private fun showCrashReportingEnabled(enabled: Boolean) {
        val alreadyShowing = binding.switchCrashReporting.isChecked == enabled
        if (alreadyShowing) return
        binding.switchCrashReporting.isChecked = enabled
    }

    // GitHub build only: the switch mirrors the store the same observe-then-bind
    // way as crash reporting, and the second row is a button whose text follows
    // the coordinator's status (check now, or open the download on offer).
    private fun bindUpdateSection() {
        binding.groupUpdates.isVisible = updateNotices.supported
        if (!updateNotices.supported) return
        bindUpdateRowLabels()
        observeUpdateStatus()
        binding.switchUpdateChecks.setOnCheckedChangeListener { _, isChecked ->
            updateNotices.setChecksEnabled(isChecked)
        }
    }

    private fun bindUpdateRowLabels() {
        binding.sectionUpdates.labelSection.setText(R.string.settings_section_updates)
        binding.cardRowUpdateChecks.cardRowIcon.setImageResource(R.drawable.ic_refresh)
        binding.cardRowUpdateChecks.cardRowTitle.setText(R.string.settings_update_checks_title)
        binding.cardRowUpdateChecks.cardRowSubtitle.setText(R.string.settings_update_checks_body)
        binding.cardRowUpdateCheckNow.cardRowIcon.setImageResource(R.drawable.ic_arrow_upward)
    }

    private fun observeUpdateStatus() {
        observeWhileStarted(updateNotices.status) { status -> showUpdateStatus(status) }
    }

    private fun showUpdateStatus(status: UpdateNoticeStatus) {
        showUpdateChecksEnabled(status.checksEnabled)
        val line = updateStatusLine(status)
        binding.cardRowUpdateCheckNow.cardRowTitle.setText(line.title)
        binding.cardRowUpdateCheckNow.cardRowSubtitle.text =
            line.versionArg?.let { getString(line.body, it) } ?: getString(line.body)
        binding.cardUpdateCheckNow.isEnabled = line.actionable
        binding.cardUpdateCheckNow.setOnClickListener { onUpdateRowTapped(status) }
    }

    private fun showUpdateChecksEnabled(enabled: Boolean) {
        val alreadyShowing = binding.switchUpdateChecks.isChecked == enabled
        if (alreadyShowing) return
        binding.switchUpdateChecks.isChecked = enabled
    }

    // The same row is the download link once there is something to download.
    private fun onUpdateRowTapped(status: UpdateNoticeStatus) {
        val hasAnUpdate = status.phase == UpdateNoticePhase.Available
        if (hasAnUpdate) {
            openExternalUrl(status.downloadUrl)
            return
        }
        updateNotices.checkNow()
    }

    // Every flavour: the switch mirrors the store the observe-then-bind way, and "Check now" runs
    // one check while the switch is on.
    private fun bindControllerDbSection() {
        binding.sectionControllerDb.labelSection.setText(R.string.settings_section_controller_db)
        binding.cardRowControllerDbChecks.cardRowIcon.setImageResource(R.drawable.ic_refresh)
        binding.cardRowControllerDbChecks.cardRowTitle.setText(R.string.settings_controller_db_checks_title)
        binding.cardRowControllerDbChecks.cardRowSubtitle.setText(R.string.settings_controller_db_checks_body)
        binding.cardRowControllerDbCheckNow.cardRowIcon.setImageResource(R.drawable.ic_arrow_upward)
        binding.cardRowControllerDbCheckNow.cardRowTitle.setText(R.string.settings_controller_db_check_now_title)
        observeWhileStarted(controllerDbUpdater.status) { status -> showControllerDbStatus(status) }
        binding.switchControllerDbChecks.setOnCheckedChangeListener { _, isChecked ->
            controllerDbUpdater.setChecksEnabled(isChecked)
        }
        binding.cardControllerDbCheckNow.setOnClickListener { controllerDbUpdater.checkNow() }
    }

    private fun showControllerDbStatus(status: ControllerDbStatus) {
        val alreadyShowing = binding.switchControllerDbChecks.isChecked == status.checksEnabled
        if (!alreadyShowing) binding.switchControllerDbChecks.isChecked = status.checksEnabled
        binding.cardRowControllerDbCheckNow.cardRowSubtitle.text = controllerDbStatusText(status, System.currentTimeMillis())
        binding.cardControllerDbCheckNow.isEnabled = controllerDbCheckNowEnabled(status)
    }

    private fun chooseChip(mode: ThemeMode) {
        binding.appearanceSection.chipGroupTheme.check(chipForThemeMode(mode))
    }

    private fun formatVersion(): String = "${BuildConfig.VERSION_NAME} · build ${BuildConfig.VERSION_CODE}"
}
