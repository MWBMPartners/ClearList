package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.GroupLogic
import com.mwbm.clearlist.core.model.AccentColors
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.GroupError
import com.mwbm.clearlist.core.network.GroupText
import com.mwbm.clearlist.core.network.RulesReply
import com.mwbm.clearlist.core.network.ShareInvite
import java.util.UUID

/**
 * Creating, filling, sharing and deleting groups (docs/groups/DESIGN.md §2.4, §5.2, §5.3 2-4). A personal group is a local change
 * that goes in the next backup; a shared one is online only, through the server's RPCs, then a pull. A group is a top-level list
 * whose layout is "group" and which holds no items (D4).
 */
public class GroupRepository(
    private val store: ListStore,
    private val lists: ListRepository,
    private val engine: SharedListSyncEngine,
) {
    /** A new personal group (New Group): name, emoji and accent (§5.3 2). */
    public suspend fun createGroup(
        name: String,
        emoji: String,
        accentColorHex: String = AccentColors.LIST_DEFAULT,
    ): ClearList? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        return lists.createList(
            ClearList(
                name = trimmed,
                emoji = emoji,
                accentColorHex = accentColorHex,
                listType = ListType.GENERAL,
                layout = GroupLayout.GROUP,
            ),
        )
    }

    /**
     * Files [list] in the folder [group] (§5.3 4, D46): out of the folder it is in first, then into the new one, by `group_id`
     * where the server can hold it ([GroupLogic.usesGroupId]) and else by `folderID`. In a private folder a `group_id` move is
     * a local change that starts by following the folder's rules (D31); in a shared one the server moves it
     * ([SharedListSyncEngine.moveListIntoGroup]). Returns null when it went, else the words to show.
     */
    public suspend fun addList(
        group: ClearList,
        list: ClearList,
    ): String? {
        if (lists.isKept(list)) return SharedListError.KeptIsPrivate().message
        if (!GroupLogic.canFile(list) || folderHolding(list)?.id == group.id) return null
        removeList(list)?.let { return it }
        val current = store.list(list.key) ?: return null
        if (!GroupLogic.usesGroupId(current, group, canManage(group))) {
            setFolderId(current, group.id)
        } else if (group.isSharedRemotely) {
            return refusal { engine.moveListIntoGroup(current.id, group.id) }
        } else {
            lists.editList(current) { it.copy(groupId = group.id, rules = group.rules, rulesFollowGroup = true) }
        }
        return null
    }

    /** Takes [list] out of its folder (§5.3 4): it keeps its current rules as its own (D14, D31). */
    public suspend fun removeList(list: ClearList): String? {
        val folder = folderHolding(list)
        if (folder != null && list.groupId == folder.id) {
            if (folder.isSharedRemotely) {
                refusal { engine.moveListOutOfGroup(list.id) }?.let { return it }
            } else {
                lists.editList(list) { it.copy(groupId = null, rulesFollowGroup = true) }
            }
        }
        setFolderId(list, null)
        return null
    }

    /** The folder [list] is in on this device (D46); null for none. */
    private suspend fun folderHolding(list: ClearList): ClearList? =
        GroupLogic
            .folders(listOfNotNull(list.groupId, list.folderId).flatMap { store.copies(it) }.filter(lists::isMine))
            .let { folders -> folders[GroupLogic.folderOf(list, folders)] }

    /** This person's own filing: on this device only, so a view-only member may do it too, and nothing is sent (D46). */
    private suspend fun setFolderId(
        list: ClearList,
        id: UUID?,
    ) {
        // The copy may have become a shared one since it was read.
        for (copy in store.copies(list.id).filter(lists::isMine)) {
            store.edit(copy.key) { current -> if (current.folderId != id) saveList(current.copy(folderId = id)) }
        }
    }

    private suspend fun refusal(move: suspend () -> Unit): String? =
        try {
            move()
            null
        } catch (e: GroupError) {
            e.text() ?: GroupText.TRY_AGAIN
        } catch (e: kotlin.coroutines.cancellation.CancellationException) {
            throw e
        } catch (_: Exception) {
            GroupText.OFFLINE
        }

    /** Renames the group (§5.3 1). */
    public suspend fun rename(
        group: ClearList,
        name: String,
    ): ClearList? = lists.rename(group, name)

    /** Archives the group root only (D16): its lists keep their rows and read as archived with it. */
    public suspend fun archive(group: ClearList): ClearList? = lists.archive(group, null)

    /**
     * Deletes the group (D17). [keepLists] "Delete group, keep its lists": the lists survive as top-level lists (a personal
     * group detaches them here; the server detaches a shared group's). Otherwise each list is deleted by the normal list delete
     * first. [inGroup] are the group's lists as Home shows them.
     */
    public suspend fun deleteGroup(
        group: ClearList,
        inGroup: List<ClearList>,
        keepLists: Boolean,
    ) {
        if (keepLists) {
            for (list in inGroup) {
                // A shared folder's `group_id`s are cleared by the server.
                if (list.groupId == group.id && !group.isSharedRemotely) {
                    lists.editList(list) { it.copy(groupId = null, rulesFollowGroup = true) }
                }
                setFolderId(list, null)
            }
        } else {
            for (list in inGroup) lists.deleteList(list)
        }
        lists.deleteList(group)
    }

    /** Shares the whole group by invite link (D7, D38): the owner shares; every list present and future follows. */
    public suspend fun shareGroup(group: ClearList): ShareInvite = engine.shareGroup(group.id)

    /** The lists inside [group] among [all] (Home's order). */
    public fun listsIn(
        group: ClearList,
        all: List<ClearList>,
    ): List<ClearList> =
        GroupLogic
            .home(all)
            .sections
            .firstOrNull { it.group.id == group.id }
            ?.lists
            .orEmpty()

    /** Whether the person may move lists in and out of [group]: its owner, or one of its admins (D13, D14). */
    public fun canManage(group: ClearList): Boolean = !group.isSharedRemotely || engine.itemActor(group).isAdmin

    /** The owner sets rules for a list or a group; null resets a grouped list to follow its group (D30, D31). */
    public suspend fun setRules(
        list: ClearList,
        rules: ListRules?,
    ): RulesReply = engine.setListRules(list.id, rules)

    /** Only the owner changes the rules; everyone else reads them (§5.3 7). */
    public fun canSetRules(list: ClearList): Boolean = !list.isSharedRemotely || list.shareRole == ShareRole.OWNER
}
