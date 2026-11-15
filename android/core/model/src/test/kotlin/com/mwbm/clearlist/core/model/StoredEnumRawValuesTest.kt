package com.mwbm.clearlist.core.model

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * iOS `Cycle1ListDetailTests` (ClearlistTests/Cycle1ListDetailTests.swift:77-104): raw values already written to storage, to the server
 * and to the widget's snapshots. Renaming or removing a case strands every stored copy, so new cases are appended and listed here.
 */
class StoredEnumRawValuesTest {
    /** The stored values that no current case carries. */
    private fun missing(
        current: List<String>,
        stored: List<String>,
    ): List<String> = stored.filter { it !in current.toSet() }

    @Test
    fun storedEnumRawValuesStillDecode() {
        assertTrue(
            missing(
                AisleCategory.entries.map { it.raw },
                listOf(
                    "produce",
                    "meatSeafood",
                    "dairy",
                    "bakery",
                    "cannedPantry",
                    "frozen",
                    "beverages",
                    "snacks",
                    "spicesCondiments",
                    "household",
                    "cleaning",
                    "healthPharmacy",
                    "other",
                ),
            ).isEmpty(),
        )
        assertTrue(missing(ListType.entries.map { it.raw }, listOf("grocery", "todo", "packing", "gift", "general")).isEmpty())
        assertTrue(missing(RecurringInterval.entries.map { it.raw }, listOf("weekly", "biweekly", "monthly")).isEmpty())
        assertTrue(
            missing(
                ItemUnit.entries.map { it.raw },
                listOf("each", "kg", "lb", "g", "oz", "L", "ml", "pack", "bunch", "dozen"),
            ).isEmpty(),
        )
        assertTrue(
            missing(
                TripType.entries.map { it.raw },
                listOf("beach", "city", "business", "adventure", "ski", "camping", "roadTrip", "cruise", "family", "general"),
            ).isEmpty(),
        )
        assertTrue(missing(WeatherCategory.entries.map { it.raw }, listOf("tropical", "warm", "mild", "cold", "arctic")).isEmpty())
        assertTrue(missing(NutriScore.entries.map { it.raw }, listOf("a", "b", "c", "d", "e", "unknown")).isEmpty())
        // Each still reads back as its own case, through the decoder the app uses.
        assertEquals(AisleCategory.MEAT_SEAFOOD, AisleCategory.fromRaw("meatSeafood"))
        assertEquals(ListType.PACKING, ListType.fromRaw("packing"))
        assertEquals(RecurringInterval.BIWEEKLY, RecurringInterval.fromRaw("biweekly"))
        assertEquals(ItemUnit.L, ItemUnit.fromRaw("L"))
        assertEquals(TripType.ROAD_TRIP, TripType.fromRaw("roadTrip"))
        assertEquals(WeatherCategory.ARCTIC, WeatherCategory.fromRaw("arctic"))
        assertEquals(NutriScore.UNKNOWN, NutriScore.fromApi("unknown"))
    }

    @Test
    fun missingReportsARenamedCase() {
        assertEquals(listOf("shopping"), missing(ListType.entries.map { it.raw }, listOf("grocery", "shopping")))
    }
}
