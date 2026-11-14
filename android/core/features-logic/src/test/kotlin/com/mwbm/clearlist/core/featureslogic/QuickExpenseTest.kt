package com.mwbm.clearlist.core.featureslogic

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Ports of iOS QuickExpenseTests (ClearlistTests/QuickExpenseTests.swift; holiday plan M8, docs/plans/designs/M8-balances.md
 * §2.7, §6, §11.2), the pure parts: one line split equally or by shares as parts of one unit, then [BillMath.split] with its
 * own tie-breaking. The store tests (T9) join these. Runs on ART too, through :compat:device.
 */
class QuickExpenseTest {
    private val file = BalanceVectorFile.shared

    /** The expense as the stores save it: one line (c1), a place per person (a1, a2, …) and their parts. */
    private fun input(
        expense: QuickExpense,
        bill: String = "b1",
    ): BillMath.Input {
        val draft = expense.draft()
        val people = expense.people.indices.map { file.id("a${it + 1}") }
        val line = BillMath.Line(file.id("c1"), 0, 1, draft.lines[0].totalMinor)
        return BillMath.Input(
            billId = file.id(bill),
            participants = people,
            lines = listOf(line),
            claims = people.zip(expense.parts()).map { (person, parts) -> BillMath.Claim(line.id, person, parts) },
        )
    }

    /** iOS QuickExpenseTests.theTaxiSplitsAsTheVectorSays. */
    @Test
    fun `the taxi splits as the vector says`() {
        // B1: £40.00 three ways on bill b1, paid by Me: the extra penny goes to Sam by rank.
        val taxi =
            QuickExpense(
                name = "Taxi",
                amountMinor = 4000,
                currency = "GBP",
                date = "2026-11-12",
                payer = BillPerson.Me,
                people = listOf(BillPerson.Me, BillPerson.Member(file.userId("e2")), BillPerson.Member(file.userId("e3"))),
                weights = null,
            )
        assertEquals(emptyList(), taxi.validate())
        val result = assertNotNull(BillMath.split(input(taxi)))
        assertEquals(0L, result.unclaimed.total)
        assertEquals(listOf(1333L, 1334L, 1333L), listOf("a1", "a2", "a3").map { result.shares[file.id(it)]?.total })
        // The same as the shared vector's claims and nets.
        val b1 = file.vector("B1")
        assertEquals(taxi.parts(), b1.bills[0].claims.map { it.parts })
        assertEquals(-1334L, file.ledger(b1).nets["GBP"]?.get(file.key("m:e2")))
        // £30.00 three ways is exact whatever the ids (the UI test's case).
        val exact = assertNotNull(BillMath.split(input(taxi.copy(amountMinor = 3000), bill = "b9")))
        assertEquals(listOf(1000L, 1000L, 1000L), exact.shares.values.map { it.total })
    }

    /** iOS QuickExpenseTests.sharesBecomeParts. */
    @Test
    fun `shares become parts`() {
        for (vector in file.parts) {
            val people = vector.weights.indices.map { BillPerson.Guest("Guest $it") }
            val expense = QuickExpense("Rent", 100_000, "GBP", "2026-11-12", BillPerson.Me, people, vector.weights)
            assertEquals(vector.parts, expense.parts(), "${vector.weights}")
            assertEquals(emptyList(), expense.validate(), "${vector.weights}")
            // Parts cover the line, so the whole amount is owed and nothing is left unclaimed.
            val result = assertNotNull(BillMath.split(input(expense)))
            assertEquals(0L, result.unclaimed.total, "${vector.weights}")
            assertEquals(100_000L, result.shares.values.sumOf { it.total }, "${vector.weights}")
        }
        // £100.00 by shares 2 : 1 : 1.
        val byShares =
            QuickExpense(
                "Groceries",
                10_000,
                "GBP",
                "2026-11-12",
                BillPerson.Me,
                listOf(BillPerson.Me, BillPerson.Guest("Sam"), BillPerson.Guest("Alex")),
                listOf(2, 1, 1),
            )
        val result = assertNotNull(BillMath.split(input(byShares)))
        assertEquals(listOf(5000L, 2500L, 2500L), listOf("a1", "a2", "a3").map { result.shares[file.id(it)]?.total })
        // A share past 99 doesn't save.
        assertEquals(listOf(QuickExpense.Problem.SHARES), byShares.copy(weights = listOf(100, 1, 1)).validate())
    }

    /** iOS QuickExpenseTests.aNewExpensesPlacesAreDerivedAsOnAndroid: the same SHA-256 derivation, the same ids (M8 milestone review). */
    @Test
    fun `a new expense's places are derived as on iOS`() {
        val bill = java.util.UUID.fromString("00000000-0000-4000-8000-0000000000B1")
        assertEquals("8bd7de19-06bf-4246-bc29-1eec1289fcfc", ExpenseForm.placeId(bill, BillPerson.Me).toString())
        assertEquals(
            "d26f0f6c-8864-42fb-9c28-f7cd065a742e",
            ExpenseForm.placeId(bill, BillPerson.Member("AAAAAAAA-0000-0000-0000-000000000002")).toString(),
        )
        assertEquals("199c8ba9-b7cd-4daf-afa8-0c881a8632da", ExpenseForm.placeId(bill, BillPerson.Guest("Sam")).toString())
        assertTrue(
            ExpenseForm.placeId(java.util.UUID.randomUUID(), BillPerson.Guest("Sam")) != ExpenseForm.placeId(bill, BillPerson.Guest("Sam")),
        )
    }
}
