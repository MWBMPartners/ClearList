package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.ListStats
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS `CrossOutSyncTests` (ios/ClearlistTests/CrossOutTests.swift:48-403, SYNC_SPEC §9.14): how the cross-out
 * pair syncs on shared lists, a merge group of its own beside the check group (docs/plans/designs/M2-cross-out.md §2).
 */
class CrossOutSyncTest {
    private val milk = ListItem(name = "Milk", quantity = 1.0, category = AisleCategory.DAIRY, sortOrder = 0)

    private fun fields(configure: (ListItem) -> ListItem = { it }) = SyncedItemFields.from(configure(milk))

    /** A `list_items` row as PostgREST or realtime sends it, with [extra] JSON members (iOS `remoteRow`). */
    private fun remoteRow(extra: String): RemoteListItem =
        SyncJson.decodeFromString(
            """
            {"id":"${UUID.randomUUID()}","list_id":"${UUID.randomUUID()}","name":"Milk",
             "quantity":1,"unit":"each","category":"dairy","sort_order":0,"is_checked":false,
             "updated_at":"2026-11-07T09:00:00Z"$extra}
            """.trimIndent(),
        )

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    /** iOS `crossOutTravelsWithWhoAndWhen` (CrossOutTests.swift:56-76). */
    @Test
    fun `cross out travels with who and when`() {
        val base = fields()
        val local = fields { it.withCrossedOut(true, "Sam", NINE_AM.plusMillis(600)) }
        assertEquals(NINE_AM_SECONDS, local.crossedOutAt)
        assertEquals("Sam", local.crossedOutBy)
        val remote = fields { it.copy(notes = "semi-skimmed") }

        val merged = remote.merging(local, since = base)
        assertEquals(NINE_AM_SECONDS, merged.crossedOutAt)
        assertEquals("Sam", merged.crossedOutBy)
        assertEquals("semi-skimmed", merged.notes)
        assertFalse(merged.isChecked)

        // A collaborator's cross-out wins when this device didn't touch the pair, and a local restore survives their rename.
        val theirs = fields { it.withCrossedOut(true, "Olive", NINE_AM) }
        assertEquals("Olive", theirs.merging(base, since = base).crossedOutBy)
        val renamed = local.copy(name = "Oat milk")
        val restored = renamed.merging(base, since = local)
        assertEquals("Oat milk", restored.name)
        assertNull(restored.crossedOutAt)
        assertNull(restored.crossedOutBy)
    }

    /** iOS `crossingOutSendsBothColumnsAndRestoringSendsNulls` (CrossOutTests.swift:78-102). */
    @Test
    fun `crossing out sends both columns and restoring sends nulls`() {
        val base = fields()
        val crossed = fields { it.withCrossedOut(true, "Sam", NINE_AM.plusMillis(700)) }
        val patch = crossed.changes(since = base)
        assertEquals(setOf("crossed_out_at", "crossed_out_by"), patch.keys)
        // Whole seconds, UTC Z.
        assertEquals("2026-11-07T09:00:00Z", patch.text("crossed_out_at"))
        assertEquals("Sam", patch.text("crossed_out_by"))
        // Re-signed with the same time: the pair still goes together.
        val resigned = crossed.copy(crossedOutBy = "Olive")
        assertEquals(setOf("crossed_out_at", "crossed_out_by"), resigned.changes(since = crossed).keys)

        val restore = base.changes(since = crossed)
        assertEquals(setOf("crossed_out_at", "crossed_out_by"), restore.keys)
        assertEquals(JsonNull, restore["crossed_out_at"])
        assertEquals(JsonNull, restore["crossed_out_by"])
        // Unsigned (a personal list's backup): the name is an explicit null.
        val unsigned = fields { it.withCrossedOut(true, null, NINE_AM) }
        assertEquals(JsonNull, unsigned.changes(since = base)["crossed_out_by"])
        assertTrue(crossed.changes(since = crossed).isEmpty())
        // No server-owned column, ever.
        for (key in listOf("updated_at", "created_at", "version", "last_modified_by", "last_modified_at", "deleted_at")) {
            assertNull(patch[key], key)
            assertNull(restore[key], key)
        }
    }

    /** iOS `crossOutStaysOutOfFullRowsUntilSet` (CrossOutTests.swift:104-130). */
    @Test
    fun `cross out stays out of full rows until set`() {
        val listId = UUID.randomUUID()
        val item = ListItem(name = "Milk")
        val plain = SyncedItemFields.from(item).fullBodyFields()
        assertFalse("crossed_out_at" in plain || "crossed_out_by" in plain)
        assertFalse("crossed_out_at" in SupabaseRows.item(item, listId, null))

        val crossed = item.withCrossedOut(true, "Sam", NINE_AM)
        val row = SupabaseRows.item(crossed, listId, "user-1")
        assertEquals("2026-11-07T09:00:00Z", row.text("crossed_out_at"))
        assertEquals("Sam", row.text("crossed_out_by"))
        assertNull(row["updated_at"])
        assertNull(row["deleted_at"])

        // A personal list never signs a cross-out: its backup row says null.
        val personal = ClearList(name = "Groceries")
        val mine = ListItem(name = "Bread").toggledCrossedOut(personal, "Xavier", NINE_AM)
        val backup = SupabaseRows.item(mine, personal.id, "user-1")
        assertEquals("2026-11-07T09:00:00Z", backup.text("crossed_out_at"))
        assertEquals(JsonNull, backup["crossed_out_by"])

        // Restored: out of the full row again (the PATCH sends the nulls).
        val restored = crossed.withCrossedOut(false, null, NINE_AM)
        assertFalse("crossed_out_at" in SupabaseRows.item(restored, listId, null))
        assertFalse("crossed_out_by" in SupabaseRows.item(restored, listId, null))
    }

    /** iOS `remoteRowsReadTheCrossOutAndOlderServersSendNone` (CrossOutTests.swift:132-155). */
    @Test
    fun `remote rows read the cross out and older servers send none`() {
        var local = ListItem(name = "Milk", category = AisleCategory.DAIRY)
        val crossed = remoteRow(""","crossed_out_at":"2026-11-07T09:00:00.123456+00:00","crossed_out_by":"Sam"""")
        assertEquals("Sam", crossed.crossedOutBy)
        val incoming = SyncedItemFields.from(crossed, fallback = local)
        assertEquals(NINE_AM_SECONDS, incoming.crossedOutAt)
        assertEquals("Sam", incoming.crossedOutBy)
        local = incoming.applyTo(local)
        assertTrue(local.isCrossedOut)
        assertEquals("Sam", local.crossedOutBy)
        assertEquals(NINE_AM, local.crossedOutAt)

        val cleared = SyncedItemFields.from(remoteRow(""","crossed_out_at":null,"crossed_out_by":null"""), fallback = local)
        assertNull(cleared.crossedOutAt)
        assertNull(cleared.crossedOutBy)
        local = cleared.applyTo(local)
        assertFalse(local.isCrossedOut)
        assertNull(local.crossedOutAt)
        assertNull(local.crossedOutBy)

        // A server before 20261107130000 has no such keys.
        val older = remoteRow("")
        assertNull(older.crossedOutAt)
        assertNull(older.crossedOutBy)
        val fromOlder = SyncedItemFields.from(older, fallback = local)
        assertNull(fromOlder.crossedOutAt)
        assertNull(fromOlder.crossedOutBy)
        // Clamped as `checked_at` is.
        val ancient = remoteRow(""","crossed_out_at":"1900-01-01T00:00:00Z","crossed_out_by":"Sam"""")
        assertEquals(0L, SyncedItemFields.from(ancient, fallback = local).crossedOutAt)
    }

    /** iOS `subSecondCrossOutDifferencesAreNotEdits` (CrossOutTests.swift:157-167). */
    @Test
    fun `sub-second cross out differences are not edits`() {
        val a = fields { it.withCrossedOut(true, "Sam", NINE_AM) }
        val b = fields { it.withCrossedOut(true, "Sam", NINE_AM.plusMillis(400)) }
        assertEquals(a, b)
        assertTrue(b.changes(since = a).isEmpty())
        // Applying the server's whole second keeps this device's sub-second instant.
        val item = ListItem(name = "Milk", category = AisleCategory.DAIRY).withCrossedOut(true, "Sam", NINE_AM.plusMillis(400))
        assertEquals(NINE_AM.plusMillis(400), a.applyTo(item).crossedOutAt)
    }

    /** iOS `checkingACrossedOutItemClearsItInTheSamePatch` (CrossOutTests.swift:169-181). */
    @Test
    fun `checking a crossed out item clears it in the same patch`() {
        val item = ListItem(name = "Milk", category = AisleCategory.DAIRY).withCrossedOut(true, "Olive", NINE_AM)
        val base = SyncedItemFields.from(item)
        // iOS `toggleChecked(by: "Sam")`.
        val ticked = item.withChecked(!item.isChecked, "Sam", NINE_AM.plusSeconds(60))
        assertTrue(ticked.isChecked)
        assertNull(ticked.crossedOutAt)
        assertNull(ticked.crossedOutBy)
        val patch = SyncedItemFields.from(ticked).changes(since = base)
        assertEquals(setOf("is_checked", "checked_by", "checked_at", "crossed_out_at", "crossed_out_by"), patch.keys)
        assertTrue(patch.getValue("is_checked").jsonPrimitive.boolean)
        assertEquals("Sam", patch.text("checked_by"))
        assertTrue(patch.getValue("checked_at").jsonPrimitive.isString)
        assertEquals(JsonNull, patch["crossed_out_at"])
        assertEquals(JsonNull, patch["crossed_out_by"])
    }

    /** iOS `aTickOnOneDeviceAndACrossOutOnAnotherShowAsCollected` (CrossOutTests.swift:183-222): design §2.4 rule 3. */
    @Test
    fun `a tick on one device and a cross out on another show as collected`() {
        val base = fields()
        val local = fields { it.withCrossedOut(true, "Bea", NINE_AM) }
        val remote = fields { it.copy(isChecked = true, checkedBy = "Al", checkedAt = NINE_AM.plusSeconds(60)) }

        // The remote tick wins, so B takes the remote pair too (the trigger cleared it): B sends nothing
        // (`a remote tick takes the remote cross out so nothing is sent`).
        val merged = remote.merging(local, since = base)
        assertTrue(merged.isChecked)
        assertEquals("Al", merged.checkedBy)
        assertNull(merged.crossedOutAt)
        assertNull(merged.crossedOutBy)
        assertTrue(merged.changes(since = remote).isEmpty())

        // B's copy shows as collected.
        val milk = ListItem(name = "Milk", quantity = 1.0, category = AisleCategory.DAIRY, sortOrder = 0)
        val item = merged.applyTo(milk)
        assertEquals(listOf(item.id), ListDetail.collected(listOf(item)).map { it.id })
        assertFalse(item.isCrossedOut)
        assertFalse(item.isOpen)
        val stats = ListStats(listOf(item), null)
        assertEquals(0, stats.uncheckedCount)
        assertEquals(1, stats.countedCount)
        assertEquals(1.0, stats.progress)

        // B's cross-out was already on its way when the tick landed: the trigger drops it, and until then B's copy holds
        // both and still shows as collected (a tick wins).
        val both = remote.copy(crossedOutAt = NINE_AM_SECONDS, crossedOutBy = "Bea")
        val holding = both.applyTo(item)
        assertEquals(listOf(holding.id), ListDetail.collected(listOf(holding)).map { it.id })
        assertFalse(holding.isCrossedOut)
        assertFalse(holding.isOpen)
        val holdingStats = ListStats(listOf(holding), null)
        assertEquals(0, holdingStats.uncheckedCount)
        assertEquals(1, holdingStats.countedCount)
        assertEquals(1.0, holdingStats.progress)

        // B's next pull brings the normalised row and, with nothing unsent, takes it.
        val normalised = remote
        val settled = normalised.merging(SyncedItemFields.from(holding), since = both)
        assertEquals(remote, settled)
        val settledItem = settled.applyTo(holding)
        assertTrue(settledItem.isChecked)
        assertNull(settledItem.crossedOutAt)
        assertNull(settledItem.crossedOutBy)
    }

    /**
     * iOS `aRemoteTickTakesTheRemoteCrossOutSoNothingIsSent` (CrossOutTests.swift:224-277), M2 review item 4: a cross-out
     * the trigger would drop still restamps the row's `last_modified_by`, and the "collected" batch then credits the
     * cross-outer with the other person's tick. So when the remote tick wins, the merge takes the remote pair and nothing
     * is sent.
     */
    @Test
    fun `a remote tick takes the remote cross out so nothing is sent`() {
        val base = fields()
        val crossed = fields { it.withCrossedOut(true, "Bea", NINE_AM) }
        val ticked = fields { it.copy(isChecked = true, checkedBy = "Al", checkedAt = NINE_AM.plusSeconds(60)) }
        val merged = ticked.merging(crossed, since = base)
        assertEquals(ticked, merged)
        assertTrue(merged.changes(since = ticked).isEmpty())

        // The same through the offline journal: the entry has nothing left to send.
        val itemId = UUID.randomUUID()
        val listId = UUID.randomUUID()
        val journal = OfflineItemJournal()
        journal.remember(base, itemId, listId)
        journal.record(itemId, listId, crossed, baseline = null)
        assertEquals(ticked, assertNotNull(journal.merge(ticked, itemId)))
        val entry = assertNotNull(journal.entry(itemId))
        assertTrue(entry.fields.changes(since = assertNotNull(entry.baseline)).isEmpty())

        // Other edits beside the cross-out still survive the tick.
        val kept = ticked.merging(crossed.copy(name = "Oat milk"), since = base)
        assertEquals("Oat milk", kept.name)
        assertTrue(kept.isChecked)
        assertNull(kept.crossedOutAt)
        assertEquals(setOf("name"), kept.changes(since = ticked).keys)

        // Without a remote tick, the local cross-out is kept (a remote note merges in).
        val both = fields { it.copy(notes = "semi-skimmed") }.merging(crossed, since = base)
        assertEquals(NINE_AM_SECONDS, both.crossedOutAt)
        assertEquals("Bea", both.crossedOutBy)
        assertEquals("semi-skimmed", both.notes)
        // An item already checked at the base isn't a new tick: a local clear stays.
        val stale = ticked.copy(crossedOutAt = NINE_AM_SECONDS, crossedOutBy = "Olive")
        val cleared = stale.merging(ticked, since = stale)
        assertNull(cleared.crossedOutAt)
        assertNull(cleared.crossedOutBy)

        // A local tick of a crossed-out item still sends both groups (rule 1), even when a remote rename arrives meanwhile.
        val item =
            ListItem(
                name = "Milk",
                quantity = 1.0,
                category = AisleCategory.DAIRY,
                sortOrder = 0,
            ).withCrossedOut(true, "Olive", NINE_AM)
        val crossedBase = SyncedItemFields.from(item)
        // iOS `toggleChecked(by: "Sam")`.
        val tickedItem = item.withChecked(!item.isChecked, "Sam", NINE_AM.plusSeconds(60))
        val remoteRename = crossedBase.copy(name = "Oat milk")
        val mine = remoteRename.merging(SyncedItemFields.from(tickedItem), since = crossedBase)
        assertTrue(mine.isChecked)
        assertNull(mine.crossedOutAt)
        assertNull(mine.crossedOutBy)
        assertEquals("Oat milk", mine.name)
        assertEquals(
            setOf("is_checked", "checked_by", "checked_at", "crossed_out_at", "crossed_out_by"),
            mine.changes(since = remoteRename).keys,
        )
    }

    /** iOS `offlineCrossOutSurvivesRestartAndMergesARemoteRename` (CrossOutTests.swift:280-309). */
    @Test
    fun `offline cross out survives restart and merges a remote rename`() {
        val itemId = UUID.randomUUID()
        val listId = UUID.randomUUID()
        val item = ListItem(id = itemId, name = "Milk", quantity = 1.0, category = AisleCategory.DAIRY, sortOrder = 0)
        val base = SyncedItemFields.from(item)
        val journal = OfflineItemJournal()
        journal.remember(base, itemId, listId)
        journal.record(itemId, listId, SyncedItemFields.from(item.withCrossedOut(true, "Sam", NINE_AM)), baseline = null)

        // The app is killed offline and relaunched.
        val restored = SyncJson.decodeFromString<OfflineItemJournal>(SyncJson.encodeToString(journal))
        val pending = assertNotNull(restored.entry(itemId))
        assertEquals(NINE_AM_SECONDS, pending.fields.crossedOutAt)
        assertEquals("Sam", pending.fields.crossedOutBy)
        assertEquals(base, pending.baseline)

        // A collaborator renamed it meanwhile.
        val renamed = base.copy(name = "Oat milk")
        val merged = assertNotNull(restored.merge(renamed, itemId))
        assertEquals("Oat milk", merged.name)
        assertEquals(NINE_AM_SECONDS, merged.crossedOutAt)
        assertEquals("Sam", merged.crossedOutBy)
        val entry = assertNotNull(restored.entry(itemId))
        val patch = entry.fields.changes(since = assertNotNull(entry.baseline))
        assertEquals(setOf("crossed_out_at", "crossed_out_by"), patch.keys)
        assertEquals("2026-11-07T09:00:00Z", patch.text("crossed_out_at"))

        restored.acknowledge(itemId, sent = entry)
        assertTrue(restored.entries.isEmpty())
        assertEquals(merged, restored.acknowledged[itemId.toString()]?.fields)
    }

    /** iOS `legacyJournalEntriesWithoutCrossOutKeysStillDecode` (CrossOutTests.swift:311-331). */
    @Test
    fun `legacy journal entries without cross out keys still decode`() {
        // `SyncedItemFields` as builds before cross-outs wrote it.
        val fields =
            """{"name":"Milk","emoji":"","quantity":1,"unit":"each","category":"dairy","isChecked":false,"sortOrder":0,""" +
                """"link":"https://example.com/milk"}"""
        val decoded = SyncJson.decodeFromString<SyncedItemFields>(fields)
        assertNull(decoded.crossedOutAt)
        assertNull(decoded.crossedOutBy)
        assertEquals("https://example.com/milk", decoded.link)

        val itemId = UUID.randomUUID()
        val listId = UUID.randomUUID()
        val revision = UUID.randomUUID()
        val json =
            """{"entries":{"$itemId":{"listId":"$listId","fields":$fields,"baseline":$fields,"revision":"$revision"}},""" +
                """"acknowledged":{"$itemId":{"listId":"$listId","fields":$fields}},"deletions":{}}"""
        val journal = SyncJson.decodeFromString<OfflineItemJournal>(json)
        val entry = assertNotNull(journal.entry(itemId))
        assertNull(entry.fields.crossedOutAt)
        assertNull(entry.baseline?.crossedOutBy)
        assertNull(journal.acknowledged[itemId.toString()]?.fields?.crossedOutAt)
        // Nothing to send for the pair: an old entry's next PATCH never clears a cross-out.
        assertTrue(entry.fields.changes(since = assertNotNull(entry.baseline)).isEmpty())
        assertFalse("crossed_out_at" in entry.fields.fullBodyFields())
    }

    /**
     * iOS `everySyncPathSurvivesAnAbsurdCrossedOutAt` (CrossOutTests.swift:333-351): a companion or an older build can hand
     * over any date, and every shared save and personal backup builds [SyncedItemFields] from it. An [Instant] can't be NaN
     * or infinite, so its extremes stand in, as in `every sync path survives an absurd checked-at`.
     */
    @Test
    fun `every sync path survives an absurd crossed out at`() {
        listOf(Instant.MAX, Instant.ofEpochSecond(1_000_000_000_000), Instant.ofEpochSecond(-62_135_596_800), Instant.MIN)
            .forEach { date ->
                val item = ListItem(name = "Milk").withCrossedOut(true, "Sam", date)
                val fields = SyncedItemFields.from(item)
                // Full-row upserts, field PATCHes and rows encode as ordinary JSON.
                SyncJson.encodeToString(fields.fullBodyFields())
                SyncJson.encodeToString(fields.changes(since = SyncedItemFields.from(ListItem(name = "Milk"))))
                SyncJson.encodeToString(SupabaseRows.item(item, UUID.randomUUID(), null))
                val seconds = assertNotNull(fields.crossedOutAt)
                assertTrue(seconds in 0..ServerBounds.LATEST_EPOCH_SECOND, "$date")
                // Applying server state back keeps fields that round-trip.
                assertEquals(fields, SyncedItemFields.from(fields.applyTo(item)), "$date")
            }
    }

    /** iOS `crossedOutByIsBoundedToTheServerLimit` (CrossOutTests.swift:353-366). */
    @Test
    fun `crossed out by is bounded to the server limit`() {
        val item = ListItem(name = "Milk").withCrossedOut(true, "é".repeat(300), NINE_AM)
        val fields = SyncedItemFields.from(item)
        assertEquals(ServerBounds.DISPLAY_NAME_LENGTH, fields.crossedOutBy?.let { it.codePointCount(0, it.length) })
        val sent = fields.fullBodyFields().text("crossed_out_by")
        assertEquals(200, sent.codePointCount(0, sent.length))
        val fitted = item.fitServerBounds()
        assertEquals(200, fitted.crossedOutBy?.let { it.codePointCount(0, it.length) })
        assertEquals(fields, SyncedItemFields.from(fitted))
        // An emoji is never split.
        val thumbs = item.copy(crossedOutBy = "a".repeat(199) + "👍🏽").fitServerBounds()
        assertEquals("a".repeat(199), thumbs.crossedOutBy)
    }

    /**
     * iOS `bulkItemRowsWithCrossOutGoInTheirOwnColumnGroup` (CrossOutTests.swift:368-402): M1's `columnGroups` (one POST
     * per key set) is what lets "only once set" columns ride in bulk upserts; nothing is filled with nulls (design §2.2,
     * D10). The personal backup's snapshot part is `PersonalBackupTest` (core/data).
     */
    @Test
    fun `bulk item rows with cross out go in their own column group`() {
        val list = ClearList(name = "Party")
        val cups = ListItem(name = "Cups", sortOrder = 0)
        val cake = ListItem(name = "Cake", sortOrder = 1).withCrossedOut(true, "Sam", NINE_AM)
        val dip = ListItem(name = "Dip", sortOrder = 2, dueDate = NINE_AM)
        val plates = ListItem(name = "Plates", sortOrder = 3)
        val candles = ListItem(name = "Candles", sortOrder = 4).withCrossedOut(true, null, NINE_AM)
        val rows = listOf(cups, cake, dip, plates, candles).map { SupabaseRows.item(it, list.id, "user-1") }

        val groups = SupabaseRows.columnGroups(rows)
        assertEquals(
            listOf(listOf("Cups", "Plates"), listOf("Cake", "Candles"), listOf("Dip")),
            groups.map { group -> group.map { it.text("name") } },
        )
        for (group in groups) assertEquals(1, group.map { it.keys }.toSet().size)
        // The plain and due-dated rows gained no cross-out keys (no filled-in nulls).
        assertTrue(groups[0].all { "crossed_out_at" !in it && "crossed_out_by" !in it })
        assertTrue(groups[2].all { "crossed_out_at" !in it && it["due_at"] == JsonPrimitive("2026-11-07T09:00:00Z") })
        // Values are kept.
        assertEquals("Sam", groups[1][0].text("crossed_out_by"))
        assertEquals(JsonNull, groups[1][1]["crossed_out_by"])
        assertTrue(groups[1].all { it["crossed_out_at"] == JsonPrimitive("2026-11-07T09:00:00Z") })
    }

    private companion object {
        /** 2026-11-07T09:00:00Z. */
        const val NINE_AM_SECONDS: Long = 1_794_042_000
        val NINE_AM: Instant = Instant.ofEpochSecond(NINE_AM_SECONDS)
    }
}
