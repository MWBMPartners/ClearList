package com.mwbm.clearlist.core.featureslogic

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Sorting and filtering by a detail (iOS `ListDetails`). Made-up data. */
class ListDetailsTest {
    private fun facts(json: String) = (ItemFacts.read(json) as ItemFacts.Reading.Facts).facts

    private val items =
        listOf(
            facts("""{"v":1,"status":{"value":"done"},"dates":[{"id":"d1","role":"expires","start":"2026-01-01"}]}"""),
            facts("""{"v":1,"dates":[{"id":"d1","role":"starts","start":"2027-03-01"}]}"""),
            ItemFacts(),
        )
    private val today = checkNotNull(CivilDate.day(2026, 12, 22))

    @Test
    fun `status and date group, sort and filter the items`() {
        assertEquals(listOf(listOf(1, 2), listOf(0)), ListDetails.runs(items, ListDetails.STATUS, false).map { it.items })
        assertEquals(listOf(listOf(0), listOf(1, 2)), ListDetails.runs(items, ListDetails.STATUS, true).map { it.items })
        assertEquals(listOf(listOf(1, 0), listOf(2)), ListDetails.runs(items, ListDetails.DATE, true).map { it.items })
        assertEquals(listOf("coming", "none", "passed"), ListDetails.values(items, ListDetails.DATE, today).map { it.key })
        assertEquals(true, ListDetails.matches(items[0], ListDetailFilter(ListDetails.DATE, "passed"), today))
        assertEquals(false, ListDetails.matches(items[1], ListDetailFilter(ListDetails.DATE, "passed"), today))
    }

    @Test
    fun `a detail moves up and down, and not past either end`() {
        val two =
            facts(
                """{"v":1,"fields":[{"id":"f1","label":"A","kind":"text","text":"1"},{"id":"f2","label":"B","kind":"text","text":"2"}]}""",
            )
        assertEquals(listOf("f2", "f1"), two.move("fields:f2", -1)?.fields?.map { it.id })
        assertEquals(listOf("f2", "f1"), two.move("fields:f1", 1)?.fields?.map { it.id })
        assertEquals(null, two.move("fields:f1", -1))
        assertEquals(null, two.move("fields:f2", 1))
        assertEquals(null, two.move("dates:d1", 1))
    }
}
