package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.json
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

/** ios/ClearlistTests/ItemDetailsVectors.json through [ItemDetailsLayout]. */
class ItemDetailsVectorsTest {
    @Test
    fun `every vector`() {
        UniversalVectors.check("ItemDetailsVectors.json", 5, ::answer)
    }

    private fun answer(o: JsonObject): JsonObject {
        val facts = (ItemFacts.read(o["facts"].toString()) as ItemFacts.Reading.Facts).facts
        val entries = ItemDetailsLayout.entries(facts, "2026-12-22", o.text("itemLink"))
        return json(
            "parts" to entries.map { it.part },
            "rows" to ItemDetailsLayout.rows(entries, 2).map { row -> row.joinToString("+") { it.part } },
        )
    }

    @Test
    fun `one to a row at large text`() {
        val entries = List(3) { ItemDetailsLayout.Entry("fields:f$it", short = true) }
        assertEquals(listOf(1, 1, 1), ItemDetailsLayout.rows(entries, 1).map { it.size })
        assertEquals(listOf(2, 1), ItemDetailsLayout.rows(entries, 2).map { it.size })
    }

    @Test
    fun `the kind a typed value looks like`() {
        val kinds =
            listOf("https://example.com", "Yes", "12,5", "£4.50", "4.50 €", "2027-01-31", "size 12", "12 cm")
                .map { ItemDetailsLayout.guess(it, "yes", "no") }
        assertEquals(listOf("link", "flag", "number", "money", "money", "date", "text", "text"), kinds)
    }
}
