package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.graphemeCount

/**
 * A colour from stored hex text exactly as iOS's `Color(hex:)` reads it (UtilitiesExtensions.swift:54-76), which the
 * widget draws a list's colour with: anything but letters, marks and numbers trimmed from the ends, the leading hex
 * digits read as `Scanner.scanHexInt64` reads them (an optional "0x"; nothing readable is 0), then by the trimmed
 * text's length in characters: 3 is #RGB, 6 #RRGGBB, 8 #AARRGGBB, anything else mid grey.
 */
public object SwiftColorHex {
    private const val GREY: Long = 0xFF808080

    /** The colour as 0xAARRGGBB. */
    public fun argb(hex: String): Long {
        val text = trimmed(hex)
        val value = scanned(text)
        return when (text.graphemeCount()) {
            3 -> argb(255, (value shr 8) * 17, (value shr 4 and 0xF) * 17, (value and 0xF) * 17)
            6 -> argb(255, value shr 16, value shr 8 and 0xFF, value and 0xFF)
            8 -> argb(value shr 24, value shr 16 and 0xFF, value shr 8 and 0xFF, value and 0xFF)
            else -> GREY
        }
    }

    /** Swift's `UInt64` arithmetic: a channel past a byte (an odd #RGB read with "0x") is only ever its low byte here. */
    private fun argb(
        a: Long,
        r: Long,
        g: Long,
        b: Long,
    ): Long = (a and 0xFF shl 24) or (r and 0xFF shl 16) or (g and 0xFF shl 8) or (b and 0xFF)

    /** Foundation's `CharacterSet.alphanumerics`: letters, marks and numbers. */
    private fun isAlphanumeric(codePoint: Int): Boolean =
        when (Character.getType(codePoint).toByte()) {
            Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER, Character.MODIFIER_LETTER,
            Character.OTHER_LETTER, Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK,
            Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER,
            -> true
            else -> false
        }

    private fun trimmed(text: String): String {
        var start = 0
        var end = text.length
        while (start < end && !isAlphanumeric(text.codePointAt(start))) start += Character.charCount(text.codePointAt(start))
        while (end > start && !isAlphanumeric(text.codePointBefore(end))) end -= Character.charCount(text.codePointBefore(end))
        return text.substring(start, end)
    }

    /** `Scanner.scanHexInt64`: an optional "0x", then the hex digits that follow (at most 16 are kept, as a UInt64). */
    private fun scanned(text: String): Long {
        var index = 0
        if (text.length > 2 && text[0] == '0' && (text[1] == 'x' || text[1] == 'X') && text[2].isAsciiHexDigit()) index = 2
        var value = 0L
        while (index < text.length && text[index].isAsciiHexDigit()) {
            value = (value shl 4) or text[index].digitToInt(16).toLong()
            index++
        }
        return value
    }

    private fun Char.isAsciiHexDigit(): Boolean = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'
}
