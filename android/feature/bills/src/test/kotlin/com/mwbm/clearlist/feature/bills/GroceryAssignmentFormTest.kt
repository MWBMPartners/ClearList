package com.mwbm.clearlist.feature.bills

import com.mwbm.clearlist.core.data.GrocerySplitPrepared
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.feature.bills.BillEditorForm.Assignment
import com.mwbm.clearlist.feature.bills.BillEditorForm.Person
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * The grocery split's editor form (holiday plan M9.9; iOS `GroceryAssignmentFormTests` in BillEditorFormTests.swift): each line starts with
 * the people the matching gave it to, and what is shown and saved follows who is on the bill.
 */
class GroceryAssignmentFormTest {
    private val sam = "00000000-0000-4000-8000-00000000005a"
    private val jo = "00000000-0000-4000-8000-00000000005b"

    /** Milk (Sam's), Bread (shared by You and Jo), Eggs (Pat's, a guest), Rice (nobody's); You, Sam, Jo and Pat on the bill. */
    private fun form(): BillEditorForm {
        val draft =
            BillDraft(
                currency = "GBP",
                source = BillSource.SCAN,
                receiptId = UUID.randomUUID(),
                lines =
                    listOf(
                        BillDraft.Line(name = "Milk", quantity = 1, totalMinor = 175, claimants = listOf(BillPerson.Member(sam))),
                        BillDraft.Line(
                            name = "Bread",
                            quantity = 2,
                            unitPriceMinor = 140,
                            totalMinor = 280,
                            claimants = listOf(BillPerson.Me, BillPerson.Member(jo)),
                        ),
                        BillDraft.Line(name = "Eggs", quantity = 1, totalMinor = 325, claimants = listOf(BillPerson.Guest("Pat"))),
                        BillDraft.Line(name = "Rice", quantity = 1, totalMinor = 99),
                    ),
            )
        val people =
            listOf(
                Person(Person.Key.Me, "You"),
                Person(Person.Key.Member(sam), "Sam"),
                Person(Person.Key.Member(jo), "Jo"),
                Person(Person.Key.Guest("Pat"), "Pat"),
            )
        return BillEditorForm.of(draft, people, GB, GrocerySplitPrepared.GroceryNote(matchedLines = 3, totalLines = 4, offline = false))
    }

    private fun BillEditorForm.text(index: Int): String =
        when (val assignment = assignment(lines[index])) {
            Assignment.Unclaimed -> "Unclaimed"
            is Assignment.One -> assignment.name
            is Assignment.Two -> "${assignment.first} & ${assignment.second}"
            is Assignment.Shared -> "Shared by ${assignment.count}"
        }

    private fun BillEditorForm.names(index: Int): List<String> = assignees(lines[index]).map { it.name }

    private fun BillEditorForm.setIncluded(
        index: Int,
        included: Boolean,
    ): BillEditorForm = copy(people = people.mapIndexed { i, p -> if (i == index) p.copy(included = included) else p })

    private fun BillEditorForm.claimants(): List<List<BillPerson>> = draft(GB).lines.map { it.claimants }

    @Test
    fun `grocery assignments follow who is there`() {
        var form = form()
        assertTrue(form.isGrocerySplit)
        assertEquals(
            listOf(listOf("Sam"), listOf("You", "Jo"), listOf("Pat"), emptyList<String>()),
            form.lines.indices.map { form.names(it) },
        )
        // The draft carries them, and the receipt.
        assertNotNull(form.draft(GB).receiptId)
        assertEquals(
            listOf(
                listOf(BillPerson.Member(sam)),
                listOf(BillPerson.Me, BillPerson.Member(jo)),
                listOf(BillPerson.Guest("Pat")),
                emptyList(),
            ),
            form.claimants(),
        )

        // Sam taken off the bill: his line is unclaimed and goes out so; Bread keeps You and Jo.
        form = form.setIncluded(1, false)
        assertTrue(form.assignees(form.lines[0]).isEmpty())
        assertTrue(form.claimants()[0].isEmpty())
        assertEquals("Unclaimed", form.text(0))
        // Put back, he has it again: the choice was kept.
        form = form.setIncluded(1, true)
        assertEquals(listOf("Sam"), form.names(0))

        // A guest removed from the bill takes her line with her; nobody else's changes.
        form = form.copy(people = form.people.filter { it.key != Person.Key.Guest("Pat") })
        assertEquals(
            listOf(listOf(BillPerson.Member(sam)), listOf(BillPerson.Me, BillPerson.Member(jo)), emptyList(), emptyList()),
            form.claimants(),
        )

        // Choosing: one person, Everyone (all on the bill), Unclaimed; someone off the bill can't be chosen.
        val rice = form.lines[3].id
        form = form.assigning(rice, listOf(Person.Key.Member(sam)))
        assertEquals(listOf("Sam"), form.names(3))
        assertTrue(form.isOnlyAssignee(form.people[1], form.lines[3]))
        form = form.assigningEveryone(rice)
        assertEquals(listOf("You", "Sam", "Jo"), form.names(3))
        assertTrue(form.isEveryoneAssigned(form.lines[3]))
        form = form.assigning(rice, listOf(Person.Key.Guest("Pat"), Person.Key.Me))
        assertEquals("Pat isn't on the bill any more", listOf("You"), form.names(3))
        assertEquals("a person who isn't on the bill isn't given the line, even for later", listOf(Person.Key.Me), form.lines[3].assigned)
        // Everyone is everyone on the bill: Jo off it isn't given the line, and isn't when she's back.
        form = form.setIncluded(2, false).assigningEveryone(rice)
        assertEquals(listOf(Person.Key.Me, Person.Key.Member(sam)), form.lines[3].assigned)
        form = form.setIncluded(2, true)
        assertEquals(listOf("You", "Sam"), form.names(3))
        form = form.assigning(rice, emptyList())
        assertTrue(form.assignees(form.lines[3]).isEmpty())
        assertFalse(form.isEveryoneAssigned(form.lines[3]))
        // A bill that isn't a grocery split has no receipt and no assignments.
        val plain =
            BillDraft(
                currency = "GBP",
                lines = listOf(BillDraft.Line(name = "Milk", quantity = 1, totalMinor = 175, claimants = listOf(BillPerson.Me))),
            )
        val manual = BillEditorForm.of(plain, listOf(Person(Person.Key.Me, "You")), GB, GrocerySplitPrepared.GroceryNote(1, 1, false))
        assertFalse(manual.isGrocerySplit)
        assertNull(manual.grocery)
        assertNull(manual.draft(GB).receiptId)
    }

    @Test
    fun `assignment labels read one, two or shared`() {
        var form = form()
        assertEquals("Unclaimed", form.text(3))
        assertEquals("Sam", form.text(0))
        assertEquals("You & Jo", form.text(1))
        val rice = form.lines[3].id
        form = form.assigning(rice, listOf(Person.Key.Me, Person.Key.Member(sam), Person.Key.Member(jo)))
        assertEquals("Shared by 3", form.text(3))
        form = form.assigning(rice, listOf(Person.Key.Me, Person.Key.Member(sam), Person.Key.Member(jo), Person.Key.Guest("Pat")))
        assertEquals("Shared by 4", form.text(3))
        // Two names are listed in the people's order, whatever order they were chosen in.
        form = form.assigning(rice, listOf(Person.Key.Member(jo), Person.Key.Me))
        assertEquals("You & Jo", form.text(3))
    }

    @Test
    fun `editing a quantity keeps the assignment`() {
        var form = form()
        form = form.copy(lines = form.lines.mapIndexed { i, line -> if (i == 1) line.copy(quantity = 3, totalText = "4.20") else line })
        form = form.copy(lines = form.lines.mapIndexed { i, line -> if (i == 0) line.copy(name = "Whole milk") else line })
        val draft = form.draft(GB)
        assertEquals(3L, draft.lines[1].quantity)
        assertEquals(420L, draft.lines[1].totalMinor)
        assertEquals(140L, draft.lines[1].unitPriceMinor)
        assertEquals(listOf(BillPerson.Me, BillPerson.Member(jo)), draft.lines[1].claimants)
        assertEquals("Whole milk", draft.lines[0].name)
        assertEquals(listOf(BillPerson.Member(sam)), draft.lines[0].claimants)
        // A line cleared of its name is left out, with its people.
        form = form.copy(lines = form.lines.mapIndexed { i, line -> if (i == 2) line.copy(name = "") else line })
        assertEquals(listOf("Whole milk", "Bread", "Rice"), form.draft(GB).lines.map { it.name })
        assertEquals(listOf(BillPerson.Member(sam), BillPerson.Me, BillPerson.Member(jo)), form.draft(GB).lines.flatMap { it.claimants })
    }

    @Test
    fun `a store person's key is its form key`() {
        assertEquals(Person.Key.Me, Person.Key.of(BillPerson.Me))
        assertEquals(Person.Key.Member("abc"), Person.Key.of(BillPerson.Member("ABC")))
        assertEquals(Person.Key.Guest("Pat"), Person.Key.of(BillPerson.Guest("Pat")))
    }
}
