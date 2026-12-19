package com.mwbm.clearlist.widget

import com.mwbm.clearlist.core.featureslogic.WidgetItemSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot

/** The lists the List widget's tests and goldens draw (docs/widgets/DESIGN.md §11.4), as the app writes them (snapshot v2). */
internal object WidgetFixtures {
    const val SCOPE: String = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"

    /** The sample as a list the person can change, offering everything, as a personal list does. */
    val groceries: WidgetListSnapshot =
        WidgetListSnapshot.SAMPLE.copy(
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
}
