package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * [ListDeleter]'s storage and sync (iOS `ListDeletion`): a list is available while the screen still has it (sync
 * may delete it during the Undo window), and goes through [ListRepository.deleteList]. A personal list's deletion
 * runs on [writes], so it finishes even if the screen goes away right after the window ends.
 */
public class RepositoryListDeletion(
    private val repository: ListRepository,
    private val writes: CoroutineScope,
    /** Every list the screen has now: active, templates and archived, including any it hides while a delete waits. */
    private val shown: () -> Collection<ClearList>,
    /** A trip goes with its stops and their plans ([TripRepository.deleteTrip], iOS `ListDeletion.delete`, ViewsHomeView.swift:1517-1524). */
    private val trips: TripRepository? = null,
) : ListDeletionPort {
    override fun isAvailable(list: ClearList): Boolean = shown().any { it.key == list.key }

    override fun deletePersonal(list: ClearList) {
        writes.launch { delete(list) }
    }

    override suspend fun deleteShared(list: ClearList) {
        delete(list)
    }

    private suspend fun delete(list: ClearList) {
        if (trips != null && list.isItinerary && !list.isStop) trips.deleteTrip(list) else repository.deleteList(list)
    }
}

/**
 * [ItemDeleteUndo]'s storage and sync for one list screen: an item is available while that list and the item are
 * still on it (a collaborator may delete either during the window), and its deletion goes through
 * [ListRepository.commitPendingDelete] (which also deletes it from a list made view-only during the window), on
 * [writes] so it finishes even if the screen goes away.
 */
public class RepositoryItemDeletion(
    private val repository: ListRepository,
    private val writes: CoroutineScope,
    /** The list as the screen has it now; null once it's gone. */
    private val list: () -> ClearList?,
    /** Its items as the screen has them now (the one waiting out its window included). */
    private val items: () -> Collection<ListItem>,
) : ItemDeletionPort {
    override fun isAvailable(item: ListItem): Boolean = list() != null && items().any { it.id == item.id }

    override fun delete(item: ListItem) {
        val list = list() ?: return
        writes.launch { repository.commitPendingDelete(list, item.id) }
    }
}

/**
 * Makes a screen's [ListDeleter] (Home and the archive share one, as on iOS). It lives as long as the screen
 * ([scope], whose end drops a window still open, as iOS's deleter goes with its view); the deletion itself runs on
 * the app's [writes] scope.
 */
public class ListDeleterFactory(
    private val repository: ListRepository,
    private val writes: CoroutineScope,
    private val trips: TripRepository? = null,
) {
    public fun create(
        scope: CoroutineScope,
        shown: () -> Collection<ClearList>,
    ): ListDeleter = ListDeleter(scope, RepositoryListDeletion(repository, writes, shown, trips))
}

/** Makes a list screen's [ItemDeleteUndo], recorded in [pendingItemDelete] so a deletion the app dies during finishes at launch. */
public class ItemDeleteUndoFactory(
    private val repository: ListRepository,
    private val pendingItemDelete: PendingItemDelete,
    private val writes: CoroutineScope,
) {
    public fun create(
        scope: CoroutineScope,
        list: () -> ClearList?,
        items: () -> Collection<ListItem>,
    ): ItemDeleteUndo = ItemDeleteUndo(scope, RepositoryItemDeletion(repository, writes, list, items), pendingItemDelete)
}
