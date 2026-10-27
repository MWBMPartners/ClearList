package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import java.util.UUID

/**
 * The engine's view of the local database (Room implements it in
 * `:core:database`; iOS reads SwiftData directly). Reads are scoped: a shared
 * copy belongs to one account, and only the current account's copy is synced.
 */
public interface SharedListStore {
    /** The copy the engine syncs for [scope]: its shared copy, else the personal list it backs up (iOS `fetchList`). */
    public suspend fun list(
        listId: UUID,
        scope: String,
    ): ClearList?

    /** Every list on this device, personal and shared (the personal backup picks its own). */
    public suspend fun allLists(): List<ClearList>

    /** Every shared list visible to [scope]. */
    public suspend fun sharedLists(scope: String): List<ClearList>

    public suspend fun items(listId: UUID): List<ListItem>

    /** An item of one of [scope]'s shared lists, with its list's id (iOS `fetchItem`). */
    public suspend fun item(
        itemId: UUID,
        scope: String,
    ): StoredItem?

    /** Inserts or replaces an item of [listId]. */
    public suspend fun saveItem(
        listId: UUID,
        item: ListItem,
    )

    public suspend fun saveList(list: ClearList)

    public suspend fun deleteItem(itemId: UUID)

    /** Deletes a list and its items. */
    public suspend fun deleteList(listId: UUID)

    /**
     * In one transaction, replaces the list stored as [oldListId] (and its
     * items) with [list] and [items]: Stop Sharing gives the personal copy new
     * ids, so it can't collide with the server's rows.
     */
    public suspend fun replaceList(
        oldListId: UUID,
        list: ClearList,
        items: List<ListItem>,
    )

    /** Records who added an item when it's first sent, without touching anything else on the row. */
    public suspend fun setAddedBy(
        itemId: UUID,
        name: String,
    )
}

public data class StoredItem(
    val item: ListItem,
    val listId: UUID,
)
