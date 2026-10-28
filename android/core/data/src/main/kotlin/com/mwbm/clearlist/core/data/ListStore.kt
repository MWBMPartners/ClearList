package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/**
 * The lists and items the screens show and change (Room implements it in `:core:database`; iOS reads SwiftData
 * through `@Query` and edits the models in place). Reads are flows: the rows now, then again after every change.
 *
 * A list is one stored copy, named by its [ListKey]: its id and its account ([ClearList.sharedAccountScope], none
 * for a personal list). Writes reach exactly that copy, never another account's copy of the same shared list
 * (SYNC_SPEC §1.2). Screens write through [ListRepository], which tells the sync engine.
 */
public interface ListStore {
    /** Lists [scope] sees (iOS `isVisible(in:)`) that are neither archived nor templates (iOS Home's pinned and regular queries). */
    public fun activeLists(scope: String): Flow<List<ClearList>>

    /** Templates [scope] sees that aren't archived (iOS `HomeView.templateFilter`). */
    public fun templates(scope: String): Flow<List<ClearList>>

    /** Archived lists and templates [scope] sees (iOS Home's archive query). */
    public fun archivedLists(scope: String): Flow<List<ClearList>>

    /** The items of every list [scope] sees, by list. */
    public fun visibleItems(scope: String): Flow<Map<ListKey, List<ListItem>>>

    /** The household's "you" (iOS `householdMe`, the first current-user member): personal-list items are given to that name. */
    public fun householdMeName(): Flow<String?>

    public suspend fun list(key: ListKey): ClearList?

    /** Every stored copy of [id]: a personal list, and any account's shared copy. */
    public suspend fun copies(id: UUID): List<ClearList>

    public suspend fun items(key: ListKey): List<ListItem>

    /** Stores a new list with [items], in one transaction (a stored copy with the same key is replaced, its items kept). */
    public suspend fun insertList(
        list: ClearList,
        items: List<ListItem> = emptyList(),
    )

    /**
     * Runs [change] on one copy's rows in a single write transaction, so nothing written meanwhile (a pull, another
     * screen) is lost between reading and writing. [change] gets the list as stored now. Null, with nothing
     * written, when that copy is gone.
     */
    public suspend fun <T> edit(
        key: ListKey,
        change: suspend ListRows.(list: ClearList) -> T,
    ): T?
}

/** One list copy's rows, inside [ListStore.edit]. */
public interface ListRows {
    public suspend fun items(): List<ListItem>

    public suspend fun item(id: UUID): ListItem?

    /** Saves the list, which must be the copy being edited (same id and account). */
    public suspend fun saveList(list: ClearList)

    /** Inserts or replaces an item of this copy. */
    public suspend fun saveItem(item: ListItem)

    public suspend fun deleteItem(id: UUID)

    /** Deletes this copy with its items. */
    public suspend fun deleteList()
}

/** The emoji the person chose per item name (iOS `RememberedEmoji`), by `EmojiMemory.key`. */
public fun interface RememberedEmoji {
    public suspend fun remembered(): Map<String, String>
}
