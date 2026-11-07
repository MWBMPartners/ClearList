package com.mwbm.clearlist.core.common

import java.util.Locale

/**
 * The locale the app runs in (M14b). iOS runs an app in a language it is written in, taken from the person's
 * preferred languages, and Clearlist is written in English only (Clearlist.xcodeproj: developmentRegion `en`,
 * knownRegions `en` and `Base`, no string catalogs). Its `Locale.current` is then English with the person's region:
 * "en_DE" on a German iPhone, whose dates read "30 Oct 2026" and whose amounts take a decimal comma. Android would
 * format with the device's own locale (German months beside English words) and lay an Arabic phone out right to
 * left, so the app's Activities and default locale take this one instead.
 *
 * Android has no Region setting apart from the languages, so the region is the first preferred locale's, as are its
 * regional preferences (Unicode extensions, Android 14). Its script and variant belong to its language and go.
 */
public object AppLocale {
    /** The languages the app's strings are written in: iOS's knownRegions less Base. */
    public val LANGUAGES: List<String> = listOf("en")

    /**
     * Android's pseudo-locales, which debug builds make from the English strings (accented and longer; right to
     * left). A device set to one keeps it; release builds have no strings for them and fall back to English.
     */
    public val PSEUDO_LOCALES: List<String> = listOf("en-XA", "ar-XB")

    /** The locale for a person whose preferred locales are [preferred], most preferred first. */
    public fun resolve(preferred: List<Locale>): Locale {
        val first =
            preferred.firstOrNull()?.takeUnless { it.language.isEmpty() }
                ?: return Locale.forLanguageTag(LANGUAGES.first())
        if (first.toLanguageTag() in PSEUDO_LOCALES || first.language in LANGUAGES) return first
        return Locale
            .Builder()
            .setLocale(first)
            .setLanguage(LANGUAGES.first())
            .setScript("")
            .setVariant("")
            .build()
    }
}
