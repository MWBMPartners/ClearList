package com.mwbm.clearlist.feature.itemdetail

import com.mwbm.clearlist.core.data.BuiltInNames
import com.mwbm.clearlist.core.designsystem.component.detailWriting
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
        val added =
            checkNotNull(ItemFacts().saving(DetailDraft(kind = "date", day = "2027-01-02", role = ItemFacts.DateRole.EXPIRES), Locale.UK))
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
    fun `a time printed with no year is kept through an edit`() {
        val read = facts("""{"v":1,"dates":[{"id":"d1","role":"starts","start":"--08-07","time":"10:00","basis":"printed"}]}""")
        val draft = checkNotNull(draftFor("dates:d1", read, "GBP", Locale.UK))
        assertEquals("10:00", draft.time)
        assertEquals(
            "10:00",
            checkNotNull(read.saving(draft, Locale.UK))
                .dates
                .single()
                .date.time,
        )
        val later = checkNotNull(read.saving(draft.copy(time = "11:00"), Locale.UK)).dates.single().date
        assertEquals("--08-07" to "11:00", later.start to later.time)
        assertEquals(
            "2027-08-07T10:00",
            checkNotNull(read.saving(draft.copy(day = "2027-08-07"), Locale.UK))
                .dates
                .single()
                .date.start,
        )
    }

    @Test
    fun `this is right and remove`() {
        val read = facts("""{"v":1,"fields":[{"id":"f1","label":"Size","kind":"text","text":"L","basis":"guessed"}]}""")
        assertEquals(
            ItemFacts.Basis.YOU,
            read
                .changed("fields:f1", DetailChange.CONFIRM)
                .fields
                .single()
                .basis,
        )
        assertEquals(Changed(null), changedFacts(read.stored) { it.changed("fields:f1", DetailChange.REMOVE) })
    }

    @Test
    fun `details from a newer version are never written over`() {
        assertNull(changedFacts("""{"v":2}""") { it.saving(DetailDraft(name = "Size", text = "L"), Locale.UK) })
        assertNotNull(changedFacts("nonsense") { it.saving(DetailDraft(name = "Size", text = "L"), Locale.UK) })
    }

    private val names = BuiltInNames("Price", "Link", "Notes", "Due", "Place")

    @Test
    fun `a link, a price and notes go where the item already keeps them, while that place is empty`() {
        fun kept(
            draft: DetailDraft,
            on: ListItem = item,
        ) = checkNotNull(on.saving(draft, Locale.UK, names, "GBP", isPlan = false))

        assertEquals("https://example.com/a", kept(DetailDraft(kind = "link", text = "example.com/a")).link)
        val priced = kept(DetailDraft(name = "price", kind = "money", text = "4.50", currency = "GBP"))
        assertEquals(4.5, priced.estimatedPrice)
        assertNull(priced.factsJson)
        assertEquals("Ask first", kept(DetailDraft(name = "Notes", text = "Ask first")).notes)
        // Another currency, a place already filled and another name stay as details.
        val euros = kept(DetailDraft(name = "Price", kind = "money", text = "4", currency = "EUR"))
        assertNull(euros.estimatedPrice)
        assertNotNull(euros.factsJson)
        val linked = kept(DetailDraft(kind = "link", text = "example.com/b"), item.copy(link = "https://example.com/a"))
        assertEquals("https://example.com/a", linked.link)
        assertNotNull(linked.factsJson)
        assertNull(kept(DetailDraft(name = "Shop", kind = "link", text = "example.com/b")).link)
    }

    @Test
    fun `a typed value picks its own kind until the person picks one`() {
        val writing = detailWriting(Locale.UK, "GBP", "Yes", "No")
        val money = DetailDraft(text = "€4.50").guessed(writing, Locale.UK)
        assertEquals(Triple("money", "EUR", "4.50"), Triple(money.kind, money.currency, money.text))
        assertEquals(false, DetailDraft(text = "no").guessed(writing, Locale.UK).flag)
        assertEquals("2027-05-04", DetailDraft(text = "4 May 2027").guessed(writing, Locale.UK).day)
    }

    @Test
    fun `add detail suggests the names other items of the list use, the most used first`() {
        fun with(vararg names: String) =
            ListItem(
                id = UUID.randomUUID(),
                name = "x",
                factsJson =
                    names
                        .foldIndexed(
                            ItemFacts(),
                        ) { _, facts, name -> checkNotNull(facts.setField(name, ItemFacts.Value.Text("1"))) }
                        .stored,
            )
        val mine = with("Colour")
        val items = listOf(mine, with("Size", "colour"), with("Room", "Size"))
        assertEquals(listOf("Size", "Room"), detailNames(items, mine).map { it.label })
    }
}
