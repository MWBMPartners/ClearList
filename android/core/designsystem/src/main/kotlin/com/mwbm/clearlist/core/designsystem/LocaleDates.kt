package com.mwbm.clearlist.core.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** The first locale of the current configuration, which is the app's own (see [AppLocales]). */
@Composable
@ReadOnlyComposable
public fun currentLocale(): Locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT

/** The medium date in [locale] ("28 Oct 2026"), which iOS writes as `.abbreviated`; built once per locale. */
@Composable
public fun rememberMediumDate(locale: Locale): DateTimeFormatter =
    remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
