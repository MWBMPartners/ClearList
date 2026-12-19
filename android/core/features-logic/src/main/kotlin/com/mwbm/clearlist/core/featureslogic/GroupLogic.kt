package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.core.model.ShareRole
import java.util.UUID

/** A group and the lists that show inside it on Home (docs/groups/DESIGN.md §5.3 1). */
public data class GroupSection(
    val group: ClearList,
    val lists: List<ClearList>,
)

/** Home's lists split into group sections and the lists that show on their own. */
public data class GroupedHome(
    val sections: List<GroupSection>,
    val ungrouped: List<ClearList>,
)

/** List groups: pure rules for Home, the pickers and the role maths (docs/groups/DESIGN.md D2, D6, D13, §5.1). */
public object GroupLogic {
    /**
     * Splits Home's everyday lists. A list whose group isn't among [lists] (a list-only member can't read it) is an ordinary
     * list (scope 8, §5.2). A group with no lists still shows. Order inside a group follows [lists].
     */
    public fun home(lists: List<ClearList>): GroupedHome {
        val groups = lists.filter { it.isGroup }
        val byGroup = groups.associateBy { it.id }
        val members = lists.filter { it.isGrouped && it.groupId in byGroup }.groupBy { it.groupId }
        val sections = groups.map { GroupSection(it, members[it.id].orEmpty()) }
        val ungrouped = lists.filter { !it.isGroup && !(it.isGrouped && it.groupId in byGroup) }
        return GroupedHome(sections, ungrouped)
    }

    /** The higher of two roles on a list: owner over editor over viewer (D6). Null reads as no access. */
    public fun higher(
        a: ShareRole?,
        b: ShareRole?,
    ): ShareRole? {
        fun rank(role: ShareRole?): Int =
            when (role) {
                ShareRole.OWNER -> 3
                ShareRole.EDITOR -> 2
                ShareRole.VIEWER -> 1
                else -> 0
            }
        val best = if (rank(a) >= rank(b)) a else b
        return best?.takeIf { rank(it) > 0 }
    }

    /**
     * The lists the "Add lists" picker offers (§5.3 2): top-level, not trips, groups or already grouped, not archived, and owned
     * by the person (D13). In a shared group a list with bills can't move ([hasBills]).
     */
    public fun eligibleToAdd(
        lists: List<ClearList>,
        groupIsShared: Boolean,
        hasBills: (UUID) -> Boolean = { false },
    ): List<ClearList> =
        lists.filter {
            it.parentListId == null &&
                !it.isItinerary &&
                !it.isGroup &&
                it.groupId == null &&
                !it.isArchived &&
                !it.isTemplate &&
                (it.shareRole == null || it.shareRole == ShareRole.OWNER) &&
                !(groupIsShared && hasBills(it.id))
        }

    /** The groups a list can move to (§5.3 4): live groups where the person is the owner or an admin ([isAdminOf]). */
    public fun movableTargets(
        lists: List<ClearList>,
        isAdminOf: (ClearList) -> Boolean,
    ): List<ClearList> = lists.filter { it.isGroup && !it.isArchived && (it.shareRole == null || isAdminOf(it)) }

    /** A new group has room for [adding] more lists (D5): at most 50 live lists, not counting the root. */
    public fun hasRoom(
        liveCount: Int,
        adding: Int = 1,
    ): Boolean = liveCount + adding <= GroupLayout.MAX_LISTS

    /**
     * The picker line "List · Group" for people who can see the group (D39); null when the list isn't in a readable group.
     */
    public fun pickerSubtitle(
        list: ClearList,
        lists: List<ClearList>,
    ): String? = if (list.isGrouped) lists.firstOrNull { it.id == list.groupId && it.isGroup }?.name else null
}
