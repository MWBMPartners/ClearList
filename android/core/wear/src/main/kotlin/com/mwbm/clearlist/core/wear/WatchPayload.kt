package com.mwbm.clearlist.core.wear

/**
 * What fits in the watch's snapshot (iOS `WatchPayload`, ServicesWatchConnectivityService.swift:16-45). iOS keeps the
 * encoded lists under WatchConnectivity's application-context limit (about 64 KB); a Data Layer item may hold 100 KB,
 * and the same budget keeps a heavy user's watch on fresh lists rather than none, so each larger payload has smaller
 * fallbacks.
 */
public object WatchPayload {
    /** Encoded-size budget, leaving room for the snapshot's other keys (iOS `byteLimit`). */
    public const val BYTE_LIMIT: Int = 60_000

    /**
     * Ever-smaller versions of [lists]: everything; then unchecked items only (at most 100, then 25, per list); finally
     * just the primary list's first 25 unchecked items (iOS `candidates`).
     */
    public fun candidates(
        lists: List<WatchListSnapshot>,
        groceryListId: String,
    ): List<List<WatchListSnapshot>> {
        fun unchecked(
            list: WatchListSnapshot,
            limit: Int,
        ) = list.copy(
            items =
                list.items
                    .asSequence()
                    .filter { !it.isChecked }
                    .take(limit)
                    .toList(),
        )
        val levels = mutableListOf(lists, lists.map { unchecked(it, 100) }, lists.map { unchecked(it, 25) })
        WatchListSnapshot.primary(lists, groceryListId)?.let { levels += listOf(listOf(unchecked(it, 25))) }
        return levels
    }

    /** [lists] encoded for the snapshot, or null when that is over [byteLimit] (iOS `encoded`). */
    public fun encoded(
        lists: List<WatchListSnapshot>,
        byteLimit: Int = BYTE_LIMIT,
    ): ByteArray? = WatchSnapshotJson.encode(lists).takeIf { it.size <= byteLimit }

    /**
     * The first candidate that fits, with its level (0 is everything); null when none does. [nowNext] is encoded first, so the
     * lists' budget is [byteLimit] less its size (W39).
     */
    public fun fitting(
        lists: List<WatchListSnapshot>,
        groceryListId: String,
        byteLimit: Int = BYTE_LIMIT,
        nowNext: ByteArray? = null,
    ): Pair<Int, ByteArray>? {
        val budget = byteLimit - (nowNext?.size ?: 0)
        candidates(lists, groceryListId).forEachIndexed { level, candidate ->
            encoded(candidate, budget)?.let { return level to it }
        }
        return null
    }
}
