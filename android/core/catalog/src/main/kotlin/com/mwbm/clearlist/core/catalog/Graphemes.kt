package com.mwbm.clearlist.core.catalog

import java.text.BreakIterator

/** Swift `String.count`: user-perceived characters, not UTF-16 units. */
internal fun String.graphemeCount(): Int {
    val clusters = BreakIterator.getCharacterInstance().apply { setText(this@graphemeCount) }
    var count = 0
    clusters.first()
    while (clusters.next() != BreakIterator.DONE) count++
    return count
}
