// SPDX-License-Identifier: LGPL-3.0-or-later

package com.tinkernorth.dish.ui.common

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import com.tinkernorth.dish.R
import com.tinkernorth.dish.source.notification.DishNotifications
import com.tinkernorth.dish.source.system.isTelevision

internal fun externalLinkTargetFor(isTelevision: Boolean): ExternalLinkTarget =
    if (isTelevision) ExternalLinkTarget.TV_WEB_ADDRESS else ExternalLinkTarget.BROWSER

internal fun isAllowedWebUrl(url: String): Boolean {
    val trimmed = url.trim()
    return trimmed.startsWith("https://", ignoreCase = true) ||
        trimmed.startsWith("http://", ignoreCase = true)
}

// The one place a browser intent is built. On a TV (Google TV, Android TV, Fire TV), Dish never
// opens a browser and instead routes every external link to the in-app QR and web address screen
// (D-92). On phones and tablets, ExternalLinkGuardTest pins every ACTION_VIEW under ui/ to this
// helper so a device without a browser fails with a warning instead of a crash.
fun Activity.openExternalLink(
    url: String,
    notifications: DishNotifications,
    title: String? = null,
) {
    val trimmed = url.trim()
    if (!isAllowedWebUrl(trimmed)) {
        notifications.warn(
            title = getString(R.string.error_open_url),
            body = trimmed,
            key = "external-url-failed",
        )
        return
    }
    if (externalLinkTargetFor(isTelevision()) == ExternalLinkTarget.TV_WEB_ADDRESS) {
        val resolvedTitle = title?.takeIf { it.isNotBlank() } ?: defaultWebAddressTitleFor(this, trimmed)
        DishNavigator(this).toWebAddress(title = resolvedTitle, url = trimmed)
        return
    }
    val intent =
        Intent(Intent.ACTION_VIEW, trimmed.toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { startActivity(intent) }
        .onFailure {
            notifications.warn(
                title = getString(R.string.error_open_url),
                body = trimmed,
                key = "external-url-failed",
            )
        }
}

internal fun defaultWebAddressTitleFor(
    context: Context,
    url: String,
): String =
    when {
        url == context.getString(R.string.url_privacy_policy) -> context.getString(R.string.menu_privacy_policy)
        url.contains("/releases") -> context.getString(R.string.dish_how_to_update)
        url == context.getString(R.string.url_github) -> context.getString(R.string.dish_how_to_update)
        else -> context.getString(R.string.web_address_title_fallback)
    }
