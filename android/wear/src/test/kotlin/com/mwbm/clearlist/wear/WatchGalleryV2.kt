package com.mwbm.clearlist.wear

import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.wear.PhoneListsContext
import com.mwbm.clearlist.core.wear.WatchItemSnapshot
import com.mwbm.clearlist.core.wear.WatchListSnapshot
import com.mwbm.clearlist.core.wear.WatchNowNext
import com.mwbm.clearlist.core.wear.WatchNowNext.Companion.MAX
import com.mwbm.clearlist.core.wear.WatchSnapshotJson
import com.mwbm.clearlist.core.wear.WatchState
import java.time.Instant

/**
 * Snapshot v2 as the phone sends it (docs/widgets/DESIGN.md §4.2): a grocery list the person runs, a house list where a parent
 * has ticks to approve, and a chore list where a child has chores, one waiting. Every style draws the same state.
 */
object WatchGalleryV2 {
    const val GROCERIES = "8F6C7A5E-1B2C-4D3E-9F00-112233445566"
    const val HOUSE = "11111111-2222-4333-8444-555555555555"
    const val CHORES = "66666666-7777-4888-8999-000000000000"
    val at: Instant = Instant.parse("2026-12-18T09:00:00Z")

    private fun item(
        id: String,
        name: String,
        emoji: String,
        quantity: Double = 1.0,
        unit: String = "each",
        checked: Boolean = false,
        tick: String? = "allowed",
        pending: Boolean = false,
        by: String? = null,
        mine: Boolean? = null,
        assignee: String? = null,
        assignedToMe: Boolean? = null,
        due: Long? = null,
    ) = WatchItemSnapshot(
        id,
        name,
        emoji,
        quantity,
        unit,
        checked,
        isPending = pending,
        tick = tick,
        pendingMine = mine,
        pendingBy = by,
        pendingAt = if (pending) at.plusSeconds(id.length.toLong()) else null,
        assignee = assignee,
        assignedToMe = assignedToMe,
        dueAt = due?.let { at.plusSeconds(it) },
    )

    fun groceries() =
        WatchListSnapshot(
            GROCERIES,
            "Groceries",
            "🛒",
            "#34C759",
            true,
            items =
                listOf(
                    item("m", "Milk", "🥛", 2.0, "L"),
                    item("s", "Sourdough", "🍞", checked = true),
                    item("b", "Bananas", "🍌", 6.0, pending = true, tick = "pending", mine = true, by = "You"),
                    item("e", "Eggs", "🥚", 12.0, checked = true),
                    item("c", "Cheddar", "🧀", 200.0, "g"),
                    item("x", "Receipt tape", "🧾", tick = "refused"),
                ),
            accountScope = "gallery",
            isReadOnly = false,
            listType = "grocery",
            isShared = true,
            canAdd = true,
            isAdmin = true,
            needsApproval = false,
        )

    fun house() =
        WatchListSnapshot(
            HOUSE,
            "House jobs",
            "🏠",
            "#FF9500",
            false,
            items =
                listOf(
                    item("t1", "Take the bins out", "🗑️", pending = true, by = "Sam", tick = "allowed"),
                    item("t2", "Hoover the stairs", "🧹", pending = true, by = "Alex", tick = "allowed"),
                    item("t3", "Water the plants", "🪴"),
                ),
            accountScope = "gallery",
            isReadOnly = false,
            listType = "todo",
            isShared = true,
            canAdd = true,
            isAdmin = true,
            needsApproval = true,
        )

    fun chores() =
        WatchListSnapshot(
            CHORES,
            "Kid's chores",
            "🧽",
            "#5856D6",
            false,
            items =
                listOf(
                    item("c1", "Make your bed", "🛏️", assignee = "You", assignedToMe = true, tick = "pending", due = 3_600),
                    item(
                        "c2",
                        "Tidy toys",
                        "🧸",
                        assignee = "You",
                        assignedToMe = true,
                        tick = "pending",
                        pending = true,
                        mine = true,
                        by = "You",
                    ),
                    item("c3", "Feed the cat", "🐈", assignee = "You", assignedToMe = true, tick = "pending", checked = true),
                    item("c4", "Set the table", "🍽️", tick = "pending"),
                ),
            accountScope = "gallery",
            isReadOnly = false,
            listType = "todo",
            isShared = true,
            canAdd = false,
            isAdmin = false,
            needsApproval = true,
        )

    fun nowNext() =
        WatchNowNext(
            "t",
            "Rome",
            "🇮🇹",
            "#FF2D55",
            "s",
            "2026-12-18",
            "p",
            "Colosseum",
            at.plusSeconds(3 * 3_600),
            at.plusSeconds(2 * 3_600),
            "Leave in",
            "12:00",
            "12 min walk",
            null,
        )

    /** The state each style draws; [role] picks what Home shows. */
    fun state(
        style: AppStyle = AppStyle.NATIVE,
        lists: List<WatchListSnapshot> = listOf(groceries(), house(), chores()),
        ready: Boolean = true,
        nowNext: List<WatchNowNext> = listOf(nowNext()),
        error: String? = null,
    ) = WatchState(lists, GROCERIES, isReadyForChanges = ready, syncError = error, style = style, nowNext = nowNext.take(MAX))

    fun context(
        style: AppStyle = AppStyle.NATIVE,
        lists: List<WatchListSnapshot> = listOf(groceries(), house(), chores()),
    ) = PhoneListsContext(
        "gallery",
        WatchSnapshotJson.encode(lists),
        GROCERIES,
        1.0,
        version = 2,
        style = style.raw,
        nowNext = WatchNowNext.encode(listOf(nowNext())),
    )
}
