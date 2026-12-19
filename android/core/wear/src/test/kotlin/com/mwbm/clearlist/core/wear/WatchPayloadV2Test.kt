package com.mwbm.clearlist.core.wear

import com.mwbm.clearlist.core.model.AppStyle
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The data item's v2 keys (docs/widgets/DESIGN.md W39): `v`, `style`, `nowNext`, and the snapshot's v2 fields. */
class WatchPayloadV2Test {
    private val at = Instant.parse("2026-12-01T09:30:00Z")

    private fun plan(name: String) =
        WatchNowNext(
            "t",
            "Rome",
            "🇮🇹",
            "#FF2D55",
            "s",
            "2026-12-01",
            "p-$name",
            name,
            at,
            at.minusSeconds(900),
            "Leave in",
            "09:30",
            "12 min walk",
            "figure.walk",
        )

    @Test
    fun `a v2 context carries v, style and nowNext, and reads back`() {
        val nowNext = WatchNowNext.encode(listOf(plan("Colosseum")))
        val context = PhoneListsContext("alice", byteArrayOf(1), "g", 2.0, version = 2, style = "ledger", nowNext = nowNext)
        val map = context.toMap()
        assertEquals(2, map["v"])
        assertEquals("ledger", map["style"])
        val read = assertNotNull(PhoneListsContext.of(map))
        assertEquals(context, read)
        assertEquals(AppStyle.LEDGER, read.appStyle())
        assertEquals(listOf(plan("Colosseum")), read.decodedNowNext())
    }

    @Test
    fun `a v1 context has no v2 keys and reads as Native with no plans`() {
        val old = PhoneListsContext("alice", null, "g", 1.0)
        assertTrue("v" !in old.toMap() && "style" !in old.toMap() && "nowNext" !in old.toMap())
        val read = assertNotNull(PhoneListsContext.of(old.toMap()))
        assertEquals(1, read.version)
        assertEquals(AppStyle.NATIVE, read.appStyle())
        assertEquals(emptyList(), read.decodedNowNext())
    }

    @Test
    fun `an unknown style is Native`() {
        assertEquals(AppStyle.NATIVE, PhoneListsContext("a", null, "", style = "neon", version = 2).appStyle())
    }

    @Test
    fun `at most four plans are encoded, and a damaged array reads as none`() {
        val five = (1..5).map { plan("p$it") }
        assertEquals(4, WatchNowNext.decode(WatchNowNext.encode(five)).size)
        assertEquals(emptyList(), WatchNowNext.decode("[{\"tripID\":1}]".toByteArray()))
        assertEquals(emptyList(), WatchNowNext.decode(null))
    }

    @Test
    fun `nowNext is encoded first, so the lists' budget shrinks by its size`() {
        val items = (0 until 40).map { WatchItemSnapshot("i$it", "Item number $it", "", 1.0, "each", it % 2 == 0) }
        val lists =
            listOf(WatchListSnapshot("g", "Groceries", "🛒", "#34C759", true, items = items, accountScope = "a", isReadOnly = false))
        val whole = WatchSnapshotJson.encode(lists).size
        val nowNext = WatchNowNext.encode((1..4).map { plan("p$it") })
        // Room for the lists alone, not for the lists and the plans: the plans push it down a level.
        assertEquals(0, WatchPayload.fitting(lists, "g", whole)?.first)
        assertTrue((WatchPayload.fitting(lists, "g", whole, nowNext)?.first ?: 0) >= 1)
    }

    @Test
    fun `the v2 fields of a list and its items round trip, and an old snapshot still reads`() {
        val item =
            WatchItemSnapshot(
                "i",
                "Wash up",
                "",
                1.0,
                "each",
                false,
                isPending = true,
                tick = "pending",
                pendingMine = true,
                pendingBy = "Sam",
                pendingAt = at,
                addedBy = "Alex",
                assignee = "Sam",
                assignedToMe = true,
                dueAt = at.plusSeconds(3600),
            )
        val list =
            WatchListSnapshot(
                "l",
                "Chores",
                "🧹",
                "#FF9500",
                false,
                items = listOf(item),
                accountScope = "a",
                isReadOnly = false,
                listType = "todo",
                isShared = true,
                canAdd = false,
                isAdmin = false,
                needsApproval = true,
            )
        assertEquals(listOf(list), WatchSnapshotJson.decode(WatchSnapshotJson.encode(listOf(list))))
        val old = """[{"id":"l","name":"n","emoji":"","accentColorHex":"#000000","isPinned":false,"items":[]}]""".toByteArray()
        val read = assertNotNull(WatchSnapshotJson.decode(old)).single()
        assertNull(read.canAdd)
        assertNull(read.isAdmin)
    }

    @Test
    fun `dates are written against Swift's reference date`() {
        val json =
            WatchSnapshotJson.encode(
                listOf(
                    WatchListSnapshot(
                        "l",
                        "n",
                        "",
                        "#000000",
                        false,
                        items =
                            listOf(
                                WatchItemSnapshot("i", "n", "", 1.0, "each", false, dueAt = Instant.parse("2001-01-01T00:00:10Z")),
                            ),
                        accountScope = "a",
                    ),
                ),
            )
        assertTrue(json.toString(Charsets.UTF_8).contains("\"dueAt\":10"))
    }

    @Test
    fun `the snapshot cache keeps the style and the plans for the next launch`() {
        val storage = InMemoryBlobStore()
        val outbox = WatchOutbox(storage = InMemoryBlobStore())
        val cache = WatchSnapshotCache(storage, outbox)
        outbox.activate("alice")
        cache.writeLists(emptyList(), "alice")
        cache.writeLook("tint", listOf(plan("x")), "alice")
        assertEquals(AppStyle.TINT, cache.style())
        assertEquals(listOf(plan("x")), cache.nowNext())
        assertContentEquals(WatchNowNext.encode(listOf(plan("x"))), WatchNowNext.encode(cache.nowNext()))
        // Another account sees none of it.
        outbox.activate("bob")
        assertEquals(AppStyle.NATIVE, cache.style())
    }

    @Test
    fun `the context carries v2 and keeps the old keys`() {
        val nowNext = WatchNowNext.encode(listOf(plan("Colosseum")))
        val map = PhoneListsContext("alice", byteArrayOf(1), "g", 2.0, version = 2, style = "soft", nowNext = nowNext).toMap()
        assertEquals(2, map["v"])
        assertEquals("soft", map["style"])
        assertEquals("alice", map["accountScope"])
        assertEquals("g", map["groceryListID"])
        assertEquals(2.0, map["timestamp"])
        assertTrue(map["lists"] is ByteArray && map["nowNext"] is ByteArray)
    }

    @Test
    fun `keys with nothing to say are left out`() {
        val map =
            PhoneListsContext(
                "alice",
                byteArrayOf(1),
                "",
                2.0,
                version = 2,
                style = null,
                nowNext = WatchNowNext.encode(emptyList()),
            ).toMap()
        assertTrue("style" !in map)
        assertEquals("[]", (map["nowNext"] as ByteArray).toString(Charsets.UTF_8))
    }
}
