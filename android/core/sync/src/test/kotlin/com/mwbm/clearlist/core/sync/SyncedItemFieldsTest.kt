package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.serialization.json.JsonNull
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
    )
}
