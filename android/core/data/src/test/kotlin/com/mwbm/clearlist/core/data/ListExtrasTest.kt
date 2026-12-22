package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** A list's suggested purpose comes only from words its things share. */
class ListExtrasTest {
    private fun about(vararg concepts: String) =
        ListItem(name = "x", factsJson = ItemFacts().setConcepts(concepts.toList()).stored)

    @Test
    fun `the words most things share are suggested, and nothing when none are shared`() {
        assertEquals("tile, bathroom", suggestedPurpose(listOf(about("tile", "bathroom"), about("tile", "bathroom"), about("tile"))))
        assertNull(suggestedPurpose(listOf(about("tile"), about("lamp"))))
    }
}
