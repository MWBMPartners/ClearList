package com.mwbm.clearlist.core.data

import java.text.BreakIterator
import java.util.Locale

/**
 * One line of untrusted text for a sheet. Walks code points, so an emoji is not split into surrogate halves.
 * Control characters, bidi overrides and isolates (U+202A–202E, U+2066–2069), and U+200B, U+200C and U+FEFF are
 * removed. A ZWJ (U+200D) stays only inside an emoji grapheme. Whitespace collapses to a single space. The scan
 * stops at [MAX_SCAN_UTF16] UTF-16 code units. Longer than [maxGraphemes] graphemes ends with an ellipsis.
 */
public object UntrustedDisplayText {
    /** Huge strings are not walked past this many UTF-16 code units. */
    public const val MAX_SCAN_UTF16: Int = 4_096

    public fun sanitize(
        raw: String?,
        maxGraphemes: Int,
    ): String? {
        if (raw == null) return null
        val limit = minOf(raw.length, MAX_SCAN_UTF16)
        val kept =
            buildString {
                var pendingSpace = false
                var index = 0
                while (index < limit) {
                    val codePoint = raw.codePointAt(index)
                    val width = Character.charCount(codePoint)
                    if (index + width > limit) break
                    index += width
                    if (codePoint == ZWJ) {
                        appendCodePoint(codePoint)
                        pendingSpace = false
                        continue
                    }
                    if (dropped(codePoint)) continue
                    if (Character.isWhitespace(codePoint)) {
                        if (isNotEmpty()) pendingSpace = true
                        continue
                    }
                    if (pendingSpace) append(' ')
                    pendingSpace = false
                    appendCodePoint(codePoint)
                }
            }
        val text = dropZwjOutsideEmoji(kept).trim()
        if (text.isEmpty()) return null
        return capGraphemes(text, maxGraphemes)
    }

    private const val ZWJ: Int = 0x200D

    // The blocks emoji are in. `Character.isEmoji` needs API 36 and crashes on every older phone.
    private val EMOJI_SYMBOLS: IntRange = 0x203C..0x3299
    private val EMOJI_PICTURES: IntRange = 0x1F000..0x1FAFF
    private const val ZWSP: Int = 0x200B
    private const val ZWNJ: Int = 0x200C
    private const val BOM: Int = 0xFEFF

    private fun dropped(codePoint: Int): Boolean {
        if (codePoint == ZWSP || codePoint == ZWNJ || codePoint == BOM) return true
        if (codePoint in 0x202A..0x202E || codePoint in 0x2066..0x2069) return true
        if (Character.isWhitespace(codePoint)) return false
        val type = Character.getType(codePoint).toByte()
        return type == Character.CONTROL ||
            type == Character.FORMAT ||
            type == Character.SURROGATE ||
            type == Character.PRIVATE_USE
    }

    /** A ZWJ between letters is removed. A ZWJ inside an emoji grapheme, such as a family, stays. */
    private fun dropZwjOutsideEmoji(text: String): String {
        val breaks = BreakIterator.getCharacterInstance(Locale.ROOT)
        breaks.setText(text)
        val out = StringBuilder()
        var start = breaks.first()
        var end = breaks.next()
        while (end != BreakIterator.DONE) {
            val grapheme = text.substring(start, end)
            out.append(if (grapheme.indexOf('\u200D') >= 0 && !emojiGrapheme(grapheme)) grapheme.replace("\u200D", "") else grapheme)
            start = end
            end = breaks.next()
        }
        return out.toString()
    }

    private fun emojiGrapheme(grapheme: String): Boolean {
        var index = 0
        while (index < grapheme.length) {
            val codePoint = grapheme.codePointAt(index)
            if (codePoint == 0xA9 || codePoint == 0xAE || codePoint in EMOJI_SYMBOLS || codePoint in EMOJI_PICTURES) return true
            index += Character.charCount(codePoint)
        }
        return false
    }

    private fun capGraphemes(
        text: String,
        limit: Int,
    ): String {
        if (limit <= 0) return ""
        val breaks = BreakIterator.getCharacterInstance(Locale.ROOT)
        breaks.setText(text)
        val ends = ArrayList<Int>()
        var end = breaks.next()
        while (end != BreakIterator.DONE) {
            ends.add(end)
            end = breaks.next()
        }
        if (ends.size <= limit) return text
        val keep = (limit - 1).coerceAtLeast(1)
        return text.substring(0, ends[keep - 1]) + "…"
    }
}
