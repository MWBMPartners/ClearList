package com.mwbm.clearlist.core.wear

/**
 * What the watch's Tile shows (Android's own: iOS's Watch app has no complication; inventory §5.22 "a Tile showing
 * the grocery list"): the primary list the watch's Home features ([WatchState.groceryList]), its "c of t" and the
 * next items still to get, in the order its "To Get" lists them; "All Done!" once every one is ticked; or, with no
 * lists, the watch's "Open Clearlist on your phone to sync". A tap opens the list.
 */
public sealed interface WatchTile {
    /** No lists yet. */
    public data object NoLists : WatchTile

    public data class Progress(
        val listId: String,
        val emoji: String,
        val name: String,
        val accentColorHex: String,
        val checked: Int,
        val total: Int,
        /** The first [NEXT_ITEMS] items still to get. */
        val next: List<String>,
        /** How many more are still to get beyond [next]. */
        val more: Int,
        /** The item the tile's "Tick" chip ticks (W40): the first one a tap would tick; null offers no chip. */
        val tick: Top? = null,
    ) : WatchTile

    public data class AllDone(
        val listId: String,
        val emoji: String,
        val name: String,
        val accentColorHex: String,
    ) : WatchTile

    /** An item a Tile offers a chip for (`tick:<list>:<item>` or `approve:<list>:<item>`). */
    public data class Top(
        val listId: String,
        val itemId: String,
        val emoji: String,
        val name: String,
        /** Who ticked it, on an approval. */
        val by: String? = null,
        val listName: String = "",
        val accentColorHex: String = "#34C759",
    )

    /** The Chores Tile for an admin (W40): "N to approve" with the oldest first. */
    public data class ChoresApprove(
        val count: Int,
        val top: Top,
    ) : WatchTile

    /** The Chores Tile for a child: the ring (ticked and waiting over all) and the top chore, null when none is left to tick. */
    public data class ChoresMine(
        val left: Int,
        val waiting: Int,
        val total: Int,
        val top: Top?,
        val done: Int = 0,
    ) : WatchTile

    /** Nothing to approve and no chores. */
    public data object ChoresNone : WatchTile

    public companion object {
        /** As many as a small round screen shows under the count. */
        public const val NEXT_ITEMS: Int = 3

        public fun of(state: WatchState): WatchTile {
            val list = state.groceryList ?: return NoLists
            val unchecked = list.items.filter { !it.isChecked }
            if (unchecked.isEmpty() && list.items.isNotEmpty()) return AllDone(list.id, list.emoji, list.name, list.accentColorHex)
            return Progress(
                listId = list.id,
                emoji = list.emoji,
                name = list.name,
                accentColorHex = list.accentColorHex,
                checked = list.checkedCount,
                total = list.totalCount,
                next = unchecked.take(NEXT_ITEMS).map { it.name },
                more = (unchecked.size - NEXT_ITEMS).coerceAtLeast(0),
                tick =
                    if (state.isReadyForChanges &&
                        list.allowsChanges &&
                        list.items.any { it.tick != null }
                    ) {
                        list.nextTickable?.top(list)
                    } else {
                        null
                    },
            )
        }

        /** What the Chores Tile shows: approvals for an admin, else the child's chores, else nothing ([WatchChores]). */
        public fun chores(state: WatchState): WatchTile {
            val chores = state.chores
            val ready = state.isReadyForChanges
            return when {
                chores.approvals.isNotEmpty() ->
                    ChoresApprove(chores.approvals.size, chores.approvals.first().let { it.item.top(it.list) })
                chores.total > 0 ->
                    ChoresMine(
                        chores.left,
                        chores.waiting,
                        chores.total,
                        chores.topChore?.takeIf { ready && it.list.allowsChanges }?.let { it.item.top(it.list) },
                        chores.done,
                    )
                else -> ChoresNone
            }
        }

        private fun WatchItemSnapshot.top(list: WatchListSnapshot) =
            Top(list.id, id, emoji, name, pendingBy, list.name, list.accentColorHex)

        /** The clickable id of a tick chip. */
        public fun tickId(top: Top): String = "tick:${top.listId}:${top.itemId}"

        /** The clickable id of an approve chip. */
        public fun approveId(top: Top): String = "approve:${top.listId}:${top.itemId}"

        /** What a click's `lastClickableId` asks for (W40), or null for any other. */
        public fun click(id: String?): Click? {
            val parts = id?.split(':', limit = 3) ?: return null
            if (parts.size != 3 || parts[1].isEmpty() || parts[2].isEmpty()) return null
            return when (parts[0]) {
                "tick" -> Click.Tick(parts[1], parts[2])
                "approve" -> Click.Approve(parts[1], parts[2])
                else -> null
            }
        }
    }
}

/** A tap on a Tile's chip, parsed from `lastClickableId` (W40). */
public sealed interface Click {
    public data class Tick(
        val listId: String,
        val itemId: String,
    ) : Click

    public data class Approve(
        val listId: String,
        val itemId: String,
    ) : Click
}
