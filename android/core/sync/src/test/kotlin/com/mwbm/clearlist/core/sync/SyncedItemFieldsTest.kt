package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.LinkPriceBaseline
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of iOS `SyncedItemFieldsTests` (SyncMergeAndMoneyTests.swift) and the item-level bound tests. */
class SyncedItemFieldsTest {
    private val milk = ListItem(name = "Milk", quantity = 1.0, category = AisleCategory.DAIRY, sortOrder = 0)

    private fun fields(configure: (ListItem) -> ListItem = { it }) = SyncedItemFields.from(configure(milk))

    private fun utc(text: String) = Instant.parse(text)

    @Test
    fun `without a base the remote version wins`() {
        val remote = fields { it.copy(name = "Oat Milk") }
        val local = fields { it.copy(quantity = 3.0) }
        assertEquals(remote, remote.merging(local, since = null))
    }

    @Test
    fun `local edits survive an unrelated remote change`() {
        val merged = fields { it.copy(name = "Oat Milk") }.merging(fields { it.copy(quantity = 3.0) }, since = fields())
        assertEquals("Oat Milk", merged.name)
        assertEquals(3.0, merged.quantity)
    }

    @Test
    fun `checked state travels with who and when`() {
        val local = fields { it.copy(isChecked = true, checkedBy = "Xav", checkedAt = Instant.ofEpochSecond(1_700_000_000)) }
        val merged = fields { it.copy(notes = "semi-skimmed") }.merging(local, since = fields())
        assertTrue(merged.isChecked)
        assertEquals("Xav", merged.checkedBy)
        assertEquals(1_700_000_000L, merged.checkedAt)
        assertEquals("semi-skimmed", merged.notes)
    }

    @Test
    fun `patch contains only changed columns`() {
        val patch = fields { it.copy(quantity = 2.0, notes = null, estimatedPrice = 1.25) }.changes(since = fields())
        assertEquals(setOf("quantity", "price"), patch.keys)
        assertEquals(2.0, patch.getValue("quantity").jsonPrimitive.double)
        assertEquals(1.25, patch.getValue("price").jsonPrimitive.double)
    }

    @Test
    fun `clearing a field sends null`() {
        val patch = fields { it.copy(notes = null) }.changes(since = fields { it.copy(notes = "2 pints") })
        assertEquals(JsonNull, patch["notes"])
    }

    @Test
    fun `checking sends all three check columns`() {
        val patch = fields { it.copy(isChecked = true, checkedBy = "Sam", checkedAt = Instant.now()) }.changes(since = fields())
        assertTrue(patch.getValue("is_checked").jsonPrimitive.boolean)
        assertEquals("Sam", patch.getValue("checked_by").jsonPrimitive.content)
        assertTrue(patch.getValue("checked_at").jsonPrimitive.isString)
    }

    @Test
    fun `sub-second timestamp differences are not edits`() {
        val whole = Instant.ofEpochSecond(1_700_000_000)
        val a = fields { it.copy(isChecked = true, checkedAt = whole) }
        val b = fields { it.copy(isChecked = true, checkedAt = whole.plusMillis(400)) }
        assertEquals(a, b)
        assertTrue(b.changes(since = a).isEmpty())
    }

    @Test
    fun `apply writes merged values to the item`() {
        val target = fields { it.copy(name = "Butter", quantity = 2.0, isChecked = true) }
        val item = target.applyTo(ListItem(name = "Milk", category = AisleCategory.DAIRY))
        assertEquals("Butter", item.name)
        assertEquals(2.0, item.quantity)
        assertTrue(item.isChecked)
        assertEquals(target, SyncedItemFields.from(item))
    }

    @Test
    fun `an unknown remote category or missing emoji keeps the local one`() {
        val local = milk.copy(emoji = "🐄")
        val remote = row(category = "deli", emoji = null)
        val fields = SyncedItemFields.from(remote, fallback = local)
        assertEquals("dairy", fields.category)
        assertEquals("🐄", fields.emoji)
        assertEquals("🐄", SyncedItemFields.from(row(emoji = ""), fallback = local).emoji)
        assertEquals(
            AisleCategory.DAIRY,
            SyncedItemFields(
                name = "x",
                emoji = "",
                quantity = 1.0,
                unit = "each",
                category = "deli",
                isChecked = false,
                sortOrder = 0,
            ).applyTo(local).category,
        )
    }

    /** iOS ServerBoundsClampTests: non-finite or out-of-range remote numbers are clamped before reaching the item. */
    @Test
    fun `remote quantities and prices are clamped`() {
        listOf(-3.0 to 0.0, 250_000.0 to 100_000.0, 2.5 to 2.5, 0.0 to 0.0).forEach { (incoming, expected) ->
            val fields = SyncedItemFields.from(row(quantity = incoming), milk)
            assertEquals(expected, fields.quantity, "remote quantity $incoming")
            assertEquals(expected, fields.applyTo(milk).quantity)
        }
        // iOS Cycle1SyncEngineTests.pricesMustBeFiniteAndNonNegative.
        assertNull(SyncedItemFields.from(row(price = Double.NaN), milk).price)
        assertNull(SyncedItemFields.from(row(price = Double.POSITIVE_INFINITY), milk).price)
        assertEquals(0.0, SyncedItemFields.from(row(price = -4.0), milk).price)
        assertEquals(3.49, SyncedItemFields.from(row(price = 3.49), milk).price)
        assertNull(SyncedItemFields.from(row(price = null), milk).price)
    }

    @Test
    fun `decoded rows outside the app's range are clamped`() {
        val json =
            """
            {"id":"${UUID.randomUUID()}","list_id":"${UUID.randomUUID()}","name":"Eggs","emoji":null,
             "quantity":999999.99,"unit":"each","category":"dairy","sort_order":0,"is_checked":false,
             "price":-2.5,"updated_at":"2026-09-27T10:00:00.123456+00:00","some_new_column":true}
            """.trimIndent()
        val fields = SyncedItemFields.from(SyncJson.decodeFromString<RemoteListItem>(json), ListItem(name = "Eggs"))
        assertEquals(100_000.0, fields.quantity)
        assertEquals(0.0, fields.price)
    }

    /** iOS Round2SyncTests: absurd dates survive every sync path (Instant can't be NaN, so the extremes stand in). */
    @Test
    fun `every sync path survives an absurd checked-at`() {
        listOf(Instant.MAX, Instant.MIN, Instant.ofEpochSecond(-62_135_596_800)).forEach { date ->
            val item = milk.copy(isChecked = true, checkedAt = date)
            val fields = SyncedItemFields.from(item)
            SyncJson.encodeToString(fields.fullBodyFields())
            SyncJson.encodeToString(fields.changes(since = fields.copy(isChecked = false)))
            SyncJson.encodeToString(SupabaseRows.item(item, UUID.randomUUID(), null))
            assertEquals(fields, SyncedItemFields.from(fields.applyTo(item)))
        }
    }

    @Test
    fun `a remote checked-at outside the range is clamped`() {
        assertEquals(0L, SyncedItemFields.from(row(checkedAt = "1900-01-01T00:00:00Z"), milk).checkedAt)
    }

    /** iOS CollaborationExtrasTests.dueDatesSyncAsAWholeSecondAndOnlyOnceSet. */
    @Test
    fun `due dates sync as a whole second and only once set`() {
        val cake = ListItem(name = "Cake")
        val none = SyncedItemFields.from(cake)
        assertFalse("due_at" in none.fullBodyFields())
        val due = SyncedItemFields.from(cake.copy(dueDate = utc("2026-10-25T18:00:00Z").plusMillis(400)))
        assertEquals(1_792_951_200L, due.dueAt)
        assertEquals(JsonPrimitive("2026-10-25T18:00:00Z"), due.fullBodyFields()["due_at"])
        assertTrue(
            due
                .changes(since = none)
                .getValue("due_at")
                .jsonPrimitive.isString,
        )
        assertEquals(JsonNull, none.changes(since = due)["due_at"])
        val merged = none.copy(name = "Chocolate cake").merging(due, since = none)
        assertEquals("Chocolate cake", merged.name)
        assertEquals(due.dueAt, merged.dueAt)
        assertEquals(utc("2026-10-25T18:00:00Z"), merged.applyTo(ListItem(name = "Cake")).dueDate)
        assertEquals(1_792_951_200L, SyncedItemFields.from(row(dueAt = "2026-10-25T18:00:00+00:00"), cake).dueAt)
    }

    /** iOS ListAssignmentsTests.assigneeSyncsAsOneFieldAndOnlyWhenSet and remoteRowsReadTheAssignee…. */
    @Test
    fun `assignee syncs as one field and only when set`() {
        val cake = ListItem(name = "Cake")
        val unassigned = SyncedItemFields.from(cake)
        assertFalse("assignee_id" in unassigned.fullBodyFields() || "assignee_name" in unassigned.fullBodyFields())
        val sam = SyncedItemFields.from(cake.copy(assignedTo = "Sam", assignedToUserId = "S-ID"))
        assertEquals(JsonPrimitive("s-id"), sam.fullBodyFields()["assignee_id"])
        assertEquals(JsonPrimitive("Sam"), sam.fullBodyFields()["assignee_name"])
        val patch = sam.changes(since = unassigned)
        assertEquals(setOf("assignee_id", "assignee_name"), patch.keys)
        val cleared = unassigned.changes(since = sam)
        assertEquals(JsonNull, cleared["assignee_id"])
        assertEquals(JsonNull, cleared["assignee_name"])
        val lily = SyncedItemFields.from(cake.copy(assignedTo = "Lily"))
        val merged = unassigned.copy(name = "Chocolate cake").merging(lily, since = unassigned)
        assertEquals("Chocolate cake", merged.name)
        assertEquals("Lily", merged.assigneeName)
        assertNull(merged.assigneeId)
        val copy = merged.applyTo(ListItem(name = "Cake"))
        assertEquals("Lily", copy.assignedTo)
        assertNull(copy.assignedToUserId)
        val read = SyncedItemFields.from(row(assigneeId = "A-ID", assigneeName = "Olive"), cake)
        assertEquals("a-id", read.assigneeId)
        assertEquals("Olive", read.assigneeName)
    }

    /** iOS Cycle2 ServerBoundsTests.modelsAreBroughtWithinTheServersColumns (item part) and JournalNumberSanitising (fields part). */
    @Test
    fun `items are brought within the server's columns`() {
        val fitted =
            ListItem(
                name = "n".repeat(1200),
                notes = "x".repeat(12_000),
                estimatedPrice = 1e12,
                quantity = Double.NaN,
            ).fitServerBounds()
        assertEquals(ServerBounds.NAME_LENGTH, fitted.name.length)
        assertEquals(ServerBounds.NOTES_LENGTH, fitted.notes?.length)
        assertEquals(ServerBounds.MAX_AMOUNT, fitted.estimatedPrice)
        assertEquals(1.0, fitted.quantity)
        val fine = ListItem(name = "Eggs", quantity = 12.0, notes = "free range", estimatedPrice = 3.2)
        assertEquals(fine, fine.fitServerBounds())
        val odd = SyncedItemFields.from(milk.copy(quantity = Double.NaN, estimatedPrice = Double.POSITIVE_INFINITY))
        assertEquals(1.0, odd.quantity)
        assertNull(odd.price)
        assertEquals(odd, SyncedItemFields.from(milk.copy(quantity = Double.NaN, estimatedPrice = Double.POSITIVE_INFINITY)))
        assertEquals(odd, SyncJson.decodeFromString<SyncedItemFields>(SyncJson.encodeToString(odd)))
    }

    @Test
    fun `timestamps go out as whole-second Z strings`() {
        val fields = fields { it.copy(isChecked = true, checkedAt = SupabaseTimestamp.parse("2026-10-14T09:30:15.654321+00:00")) }
        assertEquals(JsonPrimitive("2026-10-14T09:30:15Z"), fields.fullBodyFields()["checked_at"])
    }

    private fun row(
        quantity: Double = 1.0,
        price: Double? = null,
        category: String = "dairy",
        emoji: String? = "🥛",
        checkedAt: String? = null,
        dueAt: String? = null,
        assigneeId: String? = null,
        assigneeName: String? = null,
        link: String? = null,
    ) = RemoteListItem(
        id = UUID.randomUUID().toString(),
        listId = UUID.randomUUID().toString(),
        name = "Milk",
        emoji = emoji,
        quantity = quantity,
        unit = "each",
        category = category,
        sortOrder = 0,
        isChecked = checkedAt != null,
        checkedAt = checkedAt,
        price = price,
        updatedAt = "2026-10-06T12:00:00Z",
        dueAt = dueAt,
        assigneeId = assigneeId,
        assigneeName = assigneeName,
        link = link,
    )

    // Links on items (holiday plan M1): ports of iOS ItemLinkTests (ItemLinkTests.swift:113-289).

    private val kettle = "https://example.com/kettle"

    /** A link of exactly [ofLength] Unicode scalars. */
    private fun link(ofLength: Int): String {
        val base = "https://example.com/"
        return base + "a".repeat(ofLength - base.length)
    }

    /** iOS `ItemLinkTests.serverBoundsKeepValidLinksAndDropOthers`. */
    @Test
    fun `server bounds keep valid links and drop others`() {
        assertEquals(2048, ServerBounds.LINK_LENGTH)
        assertNull(ServerBounds.link(null))
        assertEquals(kettle, ServerBounds.link(kettle))
        // Within the server's CHECK though not normal: kept as it is.
        assertEquals("https://Example.COM:443/x", ServerBounds.link("https://Example.COM:443/x"))
        assertEquals(link(ofLength = 2048), ServerBounds.link(link(ofLength = 2048)))
        // Counted in scalars, not UTF-16 units: 2048 of them with an emoji in the path still fit.
        val emoji = link(ofLength = 2047) + "🍎"
        assertEquals(emoji, ServerBounds.link(emoji))
        // Exactly 2048 code points with three emoji in the path fit; one more is dropped (the server's CHECK counts code points).
        val emojis = link(ofLength = 2045) + "🍎🍏🍐"
        assertEquals(emojis, ServerBounds.link(emojis))
        assertNull(ServerBounds.link(emojis + "a"))
        // Dropped, never cut: a cut URL is another page.
        assertNull(ServerBounds.link(link(ofLength = 2049)))
        for (bad in listOf(
            "http://example.com/",
            "HTTPS://example.com/",
            "https://example.com/a b",
            "https://example.com/\n",
            "https://example.com/\u200B",
            "https://example.com/\u0085",
            "https://example.com\\x",
            "",
        )) {
            assertNull(ServerBounds.link(bad), "\"$bad\"")
        }
        // Brought within bounds where items are written.
        val item = ListItem(name = "Kettle", link = "https://example.com/a b")
        assertNull(SyncedItemFields.from(item).link)
        assertNull(item.fitServerBounds().link)
        assertEquals(kettle, item.copy(link = kettle).fitServerBounds().link)
    }

    /** iOS `ItemLinkTests.linksSyncOnlyOnceSetAndClearAsNull`. */
    @Test
    fun `links sync only once set and clear as null`() {
        val item = ListItem(name = "Kettle")
        val none = SyncedItemFields.from(item)
        assertNull(none.link)
        assertFalse("link" in none.fullBodyFields())
        assertFalse("link" in SupabaseRows.item(item, UUID.randomUUID(), null))
        val linked = SyncedItemFields.from(item.copy(link = kettle))
        assertEquals(JsonPrimitive(kettle), linked.fullBodyFields()["link"])
        assertEquals(JsonPrimitive(kettle), SupabaseRows.item(item.copy(link = kettle), UUID.randomUUID(), null)["link"])
        // An edit PATCHes the link alone; clearing sends an explicit null.
        assertEquals(setOf("link"), linked.changes(since = none).keys)
        assertEquals(JsonPrimitive(kettle), linked.changes(since = none)["link"])
        assertEquals(setOf("link"), none.changes(since = linked).keys)
        assertEquals(JsonNull, none.changes(since = linked)["link"])
        assertTrue(linked.changes(since = linked).isEmpty())
        // A collaborator's rename keeps this device's new link…
        val renamed = none.copy(name = "Electric kettle")
        val merged = renamed.merging(linked, since = none)
        assertEquals("Electric kettle", merged.name)
        assertEquals(kettle, merged.link)
        // …and their new link wins when this device didn't touch it…
        val relinked = linked.copy(link = "https://example.org/other")
        assertEquals("https://example.org/other", relinked.merging(linked, since = linked).link)
        // …while a local removal survives their rename.
        val removed = linked.copy(name = "Electric kettle").merging(none, since = linked)
        assertEquals("Electric kettle", removed.name)
        assertNull(removed.link)
        // Applied to the model, both ways.
        val copy = merged.applyTo(ListItem(name = "Kettle"))
        assertEquals(kettle, copy.link)
        assertEquals("Electric kettle", copy.name)
        assertNull(removed.applyTo(copy).link)
    }

    /** iOS `ItemLinkTests.remoteRowsCarryLinksAndOlderServersSendNone`. */
    @Test
    fun `remote rows carry links and older servers send none`() {
        fun row(extra: String): RemoteListItem =
            SyncJson.decodeFromString(
                """{"id":"${UUID.randomUUID()}","list_id":"${UUID.randomUUID()}","name":"Kettle",""" +
                    """"quantity":1,"unit":"each","category":"other","sort_order":0,"is_checked":false,""" +
                    """"updated_at":"2026-11-07T09:00:00Z"$extra}""",
            )
        val local = ListItem(name = "Kettle")
        val linked = row(""","link":"https://example.com/kettle"""")
        assertEquals(kettle, linked.link)
        assertEquals(kettle, SyncedItemFields.from(linked, local).link)
        assertNull(row(""","link":null""").link)
        // A server before 20261107120000 has no such key.
        val older = row("")
        assertNull(older.link)
        assertNull(SyncedItemFields.from(older, local).link)
        // A link another client stored outside the bounds is dropped on arrival.
        assertNull(SyncedItemFields.from(row(""","link":"http://example.com/""""), local).link)
    }

    /** iOS `ItemLinkTests.bulkUpsertsGroupRowsWithTheSameColumns` (design §0: PostgREST's PGRST102). */
    @Test
    fun `bulk upserts group rows with the same columns`() {
        assertTrue(SupabaseRows.columnGroups(emptyList()).isEmpty())

        fun row(vararg fields: Pair<String, String>) = JsonObject(fields.associate { (key, value) -> key to JsonPrimitive(value) })
        val a = row("id" to "a", "name" to "Tea")
        val b = row("id" to "b", "name" to "Kettle", "link" to kettle)
        val c = row("id" to "c", "name" to "Cake", "due_at" to "2026-11-07T18:00:00Z")
        val d = row("id" to "d", "name" to "Milk")
        // The same keys in another order are the same key set.
        val e = row("link" to kettle, "name" to "Toaster", "id" to "e")
        val groups = SupabaseRows.columnGroups(listOf(a, b, c, d, e))
        // One group per key set, in order of first appearance, rows in order.
        assertEquals(
            listOf(listOf("a", "d"), listOf("b", "e"), listOf("c")),
            groups.map { group ->
                group.map { it.getValue("id").jsonPrimitive.content }
            },
        )
        for (group in groups) assertEquals(1, group.map { it.keys }.toSet().size)
        assertEquals(1, SupabaseRows.columnGroups(listOf(a, d)).size)

        // A real list mixing items with and without links, due dates and assignees.
        val listId = UUID.randomUUID()
        val names = listOf("Cups", "Kettle", "Cake", "Plates", "Toaster")
        val items =
            names.mapIndexed { index, name ->
                ListItem(
                    name = name,
                    sortOrder = index,
                    link = kettle.takeIf { name == "Kettle" || name == "Toaster" },
                    dueDate = Instant.ofEpochSecond(1_792_951_200).takeIf { name == "Cake" },
                )
            }
        val rows = SupabaseRows.columnGroups(items.map { SupabaseRows.item(it, listId, "user-1") })
        assertEquals(3, rows.size)
        assertEquals(names.size, rows.sumOf { it.size })
        for (group in rows) assertEquals(1, group.map { it.keys }.toSet().size)
    }

    // The link price (M9e §3; iOS ItemLinkTests, SoleWriterRowsTests, OfflineItemJournalTests): one group of four columns.

    private val readAt = Instant.parse("2026-10-03T09:41:00Z")
    private val kettlePrice = LinkPriceBaseline(2_499, "GBP", readAt, LinkPriceBaseline.key(kettle))
    private val linkPriceColumns = listOf("link_price_minor", "link_price_currency", "link_price_at", "link_price_key")

    private fun priced(price: LinkPriceBaseline? = kettlePrice) =
        SyncedItemFields.from(ListItem(name = "Kettle", link = kettle, linkPrice = price))

    /** iOS `ItemLinkTests.linkPriceMergesAsOneGroup`: never one member's amount with another's currency or key. */
    @Test
    fun `link price merges as one group`() {
        val base = priced()
        // This device's edit of the amount alone, against another member's edit of the currency alone: this device's four.
        val local = base.copy(linkPriceMinor = 1_999)
        val remote = base.copy(name = "Electric kettle", linkPriceCurrency = "EUR")
        val merged = remote.merging(local, since = base)
        assertEquals("Electric kettle", merged.name)
        assertEquals(listOf<Any?>(1_999L, "GBP", readAt.epochSecond, kettlePrice.key), merged.linkPriceGroup())
        // A whole group set here wins over theirs; untouched here, theirs wins; a clear here wins over their change.
        val mine = priced().copy(name = "Kettle")
        val theirs = priced(kettlePrice.copy(amountMinor = 2_199, at = readAt.plusSeconds(60)))
        val none = priced(null)
        assertEquals(mine.linkPriceGroup(), theirs.merging(mine, since = none).linkPriceGroup())
        assertEquals(theirs.linkPriceGroup(), theirs.merging(mine, since = mine).linkPriceGroup())
        assertEquals(listOf(null, null, null, null), theirs.merging(none, since = mine).linkPriceGroup())
        // Their rename keeps this device's group; their clear wins when this device didn't touch it.
        assertEquals(mine.linkPriceGroup(), none.copy(name = "Electric kettle").merging(mine, since = none).linkPriceGroup())
        assertEquals(listOf(null, null, null, null), none.merging(mine, since = mine).linkPriceGroup())
        // Applied to the model as one baseline, all four or none.
        assertEquals(LinkPriceBaseline(1_999, "GBP", readAt, kettlePrice.key), merged.applyTo(ListItem(name = "Kettle")).linkPrice)
        assertNull(none.applyTo(ListItem(name = "Kettle", link = kettle, linkPrice = kettlePrice)).linkPrice)
        assertNull(merged.copy(linkPriceKey = null).applyTo(ListItem(name = "Kettle")).linkPrice)
    }

    /** iOS `ItemLinkTests.linkPriceGoesInFullRowsOnlyOnceSet` (§3.1): a shared list's full row can land on another's row. */
    @Test
    fun `link price goes in full rows only once set`() {
        val listId = UUID.randomUUID()
        val bare = ListItem(name = "Kettle", link = kettle)
        for (row in listOf(SyncedItemFields.from(bare).fullBodyFields(), SupabaseRows.item(bare, listId, "user-1"))) {
            for (column in linkPriceColumns) assertFalse(column in row, column)
        }
        // Once set, all four: the amount a JSON integer, the time a whole-second UTC Z string.
        val item = bare.copy(linkPrice = kettlePrice.copy(at = readAt.plusMillis(750)))
        for (row in listOf(SyncedItemFields.from(item).fullBodyFields(), SupabaseRows.item(item, listId, "user-1"))) {
            val minor = row.getValue("link_price_minor").jsonPrimitive
            assertFalse(minor.isString)
            assertEquals("2499", minor.content)
            assertEquals(JsonPrimitive("GBP"), row["link_price_currency"])
            assertEquals(JsonPrimitive("2026-10-03T09:41:00Z"), row["link_price_at"])
            assertEquals(JsonPrimitive("765ca164ad3e1a8e"), row["link_price_key"])
        }
        // A bulk upsert splits rows with and without it into their own POSTs.
        val groups = SupabaseRows.columnGroups(listOf(SupabaseRows.item(bare, listId, "user-1"), SupabaseRows.item(item, listId, "user-1")))
        assertEquals(2, groups.size)
    }

    /** iOS `SoleWriterRowsTests.soleWriterRowsSendLinkPriceNulls` (API_CONTRACT §5.2, §8). */
    @Test
    fun `sole-writer rows send link price nulls`() {
        // 20261107200100 joins the optional columns, which ROLLOUT pushes before either app ships.
        assertEquals(linkPriceColumns, SyncedItemFields.OPTIONAL_COLUMNS.takeLast(4))
        val listId = UUID.randomUUID()
        val bare = ListItem(name = "Kettle", link = kettle)
        val sole = SupabaseRows.item(bare, listId, "user-1", soleWriter = true)
        for (column in linkPriceColumns) assertEquals(JsonNull, sole[column], column)
        val withPrice = SupabaseRows.item(bare.copy(linkPrice = kettlePrice), listId, "user-1", soleWriter = true)
        assertEquals(JsonPrimitive("GBP"), withPrice["link_price_currency"])
        assertEquals(JsonPrimitive(kettlePrice.key), withPrice["link_price_key"])
        // Every sole-writer row has the same keys, so a backup is one column group.
        assertEquals(sole.keys, withPrice.keys)
        assertEquals(1, SupabaseRows.columnGroups(listOf(sole, withPrice)).size)
    }

    /** iOS `ItemLinkTests.remoteRowsBringTheBaseline`: re-bounded on arrival, all four or none. */
    @Test
    fun `remote rows bring the baseline`() {
        fun row(extra: String): RemoteListItem =
            SyncJson.decodeFromString(
                """{"id":"${UUID.randomUUID()}","list_id":"${UUID.randomUUID()}","name":"Kettle","link":"$kettle",""" +
                    """"quantity":1,"unit":"each","category":"other","sort_order":0,"is_checked":false,""" +
                    """"updated_at":"2026-11-07T09:00:00Z"$extra}""",
            )

        fun group(
            minor: String = "2499",
            currency: String = "\"GBP\"",
            at: String = "\"2026-10-03T09:41:00.123456+00:00\"",
            key: String = "\"${kettlePrice.key}\"",
        ) = ""","link_price_minor":$minor,"link_price_currency":$currency,"link_price_at":$at,"link_price_key":$key"""
        val local = ListItem(name = "Kettle", link = kettle)
        val remote = row(group())
        assertEquals(2_499L, remote.linkPriceMinor)
        assertEquals("2026-10-03T09:41:00.123456+00:00", remote.linkPriceAt)
        val fields = SyncedItemFields.from(remote, local)
        // The server's microseconds are cut to whole seconds, so a round trip isn't an edit.
        assertEquals(listOf<Any?>(2_499L, "GBP", readAt.epochSecond, kettlePrice.key), fields.linkPriceGroup())
        val applied = fields.applyTo(local)
        assertEquals(kettlePrice, applied.linkPrice)
        assertTrue(SyncedItemFields.from(applied).changes(since = fields).isEmpty())
        // A server before 20261107200100 sends none; nulls clear a local one.
        val older = row("")
        assertNull(older.linkPriceMinor)
        assertEquals(listOf(null, null, null, null), SyncedItemFields.from(older, local).linkPriceGroup())
        val cleared = row(group("null", "null", "null", "null"))
        assertNull(SyncedItemFields.from(cleared, local).applyTo(local.copy(linkPrice = kettlePrice)).linkPrice)
        // Part of a group, or any member out of bounds, is none at all.
        for (bad in listOf(
            group(key = "null"),
            group(minor = "0"),
            group(minor = "10000000000"),
            group(currency = "\"gbp\""),
            group(key = "\"${kettlePrice.key.uppercase()}\""),
            group(key = "\"${kettlePrice.key.take(15)}\""),
            group(at = "\"not a time\""),
        )) {
            assertEquals(listOf(null, null, null, null), SyncedItemFields.from(row(bad), local).linkPriceGroup(), bad)
        }
    }

    /** iOS `OfflineItemJournalTests.journalsWithoutLinkPriceDecode`. */
    @Test
    fun `journals without link price decode`() {
        val itemId = UUID.randomUUID()
        val listId = UUID.randomUUID()
        val revision = UUID.randomUUID()
        // A journal written by a build before M9e: no "linkPrice…" key anywhere.
        val fields =
            """{"name":"Kettle","emoji":"","quantity":1,"unit":"each","category":"other","isChecked":false,"sortOrder":0,""" +
                """"link":"$kettle"}"""
        val json =
            """{"entries":{"$itemId":{"listId":"$listId","fields":$fields,"baseline":$fields,"revision":"$revision"}},""" +
                """"acknowledged":{"$itemId":{"listId":"$listId","fields":$fields}},"deletions":{}}"""
        val journal = SyncJson.decodeFromString<OfflineItemJournal>(json)
        val entry = journal.entry(itemId)!!
        assertEquals(kettle, entry.fields.link)
        assertEquals(listOf(null, null, null, null), entry.fields.linkPriceGroup())
        assertEquals(listOf(null, null, null, null), entry.baseline?.linkPriceGroup())
        // A saved price survives the round trip, and the next PATCH carries the group.
        journal.record(
            itemId,
            listId,
            entry.fields.copy(
                linkPriceMinor = 2_499,
                linkPriceCurrency = "GBP",
                linkPriceAt = readAt.epochSecond,
                linkPriceKey = kettlePrice.key,
            ),
            entry.baseline,
        )
        val again = SyncJson.decodeFromString<OfflineItemJournal>(SyncJson.encodeToString(journal)).entry(itemId)!!
        assertEquals(listOf<Any?>(2_499L, "GBP", readAt.epochSecond, kettlePrice.key), again.fields.linkPriceGroup())
        assertEquals(linkPriceColumns.toSet(), again.fields.changes(again.baseline!!).keys)
    }

    /** iOS `ItemLinkTests.aLinkChangeAndItsClearedBaselineGoInOnePatch` (§2.6, §3.1). */
    @Test
    fun `a link change and its cleared baseline go in one patch`() {
        val before = priced()
        val other = "https://example.org/other"
        // A new link clears the baseline in the same write: one PATCH with the link and four explicit nulls.
        val relinked = SyncedItemFields.from(ListItem(name = "Kettle", link = other)).changes(since = before)
        assertEquals(setOf("link") + linkPriceColumns, relinked.keys)
        assertEquals(JsonPrimitive(other), relinked["link"])
        for (column in linkPriceColumns) assertEquals(JsonNull, relinked[column], column)
        // Removing the link: the same, with the link null too.
        val removed = SyncedItemFields.from(ListItem(name = "Kettle")).changes(since = before)
        assertEquals(setOf("link") + linkPriceColumns, removed.keys)
        assertEquals(JsonNull, removed["link"])
        for (column in linkPriceColumns) assertEquals(JsonNull, removed[column], column)
        // A rename leaves the group alone; a first price saved later sends the four alone.
        assertEquals(setOf("name"), before.copy(name = "Electric kettle").changes(since = before).keys)
        assertEquals(linkPriceColumns.toSet(), before.changes(since = priced(null)).keys)
        // A link the server would refuse is dropped where items are written, leaving the baseline stale, harmlessly (§2.6);
        // a baseline out of bounds is dropped whole, and its time cut to whole seconds.
        val refused = ListItem(name = "Kettle", link = "https://example.com/a b", linkPrice = kettlePrice).fitServerBounds()
        assertNull(refused.link)
        assertEquals(kettlePrice, refused.linkPrice)
        assertFalse(refused.linkPrice!!.appliesTo(refused.link))
        assertNull(ListItem(name = "Kettle", link = kettle, linkPrice = kettlePrice.copy(key = "x")).fitServerBounds().linkPrice)
        assertEquals(
            kettlePrice,
            ListItem(name = "Kettle", link = kettle, linkPrice = kettlePrice.copy(at = readAt.plusMillis(500))).fitServerBounds().linkPrice,
        )
    }

    private fun SyncedItemFields.linkPriceGroup(): List<Any?> = listOf(linkPriceMinor, linkPriceCurrency, linkPriceAt, linkPriceKey)
}
