package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import java.util.UUID

/**
 * The engine's view of the local database (Room implements it in
 * `:core:database`; iOS reads SwiftData directly). Every call names the
 * account scope it acts for, as stored rows are keyed by `(accountScope, id)`:
 * a device can hold account A's and account B's copies of one shared list
 * (SYNC_SPEC §1.2), and a call for one account must never reach the other's.
 *
 * For a [scope], a list id means that account's shared copy when it has one,
 * else the personal list with that id (personal lists are visible to every
 * account); an item id means an item of that copy. The engine passes the
 * scope of the account it is configured for.
 */
public interface SharedListStore {
    /** The copy the engine works on for [scope]: its shared copy, else the personal list (iOS `fetchList`). */
    public suspend fun list(
        listId: UUID,
        scope: String,
    ): ClearList?

    /** Every list on this device, personal and shared (the personal backup picks its own). */
    public suspend fun allLists(): List<ClearList>

    /** Every shared list visible to [scope]. */
    public suspend fun sharedLists(scope: String): List<ClearList>

    /** The items of the copy [list] returns for [scope]. */
    public suspend fun items(
        listId: UUID,
        scope: String,
    ): List<ListItem>

    /** An item of one of [scope]'s shared lists, with its list's id (iOS `fetchItem`). */
    public suspend fun item(
        itemId: UUID,
        scope: String,
    ): StoredItem?

    /** Inserts or replaces an item of [scope]'s copy of [listId]. Nothing happens when that list is gone. */
    public suspend fun saveItem(
        listId: UUID,
        item: ListItem,
        scope: String,
    )

    /**
     * Inserts or updates a list, stored under [ClearList.sharedAccountScope]
     * (or as a personal list without one). A personal list that becomes a
     * shared copy (shared, or joined onto) moves to its account's scope with
     * its items, as iOS edits the one model in place.
     */
    public suspend fun saveList(list: ClearList)

    /**
     * Applies [change] to the copy [list] returns for [scope] as it's stored now, in one transaction with the read, so
     * nothing written meanwhile (a screen's edit) is lost; nothing is written when [change] returns it unchanged.
     * [change] keeps the copy (its id and account). Returns the list as stored afterwards, null when it has gone.
     */
    public suspend fun updateList(
        listId: UUID,
        scope: String,
        change: (ClearList) -> ClearList,
    ): ClearList?

    /**
     * [updateList] for one item of that copy: [change] gets the item as stored now and keeps its id. Null, with nothing
     * written, when the item or its list has gone.
     */
    public suspend fun updateItem(
        listId: UUID,
        itemId: UUID,
        scope: String,
        change: (ListItem) -> ListItem,
    ): ListItem?

    public suspend fun deleteItem(
        itemId: UUID,
        scope: String,
    )

    /** Deletes [scope]'s copy of a list and its items. */
    public suspend fun deleteList(
        listId: UUID,
        scope: String,
    )

    /**
     * Stop Sharing (iOS re-ids the model in place): in one transaction,
     * [scope]'s copy of [listId] becomes [detached], a personal list with a
     * new id, and every item gets a fresh id. Whatever hangs off the list and
     * its items (recipes, photos) moves with them; nothing is deleted.
     */
    public suspend fun rekeyList(
        listId: UUID,
        scope: String,
        detached: ClearList,
    )

    // Trips (M5 design §8; each one transaction)

    /** The lists visible to [scope] (its shared copies, and personal lists) that are [rootId] or have it as their root. */
    public suspend fun listsInTree(
        rootId: UUID,
        scope: String,
    ): List<ClearList>

    /**
     * [saveList] for several lists in one transaction, in order (a tree marked shared moves to the account's scope with its
     * items, photos and recipes at once; iOS edits the models in place).
     */
    public suspend fun saveLists(lists: List<ClearList>)

    /** [saveLists], then each list's [items] (by list id) as [saveItem] does, in one transaction: all of it, or it throws. */
    public suspend fun saveTree(
        lists: List<ClearList>,
        items: Map<UUID, List<ListItem>>,
        scope: String,
    )

    /** Deletes [scope]'s copies of [listIds] (a subtree, deepest first) and their items, in one transaction. */
    public suspend fun deleteSubtree(
        listIds: List<UUID>,
        scope: String,
    )

    /**
     * New keys for several lists in one transaction (Stop Sharing of a tree, a detach, a re-adoption; iOS re-ids the models in
     * place): each `(old id, new list)` in [lists] becomes the new list (its id, scope, parent and root as given), and each
     * of its items takes the id [itemIds] gives it (a fresh one when it has none). Photos and recipes move with them;
     * nothing is deleted.
     */
    public suspend fun rekeyTree(
        scope: String,
        lists: List<Pair<UUID, ClearList>>,
        itemIds: Map<UUID, UUID>,
    )

    /** Records who added an item when it's first sent, without touching anything else on the row. */
    public suspend fun setAddedBy(
        itemId: UUID,
        name: String,
        scope: String,
    )
}

public data class StoredItem(
    val item: ListItem,
    val listId: UUID,
)
