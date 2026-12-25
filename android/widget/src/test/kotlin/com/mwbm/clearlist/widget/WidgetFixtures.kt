package com.mwbm.clearlist.widget

import androidx.test.core.app.ApplicationProvider
import com.mwbm.clearlist.core.designsystem.component.ItemIcons
import com.mwbm.clearlist.core.featureslogic.NowNextEntry
import com.mwbm.clearlist.core.featureslogic.TodayModel
import com.mwbm.clearlist.core.featureslogic.WidgetGroupSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetItemSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import java.time.Instant
import java.time.ZoneId

/** The lists the List widget's tests and goldens draw (docs/widgets/DESIGN.md §11.4), as the app writes them (snapshot v2). */
internal object WidgetFixtures {
    const val SCOPE: String = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"

    /** The sample as a list the person can change, offering everything, as a personal list does. */
    val groceries: WidgetListSnapshot =
        sampleList(ItemIcons.library(ApplicationProvider.getApplicationContext())).copy(
            id = "0a1b2c3d-0000-4000-8000-000000000001",
            isReadOnly = false,
            accountScope = SCOPE,
        )

    fun item(
        id: String,
        name: String,
        emoji: String,
        checked: Boolean = false,
        tick: String = "allowed",
        pending: Boolean = false,
        assignee: String? = null,
        mine: Boolean = false,
        by: String? = null,
    ): WidgetItemSnapshot =
        WidgetItemSnapshot(
            id,
            name,
            emoji,
            1.0,
            "each",
            isChecked = checked,
            isPending = pending,
            tick = tick,
            assignee = assignee,
            assignedToMe = if (mine) true else null,
            addedBy = by,
        )

    /** A shared chores list as a member sees it (iOS `previewShared`): chips, a held tick, a refused row, a ticked tail and "+". */
    val chores: WidgetListSnapshot =
        WidgetListSnapshot.SAMPLE.copy(
            id = "0a1b2c3d-0000-4000-8000-000000000009",
            name = "Home chores",
            emoji = "🧹",
            accentColorHex = "#2DD4BF",
            accountScope = SCOPE,
            isReadOnly = false,
            canAdd = true,
            isAdmin = false,
            needsApproval = true,
            isShared = true,
            listType = "todo",
            items =
                listOf(
                    item("1", "Take out bins", "🗑️", assignee = "Sam", mine = true),
                    item("2", "Empty dishwasher", "🍽️", tick = "pending", by = "Alex"),
                    item("3", "Water plants", "🪴", tick = "pending", pending = true, assignee = "Mia"),
                    item("4", "Hoover stairs", "🧽", tick = "refused", assignee = "Alexandria Jones"),
                    item("5", "Fold washing", "👕", by = "Bartholomew Smith"),
                    item("6", "Feed the cat", "🐈", checked = true, assignee = "Sam", mine = true),
                    item("7", "Post parcel", "📦", checked = true, tick = "refused"),
                ),
        )

    /** The sample as a view-only copy shows it: no "+", every row refused. */
    val viewOnly: WidgetListSnapshot =
        groceries.copy(isReadOnly = true, canAdd = false, items = groceries.items.map { it.copy(tick = "refused") })

    /** Three still to get, then the ticked ones, so the ticked tail shows even on the medium widget. */
    val tickedTail: WidgetListSnapshot =
        groceries.copy(items = groceries.items.map { it.copy(isChecked = it.id in setOf("2", "3", "5", "6", "8")) })

    val allDone: WidgetListSnapshot = groceries.copy(items = groceries.items.map { it.copy(isChecked = true) })

    // The Today, Group and Chores widgets' states (docs/widgets/DESIGN.md §11.4), drawn at NOW.

    /** The moment the Phase 2 goldens are drawn at; its day is 30 October in UTC, which the model reads in. */
    val NOW: Instant = Instant.parse("2026-10-30T09:41:00Z")
    val ZONE: ZoneId = ZoneId.of("UTC")

    private fun dueAt(
        list: WidgetListSnapshot,
        vararg ids: Pair<String, Instant?>,
    ): WidgetListSnapshot =
        list.copy(
            items =
                list.items.map { item ->
                    ids.firstOrNull { it.first == item.id }?.let { item.copy(dueAt = it.second) }
                        ?: item
                },
        )

    /** Groceries with an item due today and one overdue, chores with one given to the person, and a market list. */
    val todayLists: List<WidgetListSnapshot> =
        listOf(
            dueAt(groceries, "1" to NOW.minusSeconds(86_400), "2" to NOW.plusSeconds(3 * 3_600)),
            chores.copy(
                // Their ids are this list's own, as real ones are (UUIDs): a row's tag names its item.
                items =
                    chores.items.map {
                        val own = it.copy(id = "c-${it.id}")
                        if (it.id == "5") own.copy(dueAt = NOW.plusSeconds(5 * 3_600), assignedToMe = true, assignee = "Sam") else own
                    },
            ),
            WidgetListSnapshot.SAMPLE.copy(
                id = "0a1b2c3d-0000-4000-8000-000000000002",
                name = "Market",
                emoji = "🥕",
                accentColorHex = "#FF9500",
                listType = "grocery",
                accountScope = SCOPE,
                isReadOnly = false,
                items = listOf(item("m1", "Carrots", "🥕"), item("m2", "Leeks", "🌿"), item("m3", "Apples", "🍎", checked = true)),
            ),
        )

    /** The next plan: Tower of London in an hour, leave in 46 minutes (the widget's own sample). */
    val nextPlan: NowNextEntry =
        NowNextEntry(
            tripID = "00000000-0000-0000-0000-000000000000",
            tripName = "Spring tour",
            tripEmoji = "🧭",
            accentColorHex = "#2DD4BF",
            stopID = "00000000-0000-0000-0000-000000000001",
            day = "2026-10-30",
            planID = "00000000-0000-0000-0000-000000000002",
            planName = "Tower of London",
            start = NOW.plusSeconds(3_600),
            leaveBy = NOW.plusSeconds(46 * 60),
            caption = "Next · Tower of London · 10:41",
            startText = "10:41",
            journey = "14 min walking",
            modeSymbol = null,
        )

    private fun today(
        lists: List<WidgetListSnapshot>,
        next: NowNextEntry?,
    ): TodayModel = TodayModel.make(lists, listOfNotNull(next), groceries.id, NOW, ZONE)

    val todayFull: TodayModel = today(todayLists, nextPlan)
    val todayDueOnly: TodayModel = today(listOf(todayLists[0].copy(listType = "todo")), null)
    val todayShoppingOnly: TodayModel =
        today(listOf(todayLists[0].copy(items = todayLists[0].items.map { it.copy(dueAt = null) }), todayLists[2]), null)
    val todayEmpty: TodayModel = today(listOf(chores.copy(listType = "todo", items = emptyList())), null)

    /** A group of five lists (iOS `GroupWidget` preview). */
    val groupLists: List<WidgetListSnapshot> =
        listOf(
            listOf("🛒", "Groceries", "#34C759", "5", "8"),
            listOf("🎂", "Party food", "#FF2D55", "3", "6"),
            listOf("🎈", "Decorations", "#FF9500", "0", "4"),
            listOf("🎁", "Presents", "#5856D6", "2", "2"),
            listOf("📋", "Guests", "#007AFF", "1", "12"),
        ).mapIndexed { index, row ->
            val left = row[3].toInt()
            val total = row[4].toInt()
            WidgetListSnapshot.SAMPLE.copy(
                id = "0a1b2c3d-0000-4000-8000-0000000001%02d".format(index),
                name = row[1],
                emoji = row[0],
                accentColorHex = row[2],
                accountScope = SCOPE,
                items = (0 until total).map { item("g$index-$it", "Item $it", "•", checked = it >= left) },
            )
        }

    val group: WidgetGroupSnapshot = WidgetGroupSnapshot("g", "Birthday weekend", "🎉", "#FF2D55", groupLists.map { it.id })
    val oneListGroup: WidgetGroupSnapshot = group.copy(listIDs = groupLists.take(1).map { it.id })

    private fun pending(
        id: String,
        name: String,
        emoji: String,
        by: String,
        secondsAgo: Long,
    ): WidgetItemSnapshot =
        item(id, name, emoji, tick = "pending", pending = true).copy(pendingBy = by, pendingAt = NOW.minusSeconds(secondsAgo))

    /** Waiting ticks on a shared chores list the person runs. */
    val approvalLists: List<WidgetListSnapshot> =
        listOf(
            chores.copy(
                isAdmin = true,
                items =
                    listOf(
                        pending("a1", "Take out bins", "🗑️", "Mia", 300),
                        pending("a2", "Empty dishwasher", "🍽️", "Alex", 200),
                        pending("a3", "Water plants", "🌱", "Sam", 100),
                        item("a4", "Hoover stairs", "🧽"),
                        pending("a5", "Fold washing", "👕", "Mia", 50),
                        pending("a6", "Wipe the table", "🧽", "Sam", 40),
                        pending("a7", "Feed the cat", "🐈", "Alex", 30),
                    ),
            ),
        )

    /** A second list the same person approves on, so "Approve All" spans two lists. */
    val approvalsTwoLists: List<WidgetListSnapshot> =
        approvalLists +
            approvalLists.single().copy(
                id = "0a1b2c3d-0000-4000-8000-00000000000a",
                name = "Garden",
                emoji = "🌳",
                items = listOf(pending("b1", "Mow lawn", "🌿", "Mia", 20)),
            )

    /** A child's chores: one done, one waiting for approval, three to do. */
    val childLists: List<WidgetListSnapshot> =
        listOf(
            chores.copy(
                items =
                    listOf(
                        item("c1", "Take out bins", "🗑️", assignee = "Sam", mine = true),
                        item("c2", "Empty dishwasher", "🍽️", mine = true),
                        item("c3", "Water plants", "🌱", tick = "pending", pending = true, mine = true).copy(pendingMine = true),
                        item("c4", "Fold washing", "👕", assignee = "Sam", mine = true),
                        item("c5", "Feed the cat", "🐈", checked = true, assignee = "Sam", mine = true),
                    ),
            ),
        )

    /** Every chore done and ticked. */
    val allDoneLists: List<WidgetListSnapshot> =
        listOf(
            chores.copy(
                items =
                    childLists.single().items.map {
                        it.copy(isChecked = true, isPending = false, pendingMine = null, tick = "allowed")
                    },
            ),
        )

    const val NOTICE: String = "Couldn't approve. Open ClearList to try again."
}
