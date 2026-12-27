// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.screens

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.tinkernorth.dish.BuildConfig
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.CapabilityComposer
import com.tinkernorth.dish.core.model.Feature
import com.tinkernorth.dish.core.model.SlotCapabilities
import com.tinkernorth.dish.core.model.StreamQuickSettings
import com.tinkernorth.dish.source.controllerdb.ControllerDbStatus
import com.tinkernorth.dish.source.controllerdb.ControllerDbUpdater
import com.tinkernorth.dish.source.notification.NotificationAccess
import com.tinkernorth.dish.source.notification.NotificationAccessSource
import com.tinkernorth.dish.source.screen.PanelFacts
import com.tinkernorth.dish.source.screen.formatPanelAutoSummary
import com.tinkernorth.dish.source.store.CrashReportingStore
import com.tinkernorth.dish.source.store.DeviceNameStore
import com.tinkernorth.dish.source.store.DimTimeout
import com.tinkernorth.dish.source.store.DimTimeoutStore
import com.tinkernorth.dish.source.store.GlobalFeatureSettings
import com.tinkernorth.dish.source.store.GlobalFeatureSettingsStore
import com.tinkernorth.dish.source.store.GlobalLightBarMode
import com.tinkernorth.dish.source.store.LeaveBehavior
import com.tinkernorth.dish.source.store.LeaveBehaviorStore
import com.tinkernorth.dish.source.store.NotificationAskStore
import com.tinkernorth.dish.source.store.StreamSettingsRepository
import com.tinkernorth.dish.source.store.ThemeMode
import com.tinkernorth.dish.source.store.ThemePreferenceStore
import com.tinkernorth.dish.source.store.UsbDefaultPath
import com.tinkernorth.dish.source.store.UsbDefaultPathStore
import com.tinkernorth.dish.source.store.UsbInputPreferences
import com.tinkernorth.dish.source.system.HandheldFormFactor
import com.tinkernorth.dish.source.system.LayoutModePreference
import com.tinkernorth.dish.source.system.TileSupport
import com.tinkernorth.dish.source.system.tileSupportFor
import com.tinkernorth.dish.source.update.UpdateNoticePhase
import com.tinkernorth.dish.source.update.UpdateNoticeStatus
import com.tinkernorth.dish.source.update.UpdateNotices
import com.tinkernorth.dish.ui.common.NotificationsRoute
import com.tinkernorth.dish.ui.common.controllerDbCheckNowEnabled
import com.tinkernorth.dish.ui.common.controllerDbStatusText
import com.tinkernorth.dish.ui.donate.TIP_OFFER
import com.tinkernorth.dish.ui.donate.TipOffer
import com.tinkernorth.dish.ui.main.resolveComputeDispatcher
import com.tinkernorth.dish.ui.settings.LeaveDetail
import com.tinkernorth.dish.ui.settings.hostOf
import com.tinkernorth.dish.ui.settings.leaveBehaviorShown
import com.tinkernorth.dish.ui.settings.leaveDetailFor
import com.tinkernorth.dish.ui.settings.notificationsRowFor
import com.tinkernorth.dish.ui.update.updateStatusLine
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SettingsStores {
    val deviceName: DeviceNameStore
    val theme: ThemePreferenceStore
    val globalFeatures: GlobalFeatureSettingsStore
    val dimTimeout: DimTimeoutStore
    val leaveBehavior: LeaveBehaviorStore
    val usbDefaultPath: UsbDefaultPathStore
    val crashReporting: CrashReportingStore
    val streamSettings: StreamSettingsRepository?
    val handheldFormFactor: HandheldFormFactor?

    @Inject
    constructor(
        deviceName: DeviceNameStore,
        theme: ThemePreferenceStore,
        globalFeatures: GlobalFeatureSettingsStore,
        dimTimeout: DimTimeoutStore,
        leaveBehavior: LeaveBehaviorStore,
        usbDefaultPath: UsbDefaultPathStore,
        crashReporting: CrashReportingStore,
        streamSettings: StreamSettingsRepository,
        handheldFormFactor: HandheldFormFactor,
    ) {
        this.deviceName = deviceName
        this.theme = theme
        this.globalFeatures = globalFeatures
        this.dimTimeout = dimTimeout
        this.leaveBehavior = leaveBehavior
        this.usbDefaultPath = usbDefaultPath
        this.crashReporting = crashReporting
        this.streamSettings = streamSettings
        this.handheldFormFactor = handheldFormFactor
    }

    internal constructor(
        deviceName: DeviceNameStore,
        theme: ThemePreferenceStore,
        globalFeatures: GlobalFeatureSettingsStore,
        dimTimeout: DimTimeoutStore,
        leaveBehavior: LeaveBehaviorStore,
        usbDefaultPath: UsbDefaultPathStore,
        crashReporting: CrashReportingStore,
    ) {
        this.deviceName = deviceName
        this.theme = theme
        this.globalFeatures = globalFeatures
        this.dimTimeout = dimTimeout
        this.leaveBehavior = leaveBehavior
        this.usbDefaultPath = usbDefaultPath
        this.crashReporting = crashReporting
        this.streamSettings = null
        this.handheldFormFactor = null
    }
}

@Singleton
class SettingsPlatformServices
    @Inject
    constructor(
        val notificationAccess: NotificationAccessSource,
        val notificationAsks: NotificationAskStore,
        val updateNotices: UpdateNotices,
        val controllerDbUpdater: ControllerDbUpdater,
        val capabilityComposer: CapabilityComposer,
    )

@HiltViewModel
class DishSettingsViewModel
    internal constructor(
        @ApplicationContext private val context: Context,
        private val stores: SettingsStores,
        private val services: SettingsPlatformServices,
        computeDispatcher: CoroutineDispatcher?,
    ) : ViewModel() {
        @Inject
        constructor(
            @ApplicationContext context: Context,
            stores: SettingsStores,
            services: SettingsPlatformServices,
        ) : this(
            context = context,
            stores = stores,
            services = services,
            computeDispatcher = null,
        )

        private val notificationsRoute = MutableStateFlow(NotificationsRoute.PROMPT)
        private val cachedTileSupport: TileSupport by lazy {
            tileSupportFor(
                Build.VERSION.SDK_INT,
                context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE),
            )
        }
        private val effectiveComputeDispatcher: CoroutineDispatcher =
            computeDispatcher ?: resolveComputeDispatcher(viewModelScope)

        val themeMode: StateFlow<ThemeMode> get() = stores.theme.state
        val deviceName: StateFlow<String> get() = stores.deviceName.state
        val layoutMode: StateFlow<LayoutModePreference> =
            stores.handheldFormFactor?.state ?: MutableStateFlow(LayoutModePreference.AUTO)
        val canFloatTile: Boolean get() = cachedTileSupport.canFloat

        val ui: StateFlow<SettingsScreenUi> =
            buildUiFlow(effectiveComputeDispatcher)
                .stateIn(
                    scope = viewModelScope,
                    started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                    initialValue = emptySettingsScreenUi(),
                )

        internal fun buildUiFlow(computeDispatcher: CoroutineDispatcher = effectiveComputeDispatcher): Flow<SettingsScreenUi> {
            val prefsFlow =
                combine(
                    stores.deviceName.state,
                    stores.theme.state,
                    stores.globalFeatures.state,
                    stores.dimTimeout.state,
                    stores.leaveBehavior.state,
                    ::PrefsSlice,
                )
            val inputAndDiagFlow =
                combine(
                    stores.usbDefaultPath.state,
                    stores.crashReporting.state,
                    services.notificationAccess.state,
                    notificationsRoute,
                    ::InputAndDiagSlice,
                )
            val streamAndLayoutFlow =
                combine(
                    stores.streamSettings?.globalState ?: MutableStateFlow(StreamQuickSettings()),
                    stores.streamSettings?.panelState ?: MutableStateFlow(PanelFacts(1920, 1080, 60)),
                    layoutMode,
                    ::StreamAndLayoutSlice,
                )
            val padFeaturesFlow =
                services.capabilityComposer.state
                    .map(::anyPadFeaturesFor)
                    .distinctUntilChanged()
            val statusAndPadFlow =
                combine(
                    services.updateNotices.status,
                    services.controllerDbUpdater.status,
                    padFeaturesFlow,
                    ::StatusAndPadSlice,
                )
            return combine(
                prefsFlow,
                inputAndDiagFlow,
                streamAndLayoutFlow,
                statusAndPadFlow,
                ::buildUi,
            ).distinctUntilChanged()
                .flowOn(computeDispatcher)
        }

        internal fun refreshNotificationState(route: NotificationsRoute) {
            services.notificationAccess.refresh()
            notificationsRoute.value = route
        }

        fun setDeviceName(name: String) = stores.deviceName.setName(name)

        fun resetDeviceName() = stores.deviceName.resetToDefault()

        fun setThemeMode(mode: ThemeMode) = stores.theme.setMode(mode)

        fun setLayoutMode(mode: LayoutModePreference) {
            stores.handheldFormFactor?.setPreference(mode)
        }

        fun setGlobalStreamSettings(settings: StreamQuickSettings) {
            stores.streamSettings?.globalStore?.update(settings)
        }

        fun resetGlobalStreamSettings() {
            stores.streamSettings?.globalStore?.reset()
        }

        fun setGlobalMotion(enabled: Boolean) = stores.globalFeatures.setMotionEnabled(enabled)

        fun setGlobalRumble(enabled: Boolean) = stores.globalFeatures.setRumbleEnabled(enabled)

        fun setGlobalTouchpad(enabled: Boolean) = stores.globalFeatures.setTouchpadEnabled(enabled)

        fun setGlobalLightBar(mode: GlobalLightBarMode) = stores.globalFeatures.setLightBarMode(mode)

        fun setDimTimeout(timeout: DimTimeout) = stores.dimTimeout.setTimeout(timeout)

        fun setLeaveBehavior(behavior: LeaveBehavior) = stores.leaveBehavior.setBehavior(behavior)

        fun setUsbDefaultPath(path: UsbDefaultPath) = stores.usbDefaultPath.setDefaultPath(path)

        fun setUsbAutoClaim(autoClaim: Boolean) = stores.usbDefaultPath.setAutoClaim(autoClaim)

        fun setAppUpdateChecks(enabled: Boolean) = services.updateNotices.setChecksEnabled(enabled)

        fun checkOrDownloadUrl(): String? {
            val status = services.updateNotices.status.value
            if (status.phase == UpdateNoticePhase.Available) return status.downloadUrl
            services.updateNotices.checkNow()
            return null
        }

        fun setControllerDbChecks(enabled: Boolean) = services.controllerDbUpdater.setChecksEnabled(enabled)

        fun checkControllerDbNow() = services.controllerDbUpdater.checkNow()

        fun setCrashReporting(enabled: Boolean) = stores.crashReporting.setEnabled(enabled)

        private fun buildUi(
            prefs: PrefsSlice,
            input: InputAndDiagSlice,
            streamAndLayout: StreamAndLayoutSlice,
            statusAndPad: StatusAndPadSlice,
        ): SettingsScreenUi {
            val updateStatus = statusAndPad.updateStatus
            val dbStatus = statusAndPad.dbStatus
            val padFeatures = statusAndPad.padFeatures
            val tile = cachedTileSupport
            val shownLeave = leaveBehaviorShown(prefs.leaveBehavior, tile)
            val notifRow = notificationsRowFor(input.notificationAccess, input.notificationsRoute)
            val updateLine = updateStatusLine(updateStatus)
            val updateBody =
                updateLine.versionArg?.let { context.getString(updateLine.body, it) } ?: context.getString(updateLine.body)
            val ask = TIP_OFFER as? TipOffer.Ask
            val panel = streamAndLayout.panel
            val autoDisplaySummary = formatAutoDisplaySummary(panel)
            return SettingsScreenUi(
                deviceName = prefs.deviceName,
                defaultDeviceName = stores.deviceName.defaultName,
                themeMode = prefs.themeMode,
                layoutMode = streamAndLayout.layoutMode,
                globalStreamSettings = streamAndLayout.globalStreamSettings,
                autoDisplaySummary = autoDisplaySummary,
                localStreamCapabilities = localCapabilitiesFor(panel),
                globalFeatures = prefs.globalFeatures,
                anyPadHasMotion = padFeatures.motion,
                anyPadHasRumble = padFeatures.rumble,
                anyPadHasTouchpad = padFeatures.touchpad,
                anyPadHasLightBar = padFeatures.lightBar,
                dimTimeout = prefs.dimTimeout,
                leaveBehavior = shownLeave,
                canFloatTile = tile.canFloat,
                leaveDetailText = leaveDetailText(leaveDetailFor(shownLeave, tile)),
                usbPreferences = input.usb,
                appUpdatesSupported = services.updateNotices.supported,
                appUpdateChecksEnabled = updateStatus.checksEnabled,
                appUpdateTitle = context.getString(updateLine.title),
                appUpdateBody = updateBody,
                appUpdateActionable = updateLine.actionable,
                controllerDbChecksEnabled = dbStatus.checksEnabled,
                controllerDbStatusText = context.controllerDbStatusText(dbStatus, System.currentTimeMillis()),
                controllerDbCheckActionable = controllerDbCheckNowEnabled(dbStatus),
                notificationsStateText = context.getString(notifRow.stateRes),
                notificationsActionText = context.getString(notifRow.actionRes),
                crashReportingEnabled = input.crashReporting,
                privacyPolicyHost = hostOf(context.getString(R.string.url_privacy_policy)),
                versionText = "${BuildConfig.VERSION_NAME} · build ${BuildConfig.VERSION_CODE}",
                supportDishBody = ask?.let { context.getString(it.settingsBody) },
                canRequestQuickSettingsTile = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
            )
        }

        private fun formatAutoDisplaySummary(panel: PanelFacts): String =
            context.getString(
                R.string.dish_auto_resolved_s,
                formatPanelAutoSummary(
                    panel = panel,
                    hdr10Label = context.getString(R.string.dish_hdr10),
                    sdrLabel = context.getString(R.string.dish_sdr),
                ),
            )

        private fun localCapabilitiesFor(panel: PanelFacts): StreamCapabilitiesUi =
            stores.streamSettings?.let { repo ->
                localDeviceStreamCapabilities(panel, repo.currentDecoders(panel))
            } ?: StreamCapabilitiesUi(
                hdrSupported = panel.hdr10,
                chroma444Supported = false,
                pyrowaveSupported = false,
                supportedRefreshPresetsHz = refreshPresetsForPanel(panel.refreshHz, panel.supportedRefreshRatesHz),
            )

        private fun anyPadFeaturesFor(caps: Map<String, SlotCapabilities>): AnyPadFeatureFlags =
            AnyPadFeatureFlags(
                motion = caps.values.any { it.inputOk(Feature.MOTION) },
                rumble = caps.values.any { it.inputOk(Feature.RUMBLE) },
                touchpad = caps.values.any { it.inputOk(Feature.TOUCHPAD) },
                lightBar = caps.values.any { it.inputOk(Feature.LIGHTBAR) },
            )

        private fun leaveDetailText(detail: LeaveDetail): String =
            when (detail) {
                is LeaveDetail.Plain -> context.getString(detail.textRes)
                is LeaveDetail.WithMinutes -> context.resources.getQuantityString(detail.textRes, detail.minutes, detail.minutes)
            }

        private data class AnyPadFeatureFlags(
            val motion: Boolean,
            val rumble: Boolean,
            val touchpad: Boolean,
            val lightBar: Boolean,
        )

        private data class PrefsSlice(
            val deviceName: String,
            val themeMode: ThemeMode,
            val globalFeatures: GlobalFeatureSettings,
            val dimTimeout: DimTimeout,
            val leaveBehavior: LeaveBehavior,
        )

        private data class InputAndDiagSlice(
            val usb: UsbInputPreferences,
            val crashReporting: Boolean,
            val notificationAccess: NotificationAccess,
            val notificationsRoute: NotificationsRoute,
        )

        private data class StreamAndLayoutSlice(
            val globalStreamSettings: StreamQuickSettings,
            val panel: PanelFacts,
            val layoutMode: LayoutModePreference,
        )

        private data class StatusAndPadSlice(
            val updateStatus: UpdateNoticeStatus,
            val dbStatus: ControllerDbStatus,
            val padFeatures: AnyPadFeatureFlags,
        )

        private companion object {
            const val STOP_TIMEOUT_MS = 5_000L
        }
    }

private fun emptySettingsScreenUi(): SettingsScreenUi =
    SettingsScreenUi(
        deviceName = "",
        defaultDeviceName = "",
        themeMode = ThemeMode.SYSTEM,
        globalFeatures = GlobalFeatureSettings(),
        anyPadHasMotion = false,
        anyPadHasRumble = false,
        anyPadHasTouchpad = false,
        anyPadHasLightBar = false,
        dimTimeout = DimTimeoutStore.DEFAULT,
        leaveBehavior = LeaveBehavior.BACKGROUND,
        canFloatTile = false,
        leaveDetailText = "",
        usbPreferences = UsbInputPreferences(),
        appUpdatesSupported = false,
        appUpdateChecksEnabled = false,
        appUpdateTitle = "",
        appUpdateBody = "",
        appUpdateActionable = false,
        controllerDbChecksEnabled = false,
        controllerDbStatusText = "",
        controllerDbCheckActionable = false,
        notificationsStateText = "",
        notificationsActionText = "",
        crashReportingEnabled = false,
        privacyPolicyHost = "",
        versionText = "",
        supportDishBody = null,
        canRequestQuickSettingsTile = false,
    )
