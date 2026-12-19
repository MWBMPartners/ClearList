package com.mwbm.clearlist.core.wear

import java.time.Instant

/** An item with the list it is on (the widget's `WidgetListedItem`). */
public data class WatchListedItem(
    val list: WatchListSnapshot,
    val item: WatchItemSnapshot,
)

/**
 * What the watch's Approvals and Chores screens show (docs/widgets/DESIGN.md §8.5, §9.2): a port of `ChoresModel.make` over the
 * watch's snapshot, so the watch applies the List Rules exactly as the phone's Chores widget does. [WatchChoresParityTest] (in
 * `:core:data`, which sees both) runs the same lists through both.
 *
 * Approvals are the pending ticks other people made, on lists where this person is an admin of a shared list, oldest first. The
 * chores are the person's own: items assigned to them or to no one, on a list that needs approval where they are not an admin.
 */
public data class WatchChores(
    val pane: Pane,
    val approvals: List<WatchListedItem>,
    val mine: List<WatchListedItem>,
    val done: Int,
    val waiting: Int,
    val total: Int,
) {
    public enum class Pane { APPROVALS, MINE, NOTHING_TO_APPROVE, NO_CHORES }

    public enum class Mode { AUTOMATIC, TO_APPROVE, MY_CHORES }

    /** What the person has left: neither ticked nor waiting. */
    val left: Int get() = maxOf(total - done - waiting, 0)

    /** The first chore a tap would tick (W35's "top chore"). */
    val topChore: WatchListedItem? get() = mine.firstOrNull { it.item.isTickable }

    public companion object {
        public val EMPTY: WatchChores = WatchChores(Pane.NO_CHORES, emptyList(), emptyList(), 0, 0, 0)

        public fun make(
            lists: List<WatchListSnapshot>,
            mode: Mode = Mode.AUTOMATIC,
        ): WatchChores {
            val approvalLists = lists.filter { it.isAdmin == true && it.isShared == true }
            val approvals =
                approvalLists
                    .withIndex()
                    .flatMap { (li, list) ->
                        list.items.withIndex().mapNotNull { (ii, item) ->
                            if (item.isPending && item.pendingMine != true) Ranked(li, ii, WatchListedItem(list, item)) else null
                        }
                    }.sortedWith {
                        a,
                        b,
                        ->
                        compareOptional(a.entry.item.pendingAt, b.entry.item.pendingAt).takeIf { it != 0 } ?: a.index(b)
                    }.map { it.entry }

            val choreLists = lists.filter { it.needsApproval == true && it.isAdmin == false }
            val chores =
                choreLists.withIndex().flatMap { (li, list) ->
                    list.items.withIndex().mapNotNull { (ii, item) ->
                        if (item.assignedToMe == true || item.assignee == null) Ranked(li, ii, WatchListedItem(list, item)) else null
                    }
                }
            val mine =
                chores
                    .filter { !it.entry.item.isChecked }
                    .sortedWith { a, b ->
                        val (l, r) = a.entry.item to b.entry.item
                        when {
                            (l.assignedToMe == true) != (r.assignedToMe == true) -> if (l.assignedToMe == true) -1 else 1
                            else -> compareOptional(l.dueAt, r.dueAt).takeIf { it != 0 } ?: a.index(b)
                        }
                    }.map { it.entry }
            val done = chores.count { it.entry.item.isChecked }
            val waiting = chores.count { it.entry.item.isPending && it.entry.item.pendingMine == true }
            val pane =
                when (mode) {
                    Mode.AUTOMATIC ->
                        when {
                            approvals.isNotEmpty() -> Pane.APPROVALS
                            mine.isNotEmpty() -> Pane.MINE
                            lists.any { it.needsApproval == true && it.isAdmin == true } -> Pane.NOTHING_TO_APPROVE
                            else -> Pane.NO_CHORES
                        }
                    Mode.TO_APPROVE -> if (approvals.isEmpty()) Pane.NOTHING_TO_APPROVE else Pane.APPROVALS
                    Mode.MY_CHORES -> if (chores.isEmpty()) Pane.NO_CHORES else Pane.MINE
                }
            return WatchChores(pane, approvals, mine, done, waiting, chores.size)
        }

        private class Ranked(
            val listIndex: Int,
            val itemIndex: Int,
            val entry: WatchListedItem,
        ) {
            fun index(other: Ranked): Int = compareValuesBy(this, other, { it.listIndex }, { it.itemIndex })
        }

        private fun compareOptional(
            a: Instant?,
            b: Instant?,
        ): Int =
            when {
                a != null && b != null -> a.compareTo(b)
                a != null -> -1
                b != null -> 1
                else -> 0
            }
    }
}
