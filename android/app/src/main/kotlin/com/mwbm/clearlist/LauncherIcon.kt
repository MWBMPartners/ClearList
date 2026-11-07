package com.mwbm.clearlist

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.mwbm.clearlist.core.designsystem.ClearlistStyle

/**
 * The launcher icon that goes with the chosen style (iOS alternate app icons, `StyleStore.applyAppIcon`). The manifest
 * has one launcher alias per style (`.launcher.Native`, `.launcher.Ledger`, …) with Native's enabled; this enables the
 * one for [style] and disables the rest. Called when the app leaves the screen, since some launchers close the app when
 * its icon changes.
 */
object LauncherIcon {
    /** The style last applied in this process: nothing else changes the aliases, so a repeat is a no-op. */
    private var applied: ClearlistStyle? = null

    fun apply(
        context: Context,
        style: ClearlistStyle,
    ) {
        if (style == applied) return
        val packages = context.packageManager

        fun set(
            of: ClearlistStyle,
            state: Int,
        ) {
            val alias = ComponentName(context.packageName, "${context.packageName}.launcher.${of.raw.replaceFirstChar(Char::uppercase)}")
            if (packages.getComponentEnabledSetting(alias) != state) {
                packages.setComponentEnabledSetting(alias, state, PackageManager.DONT_KILL_APP)
            }
        }
        // The new icon first, so the app is never without a launcher entry.
        set(style, PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
        ClearlistStyle.entries.filter { it != style }.forEach { set(it, PackageManager.COMPONENT_ENABLED_STATE_DISABLED) }
        applied = style
    }
}
