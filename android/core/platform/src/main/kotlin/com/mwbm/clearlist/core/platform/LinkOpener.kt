package com.mwbm.clearlist.core.platform

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent

/**
 * Opens an item's link in an in-app browser tab (iOS `SafariView` in a full-screen cover,
 * ViewsComponentsSafariView.swift:13-37): Custom Tabs with the page's title shown and sharing on. With no browser that
 * offers Custom Tabs it falls back to a plain `ACTION_VIEW` that only a browsable activity answers, and with none at
 * all it does nothing (the pattern of the maps link). Only an https link is opened; the link rules allow no other.
 *
 * @return whether a browser was started.
 */
public fun Context.openLink(url: String): Boolean {
    val uri = Uri.parse(url)
    if (uri.scheme != "https") return false
    return try {
        val tab =
            CustomTabsIntent
                .Builder()
                .setShowTitle(true)
                .setShareState(CustomTabsIntent.SHARE_STATE_ON)
                .build()
        // Started from a non-activity context (the app's), the tab needs its own task.
        if (this !is android.app.Activity) tab.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        tab.launchUrl(this, uri)
        true
    } catch (_: ActivityNotFoundException) {
        openInBrowser(uri)
    }
}

private fun Context.openInBrowser(uri: Uri): Boolean {
    val view =
        Intent(Intent.ACTION_VIEW, uri)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .also { if (this !is android.app.Activity) it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    return try {
        startActivity(view)
        true
    } catch (_: ActivityNotFoundException) {
        // No browser at all: nothing to open it in.
        false
    }
}

/** The Google Maps app's package, which opens a directions link when it is installed. */
public const val GOOGLE_MAPS_PACKAGE: String = "com.google.android.apps.maps"

/**
 * Opens a Google Maps directions link (holiday plan M6; iOS `TravelOpener.openGoogleMaps`, ServicesTravelOpener.swift): the Google
 * Maps app when it is installed, else the browser ([openLink]). Only an https link is opened.
 *
 * @return whether something was started.
 */
public fun Context.openGoogleMapsDirections(url: String): Boolean {
    val uri = Uri.parse(url)
    if (uri.scheme != "https") return false
    val inApp =
        Intent(Intent.ACTION_VIEW, uri)
            .setPackage(GOOGLE_MAPS_PACKAGE)
            .also { if (this !is android.app.Activity) it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    return try {
        startActivity(inApp)
        true
    } catch (_: ActivityNotFoundException) {
        openLink(url)
    }
}
