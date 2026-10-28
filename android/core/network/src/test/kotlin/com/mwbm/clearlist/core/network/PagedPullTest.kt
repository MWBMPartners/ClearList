package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.sync.RemoteListItem
import kotlinx.coroutines.test.runTest
import java.net.URI
import java.net.URLDecoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Ports of iOS PagedPullTests (Round2SyncTests R2-J3-03). */
class PagedPullTest {
    private fun row(
        n: Int,
        stamp: String,
    ) = RemoteListItem(
        id = "00000000-0000-4000-8000-%012d".format(n),
        listId = "list",
        name = "Item $n",
        quantity = 1.0,
        unit = "each",
        category = "other",
        sortOrder = n,
        isChecked = false,
        updatedAt = stamp,
    )

    /** A server that applies the keyset cursor and cuts every response at [cap] rows (max_rows). */
    private class StubServer(
        rows: List<RemoteListItem>,
        val cap: Int,
    ) {
        val rows = rows.sortedWith(compareBy<RemoteListItem>({ it.updatedAt }, { it.id }))
        val requests = mutableListOf<PagedPull.Cursor?>()

        fun page(
            after: PagedPull.Cursor?,
            limit: Int,
        ): List<RemoteListItem> {
            requests += after
            val remaining =
                rows.filter { row ->
                    after == null || row.updatedAt > after.updatedAt || (row.updatedAt == after.updatedAt && row.id > after.id)
                }
            return remaining.take(minOf(limit, cap))
        }
    }

    @Test
    fun `every row arrives once across pages even when timestamps tie`() =
        runTest {
            val rows =
                (0 until 1_203).map { n ->
                    val stamp =
                        when {
                            n < 300 -> "2026-10-01T09:00:00.000001+00:00"
                            n < 900 -> "2026-10-02T09:00:00.123456+00:00"
                            else -> "2026-10-03T09:%02d:00.000000+00:00".format(n % 60)
                        }
                    row(n, stamp)
                }
            val server = StubServer(rows, cap = 1_000)
            val pulled = PagedPull.collectPages(PagedPull.ITEM_PAGE_SIZE) { server.page(it, PagedPull.ITEM_PAGE_SIZE) }
            assertEquals(1_203, pulled.size)
            assertEquals(1_203, pulled.map { it.id }.toSet().size)
            assertEquals(server.rows.map { it.id }, pulled.map { it.id })
            assertEquals(3, server.requests.size)
            assertTrue(PagedPull.ITEM_PAGE_SIZE < 1_000)
        }

    @Test
    fun `an exact multiple ends with one empty page`() =
        runTest {
            val server = StubServer((0 until 1_000).map { row(it, "2026-10-01T09:00:00+00:00") }, cap = 1_000)
            val pulled = PagedPull.collectPages(500) { server.page(it, 500) }
            assertEquals(1_000, pulled.size)
            assertEquals(3, server.requests.size)
        }

    @Test
    fun `a server ignoring the cursor fails instead of looping or applying a partial pull`() =
        runTest {
            val rows = (0 until 10).map { row(it, "2026-10-01T09:00:00+00:00") }
            var calls = 0
            assertFailsWith<SupabaseError> {
                PagedPull.collectPages(5) {
                    calls += 1
                    rows.take(5)
                }
            }
            assertEquals(2, calls)
        }

    @Test
    fun `paging gives up after the page limit`() =
        runTest {
            var n = 0
            assertFailsWith<SupabaseError.DecodingFailed> {
                PagedPull.collectPages(1, maxPages = 3) { listOf(row(n++, "2026-10-01T09:00:00+00:00")) }
            }
            assertEquals(3, n)
        }

    @Test
    fun `the keyset filter keeps microseconds and is query safe`() {
        val cursor = PagedPull.Cursor("2026-10-06T12:00:00.123456+00:00", "0E8D2C4A-0000-4000-8000-000000000001")
        val filter = PagedPull.keysetFilter(cursor)!!
        assertFalse(listOf("+", "\"", "&", ",").any { it in filter })
        assertEquals(
            "(updated_at.gt.\"2026-10-06T12:00:00.123456+00:00\",and(updated_at.eq.\"2026-10-06T12:00:00.123456+00:00\"," +
                "id.gt.0e8d2c4a-0000-4000-8000-000000000001))",
            URLDecoder.decode(filter, Charsets.UTF_8),
        )
        URI("https://example.test/rest/v1/list_items?or=$filter")
        assertEquals("ab%2Bc%26limit%3D1", PagedPull.queryValue("ab+c&limit=1"))
        assertEquals("%F0%9F%8D%8E~", PagedPull.queryValue("🍎~"))
        assertEquals(null, PagedPull.queryValue(""))
        assertEquals(null, PagedPull.keysetFilter(PagedPull.Cursor("\"\\", "id")))
    }
}
