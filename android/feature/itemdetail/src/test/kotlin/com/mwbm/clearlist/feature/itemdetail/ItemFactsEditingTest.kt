package com.mwbm.clearlist.feature.itemdetail

import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.model.ListItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale
import java.util.UUID

/** The detail editor's rules (V2 A12): what a draft saves, where it goes, and what is never written over. */
class ItemFactsEditingTest {
    private val item = ListItem(id = UUID.randomUUID(), name = "Lamp")

    private fun facts(text: String) = (ItemFacts.read(text) as ItemFacts.Reading.Facts).facts

    private fun ItemFacts.values() = fields.map { it.label to it.value }

    @Test
    fun `each kind of value is saved as the person's own`() {
        val drafts =
            listOf(
                DetailDraft(name = "Colour", text = "Blue"),
                DetailDraft(name = "Width", kind = "number", text = "12,5", unit = "cm"),
                DetailDraft(name = "Cost", kind = "money", text = "4,50", currency = "eur"),
                DetailDraft(name = "Boxed", kind = "flag", flag = false),
                DetailDraft(name = "Bought", kind = "date", day = "2026-03-02"),
                DetailDraft(name = "Maker", kind = "link", text = "example.com/a"),
            )
        val saved = drafts.fold(ItemFacts()) { facts, draft -> checkNotNull(facts.saving(draft, Locale.GERMANY)) }
        assertEquals(
            listOf(
                "Colour" to ItemFacts.Value.Text("Blue"),
                "Width" to ItemFacts.Value.Number("12.5", "cm"),
                "Cost" to ItemFacts.Value.Money(450, "EUR"),
                "Boxed" to ItemFacts.Value.Flag(false),
                "Bought" to ItemFacts.Value.Date(ItemFacts.When("2026-03-02")),
                "Maker" to ItemFacts.Value.Link("https://example.com/a"),
            ),
            saved.values(),
        )
        assertEquals(setOf(ItemFacts.Basis.YOU), saved.fields.map { it.basis }.toSet())
    }

    @Test
    fun `a value that doesn't read is refused`() {
        assertNull(ItemFacts().saving(DetailDraft(text = "Blue"), Locale.UK))
        assertNull(ItemFacts().saving(DetailDraft(name = "Width", kind = "number", text = "wide"), Locale.UK))
        assertNull(ItemFacts().saving(DetailDraft(name = "Cost", kind = "money", text = "4", currency = "pounds"), Locale.UK))
    }

    @Test
    fun `a date with a role is a date that can remind, and a new day keeps its time and zone`() {
        val added = checkNotNull(ItemFacts().saving(DetailDraft(kind = "date", day = "2027-01-02", role = ItemFacts.DateRole.EXPIRES), Locale.UK))
        assertEquals(ItemFacts.DateRole.EXPIRES, added.dates.single().role)
        val timed =
            facts("""{"v":1,"dates":[{"id":"d1","role":"starts","start":"2027-01-02T19:30","zone":"Europe/Paris","basis":"printed"}]}""")
        val draft = checkNotNull(draftFor("dates:d1", timed, "GBP", Locale.UK)).copy(day = "2027-01-09")
        val moved = checkNotNull(timed.saving(draft, Locale.UK)).dates.single()
        assertEquals("2027-01-09T19:30", moved.date.start)
        assertEquals("Europe/Paris", moved.date.zone)
        assertEquals(ItemFacts.Basis.YOU, moved.basis)
    }

    @Test
    fun `this is right and remove`() {
        val read = facts("""{"v":1,"fields":[{"id":"f1","label":"Size","kind":"text","text":"L","basis":"guessed"}]}""")
        assertEquals(ItemFacts.Basis.YOU, read.changed("fields:f1", DetailChange.CONFIRM).fields.single().basis)
        assertEquals(Changed(null), changedFacts(read.stored) { it.changed("fields:f1", DetailChange.REMOVE) })
    }

    @Test
    fun `details from a newer version are never written over`() {
        assertNull(changedFacts("""{"v":2}""") { it.saving(DetailDraft(name = "Size", text = "L"), Locale.UK) })
        assertNotNull(changedFacts("nonsense") { it.saving(DetailDraft(name = "Size", text = "L"), Locale.UK) })
    }

    @Test
    fun `a link, a price and notes go where the item already keeps them, while that place is empty`() {
        fun place(
            draft: DetailDraft,
            on: ListItem = item,
        ) = ownPlace(draft, on, "GBP", Locale.UK, "Link", "Price", "Notes")?.invoke(on)

        assertEquals("https://example.com/a", place(DetailDraft(kind = "link", text = "example.com/a"))?.link)
        assertEquals(4.5, place(DetailDraft(name = "price", kind = "money", text = "4.50", currency = "GBP"))?.estimatedPrice)
        assertEquals("Ask first", place(DetailDraft(name = "Notes", text = "Ask first"))?.notes)
        assertNull(place(DetailDraft(name = "Price", kind = "money", text = "4", currency = "EUR")))
        assertNull(place(DetailDraft(kind = "link", text = "example.com/b"), item.copy(link = "https://example.com/a")))
        assertNull(place(DetailDraft(name = "Shop", kind = "link", text = "example.com/b")))
    }

    @Test
    fun `a typed value picks its own kind until the person picks one`() {
        val money = DetailDraft(text = "€4.50").guessed("GBP", "Yes", "No")
        assertEquals(Triple("money", "EUR", "4.50"), Triple(money.kind, money.currency, money.text))
        assertEquals(false, DetailDraft(text = "no").guessed("GBP", "Yes", "No").flag)
        assertEquals("2027-01-02", DetailDraft(text = "2027-01-02").guessed("GBP", "Yes", "No").day)
    }

    @Test
    fun `add detail suggests the names other items of the list use, the most used first`() {
        fun with(vararg names: String) =
            ListItem(
                id = UUID.randomUUID(),
                name = "x",
                factsJson =
                    names.foldIndexed(ItemFacts()) { _, facts, name -> checkNotNull(facts.setField(name, ItemFacts.Value.Text("1"))) }.stored,
            )
        val mine = with("Colour")
        val items = listOf(mine, with("Size", "colour"), with("Room", "Size"))
        assertEquals(listOf("Size", "Room"), detailNames(items, mine))
    }
}
