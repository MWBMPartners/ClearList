package com.mwbm.clearlist.core.wear

/**
 * A list's colour as the watch draws it (iOS `Color(hex:)`, UtilitiesExtensions.swift:54-75, which the Watch app
 * compiles): the text with anything but letters and digits trimmed from both ends, its leading hex digits read as one
 * number (`Scanner.scanHexInt64`, which stops at the first other character and leaves 0 when there are none), then by
 * the trimmed length: 3 is #RGB, 6 is #RRGGBB, 8 is #AARRGGBB, anything else mid grey. ARGB, as Android packs a colour.
 */
public object HexColor {
    public fun argb(hex: String): Long {
        val trimmed = hex.trim { !it.isLetterOrDigit() }
        val value = scanHex(trimmed)
        val (a, r, g, b) =
            when (trimmed.length) {
                3 -> listOf(255L, (value shr 8) * 17, (value shr 4 and 0xF) * 17, (value and 0xF) * 17)
                6 -> listOf(255L, value shr 16, value shr 8 and 0xFF, value and 0xFF)
                8 -> listOf(value ushr 24, value shr 16 and 0xFF, value shr 8 and 0xFF, value and 0xFF)
                else -> listOf(255L, 128L, 128L, 128L)
            }
        return (a and 0xFF shl 24) or (r and 0xFF shl 16) or (g and 0xFF shl 8) or (b and 0xFF)
    }

    /** `Scanner.scanHexInt64`: an optional "0x", then hex digits until the first other character, overflow saturating. */
    private fun scanHex(text: String): Long {
        val digits = if (text.startsWith("0x") || text.startsWith("0X")) text.drop(2) else text
        var value = 0L
        for (c in digits) {
            val digit = Character.digit(c, 16)
            if (digit < 0 || c.code > 0x7F) break
            if (value ushr 60 != 0L) return -1L
            value = value shl 4 or digit.toLong()
        }
        return value
    }
}
