package com.mwbm.clearlist.core.featureslogic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** iOS `Round2ListDetailTests.shakeChipForAClearedListAddsNothing` (ClearlistTests/Round2ListDetailTests.swift:220): a chip is added once, and one on a sheet that has closed adds nothing. */
class ShakeChipPortTest {
    @Test
    fun shakeChipForAClearedListAddsNothing() {
        var sheet =
            ShakeSuggest.Sheet(
                PurchaseHistory.commonlyForgotten.map { ShakeSuggest.Suggestion(it.first, it.second, it.third) },
                false,
            )
        val first = sheet.suggestions.first()
        val (marked, added) = assertNotNull(sheet.markingAdded(0))
        assertEquals(first.name, added.name)
        sheet = marked
        assertNull(sheet.markingAdded(0)) // already added
        sheet = sheet.copy(suggestions = emptyList()) // the sheet closed
        assertNull(sheet.markingAdded(0))
    }
}
