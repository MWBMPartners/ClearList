package com.mwbm.clearlist.core.wear

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Ports of Round2CompanionTests (R2-J4-07): a watch snapshot too large is trimmed, a small one goes whole. */
class WatchPayloadTest {
    private fun list(
        id: String,
        items: List<WatchItemSnapshot>,
    ) = WatchListSnapshot(id, id, "🛒", "#34C759", false, items = items, accountScope = "alice", isReadOnly = false)

    @Test
    fun `oversized watch payload falls back to unchecked items`() {
        val longName = "x".repeat(200)

        fun bigList(id: String) =
            list(id, (0 until 300).map { WatchItemSnapshot("$id-$it", longName, "🛒", 1.0, "each", isChecked = it % 2 == 0) })
        val lists = listOf(bigList("a"), bigList("groceries"), bigList("c"))
        val levels = WatchPayload.candidates(lists, "groceries")
        assertEquals(4, levels.size)
        assertEquals(lists, levels[0])
        assertTrue(levels[1].all { list -> list.items.size == 100 && list.items.none { it.isChecked } })
        assertTrue(levels[2].all { it.items.size == 25 })
        assertEquals(listOf("groceries"), levels[3].map { it.id })

        assertNull(WatchPayload.encoded(levels[0])) // over the limit: not sent as is
        val smallest = assertNotNull(WatchPayload.encoded(levels[3]))
        assertTrue(smallest.size <= WatchPayload.BYTE_LIMIT)
        assertEquals(
            25,
            WatchSnapshotJson
                .decode(smallest)
                ?.first()
                ?.items
                ?.size,
        )
        // The first that fits is what goes.
        val (level, bytes) = assertNotNull(WatchPayload.fitting(lists, "groceries"))
        assertEquals(WatchPayload.candidates(lists, "groceries").indexOfFirst { WatchPayload.encoded(it) != null }, level)
        assertTrue(bytes.size <= WatchPayload.BYTE_LIMIT)
    }

    @Test
    fun `small watch payload is sent complete`() {
        val lists =
            listOf(
                list(
                    "groceries",
                    listOf(
                        WatchItemSnapshot("1", "Item 1", "🛒", 1.0, "each", true),
                        WatchItemSnapshot("2", "Item 2", "🛒", 1.0, "each", false),
                    ),
                ),
            )
        val data = assertNotNull(WatchPayload.encoded(WatchPayload.candidates(lists, "groceries")[0]))
        assertEquals(lists, WatchSnapshotJson.decode(data))
        assertEquals(true, WatchPayload.candidates(emptyList(), "").first().isEmpty()) // sign-out
        assertEquals(0, WatchPayload.fitting(lists, "groceries")?.first)
    }
}
