package com.mwbm.clearlist.feature.groups

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.ListType
import java.util.UUID

/**
 * The states the group screens are shot in: a "Holiday" group with Packing, Food and Travel lists, shared with Alex and Jo, and
 * two ticks waiting for an admin. Ids are fixed so a golden never changes between runs.
 */
internal object GroupsSamples {
    private fun id(n: Int) = UUID.fromString("00000000-0000-4000-8000-0000000000%02x".format(n))

    val group: ClearList =
        ClearList(id = id(1), name = "Holiday", emoji = "🏖️", accentColorHex = "#FF9500", layout = GroupLayout.GROUP)

    val lists =
        listOf(
            GroupPageList(id(2), "Packing", "🧳", ListType.GENERAL, "#007AFF", 7),
            GroupPageList(id(3), "Food and drink", "🍉", ListType.GROCERY, "#34C759", 12),
            GroupPageList(id(4), "Things to book", "🎟️", ListType.TODO, "#AF52DE", 0),
        )

    val pageOwner =
        GroupPageState(
            group = group,
            lists = lists,
            memberNames = listOf("Sam", "Alex", "Jo"),
            isShared = true,
            canManage = true,
            rulesPresetName = "Everyday",
        )

    val pageWithOtherItems = pageOwner.copy(otherItems = listOf("Passports", "Travel adapter"))

    val everyday = ListRulesState(name = "Holiday", rules = ListRules.EVERYDAY, canEdit = true)
    val chores = ListRulesState(name = "Holiday", rules = ListRules.CHORES, canEdit = true)
    val custom = ListRulesState(name = "Holiday", rules = ListRules.EVERYDAY.copy(membersAdd = false, membersClear = false), canEdit = true)
    val followingGroup = ListRulesState(name = "Packing", rules = ListRules.CHORES, canEdit = true, followGroup = true)
    val customised = ListRulesState(name = "Packing", rules = ListRules.EVERYDAY, canEdit = true, followGroup = false)
    val readOnly = ListRulesState(name = "Packing", rules = ListRules.CHORES, canEdit = false, ownerName = "Sam")

    val waiting =
        listOf(
            PendingTickRowState(id(10), "Take out the bins", "🗑️", "Alex"),
            PendingTickRowState(id(11), "Water the plants", "🪴", "Jo", isMine = true),
        )

    val history =
        HistoryState(
            rows =
                listOf(
                    HistoryRowState(id(20), "Sunscreen", "🧴", "cleared", "Sam", "Alex", "2 Dec", "Alex", "3 Dec", true),
                    HistoryRowState(id(21), "Beach towels", "🏖️", "removed", "Jo", null, null, "Sam", "1 Dec", true),
                    HistoryRowState(id(22), "Biscuits", "🍪", "not_added", "Jo", null, null, null, null, true),
                ),
            canEmpty = true,
        )

    val historyMember = HistoryState(rows = history.rows.take(2).map { it.copy(canRestore = it.addedBy == "Jo") }, canEmpty = false)

    val people =
        listOf(
            GroupPerson("a", "Sam", "owner", false),
            GroupPerson("b", "Alex", "editor", true),
            GroupPerson("c", "Jo", "viewer", false),
        )

    val addChoices =
        listOf(
            AddListChoice(id(30), "Groceries", "🛒", ListType.GROCERY, "#34C759"),
            AddListChoice(id(31), "Flat chores", "🧹", ListType.GENERAL, "#007AFF"),
            AddListChoice(id(32), "Gift ideas", "🎁", ListType.GENERAL, "#FF2D55"),
        )

    val moveTargets =
        listOf(
            MoveTarget(id(1), "Holiday", "🏖️", "#FF9500"),
            MoveTarget(id(5), "Family", "👨‍👩‍👧", "#FF2D55"),
        )
}
