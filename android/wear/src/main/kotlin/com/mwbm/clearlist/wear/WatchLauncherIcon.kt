package com.mwbm.clearlist.wear

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.mwbm.clearlist.core.model.AppStyle
import java.util.Locale

/**
 * The launcher icon that goes with the style chosen on the phone (W41, S61; a port of the phone app's `LauncherIcon`). The manifest
 * has one launcher alias per style (`.launcher.Native`, `.launcher.Ledger`, ...) with Native's enabled; this enables the one for
 * [style] and disables the rest, the new one first so the app is never without a launcher entry. Called when the app leaves the
 * screen ([WatchActivity.onStop]), since a Wear launcher may restart an app whose icon changes in front of the person.
 */
object WatchLauncherIcon {
    /** The aliases are named from the manifest's namespace, not the application id. */
    private const val PREFIX = "com.mwbm.clearlist.wear.launcher."

    /** The style last applied in this process: nothing else changes the aliases, so a repeat is a no-op. */
    private var applied: AppStyle? = null

    /** The alias that carries [style]'s icon. */
    fun alias(style: AppStyle): String = PREFIX + style.raw.replaceFirstChar { it.titlecase(Locale.ROOT) }

    /** The style whose icon is applied now in this process, null before the first [apply]. */
    fun appliedStyle(): AppStyle? = applied

    /** Forgets what was applied (tests). */
    internal fun forget() {
        applied = null
    }

    /** Switches to [style]'s icon; whether anything was changed. */
    @Synchronized
    fun apply(
        context: Context,
        style: AppStyle,
    ): Boolean {
        if (style == applied) return false
        val packages = context.packageManager

        fun set(
            of: AppStyle,
            state: Int,
        ) {
            val component = ComponentName(context.packageName, alias(of))
            if (packages.getComponentEnabledSetting(component) != state) {
                packages.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
            }
        }
        set(style, PackageManager.COMPONENT_ENABLED_STATE_ENABLED)
        AppStyle.entries.filter { it != style }.forEach { set(it, PackageManager.COMPONENT_ENABLED_STATE_DISABLED) }
        applied = style
        return true
    }
}
