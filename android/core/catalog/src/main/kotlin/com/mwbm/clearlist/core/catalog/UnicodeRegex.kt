package com.mwbm.clearlist.core.catalog

import java.util.regex.Pattern

/**
 * Regular expressions with ICU's character classes, as iOS's `NSRegularExpression` (ICU) reads them: `\w`, `\d`,
 * `\s` and `\b` across all of Unicode, and case-insensitive matching beyond ASCII. The JDK needs
 * [Pattern.UNICODE_CHARACTER_CLASS] for that; Android's `Pattern` is ICU underneath, has those classes already, and
 * refuses the flag (`IllegalArgumentException: UNICODE_CHARACTER_CLASS flag not supported`, which crashed the first
 * grocery add on the emulator through [ProductName]), so the flag is added only where the platform takes it.
 */
public object UnicodeRegex {
    public fun compile(
        pattern: String,
        ignoreCase: Boolean = false,
    ): Regex = Pattern.compile(pattern, flags(ignoreCase)).toRegex()

    internal fun flags(
        ignoreCase: Boolean,
        unicodeClasses: Int = UNICODE_CLASSES,
    ): Int = unicodeClasses or (if (ignoreCase) Pattern.CASE_INSENSITIVE else 0)

    /** [Pattern.UNICODE_CHARACTER_CLASS] where the platform's `Pattern` takes it (the JDK), else 0 (Android). */
    internal val UNICODE_CLASSES: Int = supported { flag -> Pattern.compile("\\w", flag) }

    /** [Pattern.UNICODE_CHARACTER_CLASS] if [compile] accepts it, else 0. */
    internal fun supported(compile: (flag: Int) -> Unit): Int =
        try {
            compile(Pattern.UNICODE_CHARACTER_CLASS)
            Pattern.UNICODE_CHARACTER_CLASS
        } catch (_: IllegalArgumentException) {
            0
        }
}
