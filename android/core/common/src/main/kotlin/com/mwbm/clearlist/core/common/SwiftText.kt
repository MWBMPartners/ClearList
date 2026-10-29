package com.mwbm.clearlist.core.common

/**
 * Swift's `CharacterSet.whitespacesAndNewlines`, for text the app trims or calls blank as iOS does. Kotlin's
 * `trim()` and `isBlank()` differ from it at the edges: they keep NEL (U+0085), which Swift drops, and drop the
 * information separators U+001C–U+001F, which Swift keeps.
 */
public object SwiftText {
    /** Swift `trimmingCharacters(in: .whitespacesAndNewlines)`. */
    public fun trimmed(text: String): String = text.trim(::isWhitespaceOrNewline)

    /** Unicode spaces and line and paragraph separators (Z*), tab, the line breaks U+000A–U+000D, and NEL. */
    public fun isWhitespaceOrNewline(char: Char): Boolean =
        char in '\t'..'\r' ||
            char == '\u0085' ||
            when (Character.getType(char).toByte()) {
                Character.SPACE_SEPARATOR, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> true
                else -> false
            }
}
