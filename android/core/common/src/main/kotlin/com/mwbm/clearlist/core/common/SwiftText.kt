package com.mwbm.clearlist.core.common

import java.text.Normalizer
import java.util.Locale

/**
 * Swift's `CharacterSet.whitespacesAndNewlines`, for text the app trims or calls blank as iOS does. Kotlin's
 * `trim()` and `isBlank()` differ from it at the edges: they keep NEL (U+0085), which Swift drops, and drop the
 * information separators U+001C–U+001F, which Swift keeps.
 *
 * Also Swift's `Character.isNumber` and `isLetter`, its `String.lowercased()` and `uppercased()`, and its String
 * equality, where Kotlin's differ (iOS's OCR scan reads a line with them, ViewsOCRScanSheet.swift:308-352).
 */
public object SwiftText {
    /** Swift `trimmingCharacters(in: .whitespacesAndNewlines)`. */
    public fun trimmed(text: String): String = text.trim(::isWhitespaceOrNewline)

    /** Swift `trimmingCharacters(in: .whitespaces)`: spaces and tabs go, line breaks stay. */
    public fun trimmedOfSpaces(text: String): String = text.trim(::isWhitespace)

    /** Swift `CharacterSet.whitespaces`: the Unicode spaces (Zs) and tab. */
    public fun isWhitespace(char: Char): Boolean = char == '\t' || Character.getType(char).toByte() == Character.SPACE_SEPARATOR

    /** Unicode spaces and line and paragraph separators (Z*), tab, the line breaks U+000A–U+000D, and NEL. */
    public fun isWhitespaceOrNewline(char: Char): Boolean =
        char in '\t'..'\r' ||
            char == '\u0085' ||
            when (Character.getType(char).toByte()) {
                Character.SPACE_SEPARATOR, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> true
                else -> false
            }

    /**
     * Swift `Character.isNumber` for a [character] (one grapheme cluster): its first scalar has a numeric type. That is
     * every digit, letter number and other number (Nd, Nl, No: "7", "Ⅻ", "½", "①", "²"), and the ideographs and
     * cuneiform signs Unicode gives a numeric value ("五", "萬"), which Kotlin's `isDigit` misses.
     */
    public fun isNumber(character: String): Boolean {
        if (character.isEmpty()) return false
        val scalar = character.codePointAt(0)
        return when (Character.getType(scalar).toByte()) {
            Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true
            else -> scalar in NUMERIC_LETTERS
        }
    }

    /** Swift `Character.isLetter` for a [character]: its first scalar is alphabetic (letters, letter numbers, some marks). */
    public fun isLetter(character: String): Boolean = character.isNotEmpty() && Character.isAlphabetic(character.codePointAt(0))

    /**
     * Swift `String.lowercased()`: each scalar's full lowercase mapping on its own ("İ" becomes "i̇"), with no context, so
     * a capital sigma is always σ, where Kotlin's `lowercase()` makes a word's last one ς.
     */
    public fun lowercased(text: String): String = byScalar(text) { it.lowercase(Locale.ROOT) }

    /** Swift `String.uppercased()`: each scalar's full uppercase mapping on its own ("ß" becomes "SS"). */
    public fun uppercased(text: String): String = byScalar(text) { it.uppercase(Locale.ROOT) }

    /** Swift String equality: canonically equivalent texts are equal ("é" written as one scalar or as e and an accent). */
    public fun equivalent(
        a: String,
        b: String,
    ): Boolean = canonical(a) == canonical(b)

    /** [text] as one form for every canonically equivalent spelling (NFC): a key that compares as Swift's String does. */
    public fun canonical(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC)

    private inline fun byScalar(
        text: String,
        mapping: (String) -> String,
    ): String {
        val out = StringBuilder(text.length)
        var index = 0
        while (index < text.length) {
            val next = text.offsetByCodePoints(index, 1)
            out.append(mapping(text.substring(index, next)))
            index = next
        }
        return out.toString()
    }

    /**
     * The scalars outside the number categories with a numeric type (Unicode 16's DerivedNumericType.txt, as Swift's
     * `Unicode.Scalar.Properties.numericType` reads it; `swift tools/print_ios_ocr_lines.swift --numeric` lists them): CJK
     * ideographs used as numerals, and cuneiform signs.
     */
    private val NUMERIC_LETTERS: Set<Int> =
        (
            "3405 3483 382A 3B4D 4E00 4E03 4E07 4E09 4E24 4E5D 4E8C 4E94 4E96 4EAC 4EBF 4EC0 4EDF 4EE8 4F0D 4F70 " +
                "4FE9 5006 5104 5146 5169 516B 516D 5341 5343 5344 5345 534C 53C1 53C2 53C3 53C4 56DB 58F1 58F9 5E7A " +
                "5EFE 5EFF 5F0C 5F0D 5F0E 5F10 62D0 62FE 634C 67D2 6D1E 6F06 7396 767E 7695 79ED 8086 842C 8CAE 8CB3 " +
                "8D30 920E 94A9 9621 9646 964C 9678 96F6 F96B F973 F978 F9B2 F9D1 F9D3 F9FD 12038 12039 12079 12226 " +
                "1222B 1230B 1230D 12399 20001 20064 200E2 20121 2092A 20983 2098C 2099C 20AEA 20AFD 20B19 22390 " +
                "22998 23B1B 2626D 2F890"
        ).split(' ').map { it.toInt(16) }.toHashSet()
}
