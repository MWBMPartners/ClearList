package com.mwbm.clearlist.feature.share

import com.mwbm.clearlist.core.data.inbox.InboxShareInput
import java.text.BreakIterator
import java.util.Locale

/**
 * What the confirm sheet may show of a share. Untrusted text is one line: control characters, bidi overrides and
 * isolates, and the zero-width marks are removed, whitespace collapses, and a long line ends with an ellipsis.
 * Nothing here is written; the capture still saves the original share after the person confirms.
 */
internal object SharePreview {
    const val LIMIT: Int = 40

    fun of(inputs: List<InboxShareInput>): String? {
        val raw =
            inputs.firstNotNullOfOrNull { input ->
                when (input) {
                    is InboxShareInput.Text -> input.text.takeIf { it.isNotBlank() } ?: input.title
                    is InboxShareInput.Stream -> input.name
                }
            }
        return sanitize(raw)
    }

    fun sanitize(raw: String?): String? {
        if (raw == null) return null
        val kept =
            buildString {
                var pendingSpace = false
                var index = 0
                while (index < raw.length) {
                    val codePoint = raw.codePointAt(index)
                    index += Character.charCount(codePoint)
                    if (dropped(codePoint)) continue
                    if (Character.isWhitespace(codePoint)) {
                        if (isNotEmpty()) pendingSpace = true
                        continue
                    }
                    if (pendingSpace) append(' ')
                    pendingSpace = false
                    appendCodePoint(codePoint)
                }
            }.trim()
        if (kept.isEmpty()) return null
        return capGraphemes(kept, LIMIT)
    }

    private fun dropped(codePoint: Int): Boolean {
        if (codePoint == ZWSP || codePoint == ZWNJ || codePoint == ZWJ || codePoint == BOM) return true
        if (codePoint in 0x202A..0x202E || codePoint in 0x2066..0x2069) return true
        if (Character.isWhitespace(codePoint)) return false
        val type = Character.getType(codePoint).toByte()
        return type == Character.CONTROL ||
            type == Character.FORMAT ||
            type == Character.SURROGATE ||
            type == Character.PRIVATE_USE
    }

    private fun capGraphemes(
        text: String,
        limit: Int,
    ): String {
        val breaks = BreakIterator.getCharacterInstance(Locale.ROOT)
        breaks.setText(text)
        var count = 0
        var end = breaks.next()
        var cut = 0
        while (end != BreakIterator.DONE) {
            count++
            if (count == limit) cut = end
            if (count > limit) return text.substring(0, cut) + "…"
            end = breaks.next()
        }
        return text
    }

    private const val ZWJ: Int = 0x200D
    private const val ZWSP: Int = 0x200B
    private const val ZWNJ: Int = 0x200C
    private const val BOM: Int = 0xFEFF
}
