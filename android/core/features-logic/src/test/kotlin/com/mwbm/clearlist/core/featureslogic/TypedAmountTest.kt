package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ListType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS TypedAmountTests (ClearlistTests/TypedAmountTests.swift, same names): an amount typed with an item's
 * name (F3 §1).
 */
class TypedAmountTest {
    private fun typed(
        name: String,
        quantity: Double,
        unit: String = "each",
    ) = TypedAmount.Typed(name, quantity, unit)

    @Test
    fun aCountFirstIsTheQuantity() {
        assertEquals(typed("milk", 2.0), TypedAmount.parse("2 milk"))
        assertEquals(typed("Eggs", 12.0), TypedAmount.parse("12 Eggs"))
        assertEquals(typed("milk", 2.0), TypedAmount.parse("2x milk"))
        assertEquals(typed("milk", 2.0), TypedAmount.parse("2 x milk"))
        assertEquals(typed("milk", 2.0), TypedAmount.parse("2× milk"))
        assertEquals(typed("milk", 2.0), TypedAmount.parse("2 X milk"))
    }

    @Test
    fun aUnitJoinedOrSpaced() {
        assertEquals(typed("mince", 500.0, "g"), TypedAmount.parse("500g mince"))
        assertEquals(typed("mince", 500.0, "g"), TypedAmount.parse("500 g mince"))
        assertEquals(typed("mince", 500.0, "g"), TypedAmount.parse("500g of mince"))
        assertEquals(typed("potatoes", 1.5, "kg"), TypedAmount.parse("1.5kg potatoes"))
        assertEquals(typed("potatoes", 1.5, "kg"), TypedAmount.parse("1,5 KG potatoes"))
        assertEquals(typed("milk", 2.0, "L"), TypedAmount.parse("2 L milk"))
        assertEquals(typed("milk", 2.0, "L"), TypedAmount.parse("2l milk"))
        assertEquals(typed("cream", 250.0, "ml"), TypedAmount.parse("250ml cream"))
        assertEquals(typed("beef", 2.0, "lb"), TypedAmount.parse("2 lbs beef"))
        assertEquals(typed("cheddar", 8.0, "oz"), TypedAmount.parse("8 oz cheddar"))
        assertEquals(typed("crisps", 2.0, "pack"), TypedAmount.parse("2 packs crisps"))
        assertEquals(typed("coriander", 2.0, "bunch"), TypedAmount.parse("2 bunches of coriander"))
        assertEquals(typed("eggs", 1.0, "dozen"), TypedAmount.parse("1 dozen eggs"))
        assertEquals(typed("cheese", 0.25, "kg"), TypedAmount.parse("0.25 kilos cheese"))
    }

    @Test
    fun aCountLastAfterAnX() {
        assertEquals(typed("milk", 2.0), TypedAmount.parse("milk x2"))
        assertEquals(typed("Oat milk", 2.0), TypedAmount.parse("Oat milk X 2"))
        assertEquals(typed("eggs", 12.0), TypedAmount.parse("eggs ×12"))
    }

    @Test
    fun theNameKeepsItsWordsAndCase() {
        assertEquals(typed("Tins of chopped tomatoes", 3.0), TypedAmount.parse("  3   Tins of chopped tomatoes "))
        assertEquals(typed("Café crème", 2.0), TypedAmount.parse("2 Café crème"))
    }

    @Test
    fun textThatIsNotAnAmountStaysTheName() {
        val notAmounts =
            listOf(
                "",
                "milk",
                "2",
                "2 kg",
                "2 x",
                "1 of",
                "x2",
                "2 7",
                "2% milk",
                "7up",
                "1st aid kit",
                "100s and 1000s",
                "10:30 dentist",
                "4x4 tyres",
                "Toy Story 2",
                "Malcolm X",
                "Size 2",
                "iPhone x",
                "0 milk",
                "100 balloons",
                "1,000g flour",
                "12345g flour",
                "2.5 milk",
                "1.5 dozen eggs",
                "2.555 kg rice",
                "2️⃣ milk",
                "٢ milk",
            )
        for (text in notAmounts) assertNull(TypedAmount.parse(text), text)
    }

    @Test
    fun theLimits() {
        assertEquals(typed("pegs", 99.0), TypedAmount.parse("99 pegs"))
        assertNull(TypedAmount.parse("100 pegs"))
        assertEquals(typed("flour", 9999.0, "g"), TypedAmount.parse("9999g flour"))
        assertNull(TypedAmount.parse("10000g flour"))
        assertEquals(typed("pegs", 99.0), TypedAmount.parse("pegs x99"))
        assertNull(TypedAmount.parse("pegs x100"))
        assertNull(TypedAmount.parse("pegs x0"))
    }

    @Test
    fun toDoListsKeepTheNumberInTheName() {
        assertFalse(TypedAmount.applies(ListType.TODO))
        for (type in listOf(ListType.GROCERY, ListType.PACKING, ListType.GIFT, ListType.GENERAL)) {
            assertTrue(TypedAmount.applies(type), type.raw)
        }
    }
}
