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
    ) : WatchTile

    public data class AllDone(
        val listId: String,
        val emoji: String,
        val name: String,
        val accentColorHex: String,
    ) : WatchTile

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
            )
        }
    }
}
