package com.mwbm.clearlist.core.designsystem

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import android.view.ContextThemeWrapper
import com.mwbm.clearlist.core.common.AppLocale
import java.util.Locale

/**
 * Runs the app in [AppLocale] (M14b): English, with the person's region when their language is another, as iOS runs
 * an app written in English only. Each Activity calls [applyTo] from `attachBaseContext`, so its resources, Compose's
 * `LocalConfiguration` and its layout direction follow; the application calls [setDefault] at start and after each
 * configuration change, so `Locale.getDefault()`, which the JVM modules format with, follows too.
 */
public object AppLocales {
    /** The app's locale for a [configuration] holding the device's preferred locales. */
    public fun of(configuration: Configuration): Locale {
        val locales = configuration.locales
        return AppLocale.resolve(List(locales.size()) { locales[it] })
    }

    /** Makes the app's locale the process's default, for code that formats with `Locale.getDefault()`. */
    public fun setDefault(context: Context) {
        val locale = of(context.resources.configuration)
        if (LocaleList.getDefault()[0] != locale) LocaleList.setDefault(LocaleList(locale))
    }

    /**
     * Gives [activity], whose base context is [base], the app's locale: called from `attachBaseContext`, after
     * `super`, before anything reads its resources. Nothing changes where the device's locale is the app's own.
     */
    public fun applyTo(
        activity: ContextThemeWrapper,
        base: Context,
    ) {
        setDefault(base)
        val locale = of(base.resources.configuration)
        if (base.resources.configuration.locales[0] == locale) return
        // A delta: only the locale (and with it the layout direction) differs from the device's configuration.
        activity.applyOverrideConfiguration(Configuration().apply { setLocale(locale) })
    }
}
