package com.mwbm.clearlist.core.platform

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * The app opened as its launcher icon opens it, but at the Activity itself rather than the launcher alias. The app
 * enables one alias per style and disables the others (`LauncherIcon`), so an intent a notice or a widget keeps must
 * not name an alias that may be off by the time it's tapped.
 */
public object AppEntry {
    public fun launchIntent(context: Context): Intent? {
        val packages = context.packageManager
        val launch = packages.getLaunchIntentForPackage(context.packageName) ?: return null
        val alias = launch.component ?: return launch
        // The Int-flags overload: deprecated from API 33 but still supported, and the one Robolectric implements.
        val target =
            try {
                @Suppress("DEPRECATION")
                packages.getActivityInfo(alias, 0).targetActivity
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
        return if (target == null) launch else launch.setComponent(ComponentName(alias.packageName, target))
    }
}
