package com.mwbm.clearlist.core.catalog

import java.text.BreakIterator

/** Swift `String.prefix(_:)`: the first [count] user-perceived characters, never splitting an emoji or accented letter. */
public fun String.graphemePrefix(count: Int): String {
    if (count <= 0) return ""
    // Fewer UTF-16 units than that is fewer characters too.
    if (length <= count) return this
    val clusters = BreakIterator.getCharacterInstance().apply { setText(this@graphemePrefix) }
    var end = clusters.first()
    repeat(count) {
        val next = clusters.next()
        if (next == BreakIterator.DONE) return this
        end = next
    }
    return substring(0, end)
}

/** Swift's `Character`s of a string: its user-perceived characters, each whole (an emoji, a keycap, a letter and its marks). */
public fun String.graphemes(): List<String> {
    val clusters = BreakIterator.getCharacterInstance().apply { setText(this@graphemes) }
    val out = mutableListOf<String>()
    var start = clusters.first()
    while (true) {
        val end = clusters.next()
        if (end == BreakIterator.DONE) return out
        out += substring(start, end)
        start = end
    }
}

/** Swift `String.count`: user-perceived characters, not UTF-16 units. */
public fun String.graphemeCount(): Int {
    val clusters = BreakIterator.getCharacterInstance().apply { setText(this@graphemeCount) }
    var count = 0
    clusters.first()
    while (clusters.next() != BreakIterator.DONE) count++
    return count
}
