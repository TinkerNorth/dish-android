// SPDX-License-Identifier: LGPL-3.0-or-later
// Copyright (C) 2026 Dish contributors.

package com.tinkernorth.dish.ui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.tinkernorth.dish.R
import com.tinkernorth.dish.composer.ConnectionCoordinator
import com.tinkernorth.dish.composer.PlayComposer
import com.tinkernorth.dish.composer.StreamingService
import com.tinkernorth.dish.composer.streamingButtonIntent
import com.tinkernorth.dish.source.notification.dishDeepLinkIntent
import com.tinkernorth.dish.source.store.SatelliteHostFeaturesStore
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lightweight native Android home-screen widget (0 extra dependencies, `updatePeriodMillis = 0`).
 * Renders responsive 2×1 compact and 4×1 wide layouts styled with `dish_tokens.xml` DayNight
 * colors and exits immediately when no Dish widget is placed.
 */
@AndroidEntryPoint
class DishWidgetProvider : AppWidgetProvider() {
    @Inject lateinit var widgetUpdater: DishWidgetUpdater

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        if (appWidgetIds.isEmpty()) return
        widgetUpdater.updateWidgets(appWidgetManager, appWidgetIds)
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle,
    ) {
        widgetUpdater.updateSingleWidget(appWidgetManager, appWidgetId, newOptions)
    }
}

/**
 * Event-driven widget publisher observing session state and pushing [RemoteViews] strictly when
 * at least one Dish widget is placed on the launcher.
 */
@Singleton
class DishWidgetUpdater
    @Inject
    constructor(
        @param:ApplicationContext private val context: Context,
        private val play: PlayComposer,
        private val hub: ConnectionCoordinator,
        private val hostFeatures: SatelliteHostFeaturesStore,
        private val scope: CoroutineScope,
    ) {
        fun start() {
            scope.launch {
                combine(
                    play.state,
                    hub.bindings,
                    hub.connections,
                    hostFeatures.state,
                    ::dishWidgetStateFor,
                ).distinctUntilChanged()
                    .collect(::pushToPlacedWidgets)
            }
        }

        fun updateWidgets(
            manager: AppWidgetManager,
            widgetIds: IntArray,
        ) {
            if (widgetIds.isEmpty()) return
            pushStateToWidgets(manager, widgetIds, currentState())
        }

        fun updateSingleWidget(
            manager: AppWidgetManager,
            widgetId: Int,
            options: Bundle,
        ) {
            manager.updateAppWidget(widgetId, buildRemoteViews(currentState(), options))
        }

        private fun currentState(): DishWidgetState =
            dishWidgetStateFor(
                playState = play.state.value,
                bindings = hub.bindings.value,
                connections = hub.connections.value,
                features = hostFeatures.state.value,
            )

        private fun pushToPlacedWidgets(state: DishWidgetState) {
            val manager = AppWidgetManager.getInstance(context)
            val component = ComponentName(context, DishWidgetProvider::class.java)
            val ids = manager.getAppWidgetIds(component)
            if (ids.isEmpty()) return
            pushStateToWidgets(manager, ids, state)
        }

        private fun pushStateToWidgets(
            manager: AppWidgetManager,
            widgetIds: IntArray,
            state: DishWidgetState,
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                manager.updateAppWidget(widgetIds, buildResponsiveViews(state))
                return
            }
            for (widgetId in widgetIds) {
                val options = manager.getAppWidgetOptions(widgetId)
                manager.updateAppWidget(widgetId, buildRemoteViews(state, options))
            }
        }

        private fun buildRemoteViews(
            state: DishWidgetState,
            options: Bundle,
        ): RemoteViews {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                return buildResponsiveViews(state)
            }
            val minWidthDp = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, COMPACT_WIDTH_DP.toInt())
            return when (widgetSizeClassFor(minWidthDp)) {
                DishWidgetSizeClass.WIDE -> buildWideViews(state)
                DishWidgetSizeClass.COMPACT -> buildCompactViews(state)
            }
        }

        @RequiresApi(Build.VERSION_CODES.S)
        private fun buildResponsiveViews(state: DishWidgetState): RemoteViews =
            RemoteViews(
                mapOf(
                    SizeF(COMPACT_WIDTH_DP, WIDGET_HEIGHT_DP) to buildCompactViews(state),
                    SizeF(WIDGET_WIDE_MIN_WIDTH_DP.toFloat(), WIDGET_HEIGHT_DP) to buildWideViews(state),
                ),
            )

        private fun buildCompactViews(state: DishWidgetState): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_dish_compact)
            bindCommonHeader(views, state)
            views.setOnClickPendingIntent(R.id.widgetRoot, deepLinkPendingIntent("dish://home", REQ_OPEN_HOME))
            if (state.mode == DishWidgetMode.STREAMING) {
                views.setTextViewText(R.id.widgetPrimaryAction, context.getString(R.string.streaming_notification_stop))
                views.setOnClickPendingIntent(
                    R.id.widgetPrimaryAction,
                    streamingButtonIntent(context, StreamingService.ACTION_STOP_ALL, REQ_STOP_ALL),
                )
            } else {
                views.setTextViewText(R.id.widgetPrimaryAction, context.getString(R.string.dish_open))
                views.setOnClickPendingIntent(R.id.widgetPrimaryAction, deepLinkPendingIntent("dish://home", REQ_OPEN_HOME))
            }
            return views
        }

        private fun buildWideViews(state: DishWidgetState): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_dish_wide)
            bindCommonHeader(views, state)
            views.setOnClickPendingIntent(R.id.widgetRoot, deepLinkPendingIntent("dish://home", REQ_OPEN_HOME))
            if (state.mode == DishWidgetMode.STREAMING) {
                if (state.canOpenMouse) {
                    views.setViewVisibility(R.id.widgetSecondaryAction, View.VISIBLE)
                    views.setTextViewText(R.id.widgetSecondaryAction, context.getString(R.string.dish_open_mouse))
                    val mouseUri =
                        state.mouseConnectionId?.let { "dish://play/mouse?pc=${Uri.encode(it)}" } ?: "dish://play/mouse"
                    views.setOnClickPendingIntent(R.id.widgetSecondaryAction, deepLinkPendingIntent(mouseUri, REQ_OPEN_MOUSE))
                } else {
                    views.setViewVisibility(R.id.widgetSecondaryAction, View.GONE)
                }
                views.setTextViewText(R.id.widgetPrimaryAction, context.getString(R.string.streaming_notification_stop))
                views.setOnClickPendingIntent(
                    R.id.widgetPrimaryAction,
                    streamingButtonIntent(context, StreamingService.ACTION_STOP_ALL, REQ_STOP_ALL),
                )
            } else {
                views.setViewVisibility(R.id.widgetSecondaryAction, View.VISIBLE)
                views.setTextViewText(R.id.widgetSecondaryAction, context.getString(R.string.nav_connections))
                views.setOnClickPendingIntent(
                    R.id.widgetSecondaryAction,
                    deepLinkPendingIntent("dish://connections", REQ_OPEN_CONNECTIONS),
                )
                views.setTextViewText(R.id.widgetPrimaryAction, context.getString(R.string.nav_controllers))
                views.setOnClickPendingIntent(
                    R.id.widgetPrimaryAction,
                    deepLinkPendingIntent("dish://controllers", REQ_OPEN_CONTROLLERS),
                )
            }
            return views
        }

        private fun bindCommonHeader(
            views: RemoteViews,
            state: DishWidgetState,
        ) {
            val title =
                when (state.mode) {
                    DishWidgetMode.STREAMING -> state.hostName ?: context.getString(R.string.dish_streaming)
                    DishWidgetMode.READY -> state.hostName ?: context.getString(R.string.dish_ready)
                    DishWidgetMode.IDLE -> context.getString(R.string.app_name)
                }
            val subtitle =
                when (state.mode) {
                    DishWidgetMode.STREAMING ->
                        context.resources.getQuantityString(R.plurals.dish_n_pads, state.padCount, state.padCount)
                    DishWidgetMode.READY -> context.getString(R.string.dish_ready)
                    DishWidgetMode.IDLE -> context.getString(R.string.widget_dish_idle_subtitle)
                }
            val dotColorRes =
                when (state.mode) {
                    DishWidgetMode.STREAMING -> R.color.dish_success
                    DishWidgetMode.READY -> R.color.dish_primary
                    DishWidgetMode.IDLE -> R.color.dish_muted
                }
            views.setTextViewText(R.id.widgetTitle, title)
            views.setTextViewText(R.id.widgetSubtitle, subtitle)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                views.setColorStateList(R.id.widgetStatusDot, "setImageTintList", dotColorRes)
            } else {
                views.setInt(R.id.widgetStatusDot, "setColorFilter", ContextCompat.getColor(context, dotColorRes))
            }
        }

        private fun deepLinkPendingIntent(
            uriString: String,
            requestCode: Int,
        ): PendingIntent =
            PendingIntent.getActivity(
                context,
                requestCode,
                dishDeepLinkIntent(context, uriString),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        private companion object {
            const val COMPACT_WIDTH_DP = 110f
            const val WIDGET_HEIGHT_DP = 56f
            const val REQ_OPEN_HOME = 2001
            const val REQ_OPEN_CONTROLLERS = 2002
            const val REQ_OPEN_CONNECTIONS = 2003
            const val REQ_OPEN_MOUSE = 2004
            const val REQ_STOP_ALL = 2005
        }
    }
