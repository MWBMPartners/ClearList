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
    /** A list that can be filed in a folder (D46): top level, and not a folder, a template or an archived list. */
    public fun canFile(list: ClearList): Boolean = list.parentListId == null && !list.isGroup && !list.isTemplate && !list.isArchived

    /** The folders among [lists], by id: what [folderOf] looks in. */
    public fun folders(lists: List<ClearList>): Map<UUID, ClearList> = lists.filter { it.isGroup }.associateBy { it.id }

    /**
     * The folder [list] shows in among [folders], those on this device (D46): `group_id`'s when it is one of them, else
     * `folderID`'s. A folder this person lost access to holds only what the server still files there.
     */
    public fun folderOf(
        list: ClearList,
        folders: Map<UUID, ClearList>,
    ): UUID? {
        if (list.parentListId != null || list.isGroup) return null
        return list.groupId?.takeIf { it in folders }
            ?: list.folderId?.takeIf { id -> folders[id]?.let { it.shareRole != ShareRole.REVOKED } == true }
    }

    /**
     * Whether [folder] holds [list] by `group_id`, which the server keeps (D46): a personal list in a private folder, or a list
     * this person owns in a shared folder they manage. A trip, and everything else, is held by `folderID` on this device.
     */
    public fun usesGroupId(
        list: ClearList,
        folder: ClearList,
        canManage: Boolean,
    ): Boolean =
        !list.isItinerary &&
            if (folder.isSharedRemotely) {
                canManage && (!list.isSharedRemotely || list.shareRole == ShareRole.OWNER)
            } else {
                !list.isSharedRemotely
            }

    /**
     * Splits Home's everyday lists into folders and the lists in none ([folderOf]). A folder with no lists still shows. Order
     * inside a folder follows [lists].
     */
    public fun home(lists: List<ClearList>): GroupedHome {
        val folders = folders(lists)
        val held = lists.filter { !it.isGroup }.groupBy { folderOf(it, folders) }
        val sections = lists.filter { it.isGroup }.map { GroupSection(it, held[it.id].orEmpty()) }
        return GroupedHome(sections, held[null].orEmpty())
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
     * The lists the "Add Lists" picker offers (§5.3 2, D46): any that can be filed and is in no folder. In a shared folder a
     * list with bills can't move ([hasBills]).
     */
    public fun eligibleToAdd(
        lists: List<ClearList>,
        folderIsShared: Boolean,
        hasBills: (UUID) -> Boolean = { false },
    ): List<ClearList> {
        val folders = folders(lists)
        return lists.filter { canFile(it) && folderOf(it, folders) == null && !(folderIsShared && hasBills(it.id)) }
    }

    /** The folders a list can move to (§5.3 4): any live one (D46). */
    public fun movableTargets(lists: List<ClearList>): List<ClearList> =
        lists.filter { it.isGroup && !it.isArchived && it.shareRole != ShareRole.REVOKED }

    /** A new group has room for [adding] more lists (D5): at most 50 live lists, not counting the root. */
    public fun hasRoom(
        liveCount: Int,
        adding: Int = 1,
    ): Boolean = liveCount + adding <= GroupLayout.MAX_LISTS

    /** The picker line "List · Folder" (D39); null when the list is in no folder on this device. */
    public fun pickerSubtitle(
        list: ClearList,
        lists: List<ClearList>,
    ): String? = folders(lists).let { folders -> folders[folderOf(list, folders)]?.name }
}
