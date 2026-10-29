package com.mwbm.clearlist.core.common

/**
 * Swift's `Double(String)` (`LosslessStringConvertible`): the C library's `strtod` over the whole text, which must
 * be used up. So a decimal ("2.5", ".5", "5.", "1e2"), a hexadecimal float with or without its binary exponent
 * ("0x10" is 16, "0x1.8p1" is 3), "inf", "infinity" and "nan" in any case, each with a sign; no whitespace before
 * (Swift refuses it) or after (`strtod` stops there), no digit grouping and no Java type suffix ("2f", which Java's
 * `toDouble` reads as 2).
 */
public object SwiftDouble {
    public fun parse(text: String): Double? {
        val negative = text.startsWith('-')
        val body = if (negative || text.startsWith('+')) text.substring(1) else text
        val value =
            when {
                body.equals("inf", ignoreCase = true) || body.equals("infinity", ignoreCase = true) -> Double.POSITIVE_INFINITY
                isNan(body) -> Double.NaN
                body.startsWith("0x", ignoreCase = true) -> hexadecimal(body.substring(2))
                else -> decimal(body)
            } ?: return null
        return if (negative) -value else value
    }

    /** "nan", or "nan(" with letters, digits and underscores and ")" (`strtod`'s NaN payload). */
    private fun isNan(body: String): Boolean {
        if (body.equals("nan", ignoreCase = true)) return true
        if (body.length < 5 || !body.startsWith("nan(", ignoreCase = true) || !body.endsWith(')')) return false
        return body.substring(4, body.length - 1).all { it.isAsciiLetterOrDigit() || it == '_' }
    }

    /** Digits with at most one point, at least one digit, then an optional `e` exponent with digits. */
    private fun decimal(body: String): Double? {
        val exponent = body.indexOfFirst { it == 'e' || it == 'E' }
        val mantissa = if (exponent < 0) body else body.substring(0, exponent)
        if (!isMantissa(mantissa) { it in '0'..'9' }) return null
        if (exponent >= 0 && !isExponent(body.substring(exponent + 1))) return null
        return body.toDoubleOrNull()
    }

    /** After "0x": hex digits with at most one point, then an optional `p` exponent; Java needs the exponent written. */
    private fun hexadecimal(body: String): Double? {
        val exponent = body.indexOfFirst { it == 'p' || it == 'P' }
        val mantissa = if (exponent < 0) body else body.substring(0, exponent)
        if (!isMantissa(mantissa) { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        if (exponent >= 0 && !isExponent(body.substring(exponent + 1))) return null
        return ("0x" + if (exponent < 0) "${body}p0" else body).toDoubleOrNull()
    }

    private fun isMantissa(
        text: String,
        isDigit: (Char) -> Boolean,
    ): Boolean = text.count { it == '.' } <= 1 && text.any(isDigit) && text.all { it == '.' || isDigit(it) }

    private fun isExponent(text: String): Boolean {
        val digits = if (text.startsWith('+') || text.startsWith('-')) text.substring(1) else text
        return digits.isNotEmpty() && digits.all { it in '0'..'9' }
    }

    private fun Char.isAsciiLetterOrDigit(): Boolean = this in '0'..'9' || this in 'a'..'z' || this in 'A'..'Z'
}
