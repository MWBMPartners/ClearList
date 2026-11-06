package com.mwbm.clearlist

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager

/**
 * The launcher icon that goes with the chosen style (iOS alternate app icons, `StyleStore.applyAppIcon`). The manifest
 * has one launcher alias per style with Native's enabled; this enables the one for [styleRaw] and disables the rest.
 * Called when the app leaves the screen, since some launchers close the app when its icon changes.
 */
object LauncherIcon {
    private val STYLES = listOf("native", "ledger", "tint", "soft", "compact")

    fun apply(
        context: Context,
        styleRaw: String,
    ) {
        val chosen = if (styleRaw in STYLES) styleRaw else "native"
        val packages = context.packageManager

        fun alias(style: String) = ComponentName(context.packageName, "$BASE.launcher.${style.replaceFirstChar(Char::uppercase)}")

        fun set(
            style: String,
            state: Int,
        ) {
            val name = alias(style)
            if (packages.getComponentEnabledSetting(name) != state) packages.setComponentEnabledSetting(name, state, PackageManager.DONT_KILL_APP)
        }
        // The new icon first, so the app is never without a launcher entry.
        set(chosen, PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
        STYLES.filter { it != chosen }.forEach { set(it, PackageManager.COMPONENT_ENABLED_STATE_DISABLED) }
    }

    private const val BASE = "com.mwbm.clearlist"
}
