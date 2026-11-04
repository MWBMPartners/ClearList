package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.graphemeCount
import com.mwbm.clearlist.core.catalog.graphemePrefix
import com.mwbm.clearlist.core.catalog.graphemes
import com.mwbm.clearlist.core.common.SwiftText

/**
 * Lines read from a photo of a handwritten or printed list (iOS `OCRScanSheet.parseItems` and `cleanLine`,
 * ViewsOCRScanSheet.swift:247-291), read with Swift's String as iOS reads them: its characters are whole grapheme
 * clusters, its numbers and letters are Swift's (`SwiftText`), and two lines are the same item when they're
 * canonically equivalent once lowercased.
 */
public object ScannedListLines {
    public data class Line(
        val name: String,
        val emoji: String,
    )

    private val bullets = setOf("-", "•", "–", "—", "*", "✓", "☑", "☐", "□", "✗", "·", "◦", "▪")

    /** The ".", ")" or ":" after a line's number (iOS `".):".contains(next)`). */
    private val numbering = setOf(".", ")", ":")

    /**
     * Each line once (ignoring case), bullets and numbering removed, the first character capitalised; headers
     * ("PRODUCE") and lines shorter than 2 or longer than 80 characters skipped. The emoji is the one the person chose
     * for the name ([remembered]), as it will be when added, else none.
     */
    public fun parse(
        lines: List<String>,
        remembered: Map<String, String>,
    ): List<Line> {
        val seen = HashSet<String>()
        return lines.mapNotNull { raw ->
            val cleaned = clean(raw)
            // Length gate: skip very short or very long strings.
            val length = cleaned.graphemeCount()
            if (length !in 2..80) return@mapNotNull null
            // Skip short all-caps lines (likely section headers: "PRODUCE", "DAIRY").
            val letters = cleaned.graphemes().count(SwiftText::isLetter)
            if (letters > 1 && SwiftText.equivalent(cleaned, SwiftText.uppercased(cleaned)) && length <= 20) return@mapNotNull null
            if (!seen.add(SwiftText.canonical(SwiftText.lowercased(cleaned)))) return@mapNotNull null
            Line(cleaned, EmojiMemory.customEmoji(cleaned, remembered).orEmpty())
        }
    }

    private fun clean(raw: String): String {
        var s = SwiftText.trimmed(raw)
        if (s.isEmpty()) return s
        val first = s.graphemePrefix(1)
        if (SwiftText.canonical(first) in bullets) {
            // Strip a leading bullet or dash; only spaces and tabs go after it.
            s = SwiftText.trimmedOfSpaces(s.substring(first.length))
        } else if (SwiftText.isNumber(first)) {
            // Strip "1. ", "2) ", "3: " style numbering.
            val characters = s.graphemes()
            val afterDigits = characters.dropWhile(SwiftText::isNumber)
            val next = afterDigits.firstOrNull()
            if (next != null && SwiftText.canonical(next) in numbering) s = SwiftText.trimmedOfSpaces(afterDigits.drop(1).joinToString(""))
        }
        if (s.isEmpty()) return s
        val head = s.graphemePrefix(1)
        return SwiftText.uppercased(head) + s.substring(head.length)
    }
}

/**
 * What the Scan List sheet offers once a photo is read (iOS `OCRScanSheet`'s `items`, ViewsOCRScanSheet.swift:117-200):
 * the [lines], each chosen ([chosen]) to begin with; a tap leaves one out or brings it back, Select All and Deselect
 * All choose them all or none, and Add adds the chosen names in order.
 */
public data class ScannedListItems(
    val lines: List<ScannedListLines.Line>,
    val chosen: List<Boolean>,
) {
    init {
        require(chosen.size == lines.size) { "one choice per line" }
    }

    /** "N items found". */
    val count: Int get() = lines.size

    /** "Add N Items", or "Select Items to Add" at none. */
    val selectedCount: Int get() = chosen.count { it }

    /** Every line chosen: the header offers Deselect All (iOS `items.allSatisfy(\.isSelected)`), else Select All. */
    val allSelected: Boolean get() = chosen.all { it }

    /** The chosen lines' names, in the order they were read: what Add adds. */
    val selectedNames: List<String> get() = lines.filterIndexed { index, _ -> chosen[index] }.map { it.name }

    /** The line at [index] left out, or brought back; a line that isn't there changes nothing. */
    public fun toggled(index: Int): ScannedListItems =
        if (index !in lines.indices) this else copy(chosen = chosen.mapIndexed { at, on -> if (at == index) !on else on })

    /** Select All, or Deselect All when every line is chosen. */
    public fun allToggled(): ScannedListItems = copy(chosen = List(lines.size) { !allSelected })

    public companion object {
        /** [lines] as read: each one chosen. */
        public fun of(lines: List<ScannedListLines.Line>): ScannedListItems = ScannedListItems(lines, List(lines.size) { true })
    }
}
