package com.mwbm.clearlist.core.wear

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The lists' wire format between the phone and the watch, which update separately: pinned byte for byte, and read as
 * iOS's `JSONDecoder` reads `[WidgetListSnapshot]` (a sample encoded by iOS's own types, `JSONEncoder`, keys in its
 * hash order and `\/` for a slash). Ports of Round2CompanionTests `mirroringChangesOnlyTheTargetItem`,
 * `nonFiniteMoneyNeverReachesTheWidgetOrBlocksTheSnapshot` (the snapshot part), `finiteSnapshotsEncodeAsBefore` and
 * AppGroupInboxTests `legacyOrViewerSnapshotsCannotEnableCompanionChanges`.
 */
class WatchSnapshotJsonTest {
    private fun item(
        id: String,
        checked: Boolean = false,
        quantity: Double = 1.0,
    ) = WatchItemSnapshot(id, "Item $id", "🛒", quantity, "each", checked)

    private fun list(
        id: String,
        items: List<WatchItemSnapshot>,
        pinned: Boolean = false,
    ) = WatchListSnapshot(id, id, "🛒", "#34C759", pinned, items = items, accountScope = "alice", isReadOnly = false)

    private val groceries =
        WatchListSnapshot(
            id = "8F6C7A5E-1B2C-4D3E-9F00-112233445566",
            name = "Groceries / weekly",
            emoji = "🛒",
            accentColorHex = "#34C759",
            isPinned = true,
            budget = 40.0,
            estimatedSpend = 12.5,
            items =
                listOf(
                    WatchItemSnapshot("0A1B2C3D-0000-4000-8000-000000000001", "Milk", "🥛", 2.0, "L", false, "dairy"),
                    WatchItemSnapshot("0A1B2C3D-0000-4000-8000-000000000002", "Eggs", "", 1.0, "each", true),
                    WatchItemSnapshot("0A1B2C3D-0000-4000-8000-000000000003", "Flour", "", 1.0, "kg", false, "cannedPantry"),
                ),
            accountScope = "alice",
            isReadOnly = false,
        )

    private val legacy = WatchListSnapshot("legacy", "Old", "📦", "#007AFF", false, items = emptyList())

    @Test
    fun `the lists are written in a pinned form`() {
        val written = WatchSnapshotJson.encode(listOf(groceries, legacy)).toString(Charsets.UTF_8)
        assertEquals(
            "[" +
                """{"id":"8F6C7A5E-1B2C-4D3E-9F00-112233445566","name":"Groceries / weekly","emoji":"🛒","accentColorHex":"#34C759",""" +
                """"isPinned":true,"budget":40,"estimatedSpend":12.5,"items":[""" +
                """{"id":"0A1B2C3D-0000-4000-8000-000000000001","name":"Milk","emoji":"🥛","quantity":2,"unit":"L",""" +
                """"isChecked":false,"category":"dairy"},""" +
                """{"id":"0A1B2C3D-0000-4000-8000-000000000002","name":"Eggs","emoji":"","quantity":1,"unit":"each","isChecked":true},""" +
                """{"id":"0A1B2C3D-0000-4000-8000-000000000003","name":"Flour","emoji":"","quantity":1,"unit":"kg",""" +
                """"isChecked":false,"category":"cannedPantry"}],"accountScope":"alice","isReadOnly":false},""" +
                """{"id":"legacy","name":"Old","emoji":"📦","accentColorHex":"#007AFF","isPinned":false,"items":[]}""" +
                "]",
            written,
        )
    }

    @Test
    fun `what iOS's encoder writes is read as the same lists`() {
        // ios/Clearlist/UtilitiesAppGroup.swift's types, encoded by `JSONEncoder` (Flour's quantity was NaN, Old's budget infinite).
        val ios =
            """[{"isReadOnly":false,"emoji":"🛒","budget":40,"items":[{"name":"Milk","quantity":2,"isChecked":false,"unit":"L",""" +
                """"emoji":"🥛","id":"0A1B2C3D-0000-4000-8000-000000000001","category":"dairy"},{"unit":"each",""" +
                """"id":"0A1B2C3D-0000-4000-8000-000000000002","name":"Eggs","emoji":"","quantity":1,"isChecked":true},""" +
                """{"name":"Flour","quantity":1,"isChecked":false,"unit":"kg","emoji":"","id":"0A1B2C3D-0000-4000-8000-000000000003",""" +
                """"category":"cannedPantry"}],"estimatedSpend":12.5,"accentColorHex":"#34C759","accountScope":"alice","isPinned":true,""" +
                """"id":"8F6C7A5E-1B2C-4D3E-9F00-112233445566","name":"Groceries \/ weekly"},{"accentColorHex":"#007AFF","id":"legacy",""" +
                """"name":"Old","emoji":"📦","items":[],"isPinned":false}]"""
        assertEquals(listOf(groceries, legacy), WatchSnapshotJson.decode(ios.toByteArray()))
        // And this side's form reads back the same.
        assertEquals(listOf(groceries, legacy), WatchSnapshotJson.decode(WatchSnapshotJson.encode(listOf(groceries, legacy))))
    }

    @Test
    fun `a missing or mistyped key fails the whole snapshot, as Swift's decoder does, and unknown keys are ignored`() {
        fun read(json: String) = WatchSnapshotJson.decode(json.toByteArray())
        val item = """{"id":"1","name":"Milk","emoji":"","quantity":1,"unit":"each","isChecked":false}"""
        val base = """"id":"a","name":"A","emoji":"","accentColorHex":"#000000","isPinned":false"""
        assertEquals(1, read("""[{$base,"items":[$item],"eventDate":12,"future":{"x":1}}]""")?.single()?.items?.size)
        assertNull(read("""[{$base}]"""))
        assertNull(read("""[{$base,"items":[$item],"isReadOnly":"false"}]"""))
        assertNull(read("""[{$base,"items":[$item],"budget":"40"}]"""))
        assertNull(read("""[{$base,"items":[{"id":"1","name":"Milk","emoji":"","quantity":"1","unit":"each","isChecked":false}]}]"""))
        assertNull(read("""[{$base,"items":[{"id":"1","name":"Milk","emoji":"","quantity":1,"unit":"each"}]}]"""))
        assertNull(read("""{"lists":[]}"""))
        assertNull(read("not json"))
        assertEquals("Holiday", read("""[{$base,"items":[],"groupName":"Holiday"}]""")?.single()?.groupName)
        assertNull(read("""[{$base,"items":[],"groupName":3}]"""))
        // Null is absent, as for `decodeIfPresent`.
        assertEquals(null, read("""[{$base,"items":[],"isReadOnly":null,"budget":null}]""")?.single()?.isReadOnly)
        assertEquals(emptyList(), read("[]"))
    }

    @Test
    fun `numbers are written plainly below 10 to the 16, as Swift writes them, and read back exactly`() {
        val written =
            listOf(
                2.0,
                -3.0,
                2.5,
                0.1,
                1767225600.25,
                12345678.9,
                1e-7,
                1e16,
                1e300,
            ).map { WatchSnapshotJson.number(it).toString() }
        assertEquals(listOf("2", "-3", "2.5", "0.1", "1767225600.25", "12345678.9", "0.0000001", "1.0E16", "1.0E300"), written)
        assertEquals(listOf(2.0, -3.0, 2.5, 0.1, 1767225600.25, 12345678.9, 1e-7, 1e16, 1e300), written.map { it.toDouble() })
    }

    /** Round2CompanionTests `nonFiniteMoneyNeverReachesTheWidgetOrBlocksTheSnapshot`: the snapshot is still written. */
    @Test
    fun `non finite money never reaches the widget or blocks the snapshot`() {
        val snapshot =
            list(
                "a",
                listOf(item("1", quantity = Double.NaN)),
            ).copy(budget = Double.NaN, estimatedSpend = Double.NEGATIVE_INFINITY)
        val decoded = WatchSnapshotJson.decode(WatchSnapshotJson.encode(listOf(snapshot)))!!.single()
        assertNull(decoded.budget)
        assertNull(decoded.estimatedSpend)
        assertEquals(1.0, decoded.items.single().quantity)
        assertEquals("a", decoded.id)
        assertEquals("alice", decoded.accountScope)
        assertEquals(false, decoded.isReadOnly)
    }

    /** Round2CompanionTests `finiteSnapshotsEncodeAsBefore`. */
    @Test
    fun `finite snapshots encode as before`() {
        val snapshot = list("a", listOf(item("1", checked = true, quantity = 2.5))).copy(budget = 40.0, estimatedSpend = 10.0)
        assertEquals(listOf(snapshot), WatchSnapshotJson.decode(WatchSnapshotJson.encode(listOf(snapshot))))
    }

    /** Round2CompanionTests `mirroringChangesOnlyTheTargetItem`. */
    @Test
    fun `mirroring changes only the target item`() {
        val snapshots = listOf(list("a", listOf(item("1"), item("2"))), list("b", listOf(item("1"))))
        val mirrored = WatchListSnapshot.mirroring(true, "1", "a", snapshots)!!
        assertEquals(listOf(true, false), mirrored[0].items.map { it.isChecked })
        assertEquals(listOf(false), mirrored[1].items.map { it.isChecked })
        // Already in that state, or an unknown list/item: nothing to write or reload.
        assertNull(WatchListSnapshot.mirroring(false, "1", "a", snapshots))
        assertNull(WatchListSnapshot.mirroring(true, "9", "a", snapshots))
        assertNull(WatchListSnapshot.mirroring(true, "1", "z", snapshots))
    }

    /** AppGroupInboxTests `legacyOrViewerSnapshotsCannotEnableCompanionChanges`. */
    @Test
    fun `legacy or viewer snapshots cannot enable companion changes`() {
        val snapshot = list("a", emptyList()).copy(isReadOnly = null)
        assertFalse(snapshot.allowsChanges)
        assertFalse(snapshot.copy(isReadOnly = true).allowsChanges)
        assertTrue(snapshot.copy(isReadOnly = false).allowsChanges)
    }

    @Test
    fun `the featured list is the grocery list, else the first pinned, else the first, and counts follow the items`() {
        val a = list("a", listOf(item("1", checked = true), item("2")))
        val b = list("b", emptyList(), pinned = true)
        assertEquals("a", WatchListSnapshot.primary(listOf(b, a), "a")?.id)
        assertEquals("b", WatchListSnapshot.primary(listOf(a, b), "")?.id)
        assertEquals("a", WatchListSnapshot.primary(listOf(a), "gone")?.id)
        assertNull(WatchListSnapshot.primary(emptyList(), "a"))
        assertEquals("b", WatchListSnapshot.primary(listOf(a.copy(isReadOnly = true), b), "a", writable = true)?.id)
        assertEquals(1, a.checkedCount)
        assertEquals(1, a.uncheckedCount)
        assertEquals(0.5, a.progress)
        assertEquals(0.0, b.progress)
        assertEquals("", item("1").quantityText(Locale.UK))
        assertEquals("2.5 kg", item("1").copy(quantity = 2.5, unit = "kg").quantityText(Locale.UK))
    }
}
