package com.mwbm.clearlist.wear.tile

import com.mwbm.clearlist.core.wear.Click
import com.mwbm.clearlist.core.wear.WatchReviewAction
import com.mwbm.clearlist.core.wear.WatchSession
import com.mwbm.clearlist.core.wear.WatchTile

/**
 * A Tile chip's tap (docs/widgets/DESIGN.md W40): `lastClickableId` is `tick:<list>:<item>` or `approve:<list>:<item>`. The action
 * goes into the outbox as any other from the watch would (a tick or a review, with the same rules and the same optimistic result),
 * and the Tile is answered with the layout that makes. Anything else is no click.
 */
object WatchTileClicks {
    suspend fun handle(
        session: WatchSession,
        lastClickableId: String?,
    ) {
        when (val click = WatchTile.click(lastClickableId)) {
            is Click.Tick -> {
                val item =
                    session.state.value
                        .list(click.listId)
                        ?.items
                        ?.firstOrNull { it.id == click.itemId } ?: return
                // A tick the screen would not offer (waiting, refused, already ticked) isn't made from a Tile either.
                if (item.isChecked || !item.canTick) return
                session.toggleItem(click.listId, click.itemId, currentlyChecked = false)
            }
            is Click.Approve -> session.review(click.listId, listOf(click.itemId), WatchReviewAction.CONFIRM)
            null -> Unit
        }
    }
}
