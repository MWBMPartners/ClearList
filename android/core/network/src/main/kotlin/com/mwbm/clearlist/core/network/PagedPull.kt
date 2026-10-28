package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.sync.RemoteListItem

/**
 * Keyset paging for item pulls (iOS `collectPages`/`keysetFilter`;
 * API_CONTRACT §5.6). PostgREST cuts every response at the project's
 * `max_rows` (1000 by default) without an error, so pages stay well below it
 * and a short page is the last one.
 */
public object PagedPull {
    public const val ITEM_PAGE_SIZE: Int = 500
    public const val MAX_PAGES: Int = 2_000

    /** Where the next page starts: rows sort by (updated_at, id). */
    public data class Cursor(
        val updatedAt: String,
        val id: String,
    )

    /**
     * Fetches pages until one is short. A page that doesn't move past the
     * previous cursor (a server ignoring it) fails instead of looping.
     */
    public suspend fun collectPages(
        pageSize: Int,
        maxPages: Int = MAX_PAGES,
        fetchPage: suspend (Cursor?) -> List<RemoteListItem>,
    ): List<RemoteListItem> {
        val rows = ArrayList<RemoteListItem>()
        var cursor: Cursor? = null
        repeat(maxOf(1, maxPages)) {
            val page = fetchPage(cursor)
            rows += page
            val last = page.lastOrNull()
            if (page.size < maxOf(1, pageSize) || last == null) return rows
            val next = Cursor(last.updatedAt, last.id)
            if (next == cursor) throw SupabaseError.DecodingFailed("list_items paging made no progress")
            cursor = next
        }
        throw SupabaseError.DecodingFailed("list_items paging exceeded $maxPages pages")
    }

    /**
     * `(updated_at, id) > cursor` as a percent-encoded PostgREST `or` filter.
     * The timestamp is the server's own string, so microseconds survive;
     * it's quoted because it holds PostgREST's reserved "." and ":".
     */
    public fun keysetFilter(after: Cursor): String? {
        val stamp = after.updatedAt.filter { it != '"' && it != '\\' }
        val id = after.id.lowercase().filter { it in '0'..'9' || it in 'a'..'f' || it == '-' }
        if (stamp.isEmpty() || id.isEmpty()) return null
        return queryValue("(updated_at.gt.\"$stamp\",and(updated_at.eq.\"$stamp\",id.gt.$id))")
    }

    /**
     * RFC 3986 unreserved characters only: a value from a link can't add query
     * parameters or PostgREST operators ("+" would read as a space).
     */
    public fun queryValue(value: String): String? {
        if (value.isEmpty()) return null
        val out = StringBuilder()
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val c = (byte.toInt() and 0xFF).toChar()
            if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in "-._~") {
                out.append(c)
            } else {
                out.append('%').append("%02X".format(byte.toInt() and 0xFF))
            }
        }
        return out.toString()
    }
}
