package com.mwbm.clearlist.core.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import com.mwbm.clearlist.core.database.entity.ListItemEntity
import com.mwbm.clearlist.core.database.entity.ListItemPhotoEntity
import kotlinx.coroutines.flow.Flow
import java.util.UUID

/** Items and their photos, keyed by `(accountScope, id)`. An item can only be saved onto a stored list. */
@Dao
public interface ListItemDao {
    @Upsert
    public suspend fun upsert(item: ListItemEntity)

    @Upsert
    public suspend fun upsertAll(items: List<ListItemEntity>)

    @Query("SELECT * FROM list_items WHERE accountScope = :accountScope AND id = :id")
    public suspend fun item(
        accountScope: String,
        id: UUID,
    ): ListItemEntity?

    @Query("SELECT * FROM list_items WHERE accountScope = :accountScope AND listId = :listId ORDER BY sortOrder, createdAt")
    public suspend fun items(
        accountScope: String,
        listId: UUID,
    ): List<ListItemEntity>

    @Query("SELECT * FROM list_items WHERE accountScope = :accountScope AND listId = :listId ORDER BY sortOrder, createdAt")
    public fun observeItems(
        accountScope: String,
        listId: UUID,
    ): Flow<List<ListItemEntity>>

    /** Items of every list visible to [scope]: Home's cards and search. */
    @Query(
        "SELECT list_items.* FROM list_items JOIN lists " +
            "ON lists.accountScope = list_items.accountScope AND lists.id = list_items.listId " +
            "WHERE $VISIBLE_TO_SCOPE ORDER BY list_items.listId, list_items.sortOrder, list_items.createdAt",
    )
    public fun observeVisibleItems(scope: String): Flow<List<ListItemEntity>>

    /** [observeVisibleItems]' rows that show another item, or are shown by one: all that looking for linked rows reads. */
    @Query(
        "SELECT list_items.* FROM list_items JOIN lists " +
            "ON lists.accountScope = list_items.accountScope AND lists.id = list_items.listId " +
            "WHERE $VISIBLE_TO_SCOPE AND (list_items.sameItemID IS NOT NULL OR list_items.id IN " +
            "(SELECT sameItemID FROM list_items WHERE sameItemID IS NOT NULL)) " +
            "ORDER BY list_items.listId, list_items.sortOrder, list_items.createdAt",
    )
    public fun observeLinkedItems(scope: String): Flow<List<ListItemEntity>>

    /** The meals, and what meal plans put on lists, of the everyday lists visible to [scope]: what Home reads. */
    @Query(
        "SELECT list_items.* FROM list_items JOIN lists " +
            "ON lists.accountScope = list_items.accountScope AND lists.id = list_items.listId " +
            "WHERE $VISIBLE_TO_SCOPE AND lists.isArchived = 0 AND lists.parentListId IS NULL AND lists.isTemplate = 0 " +
            "AND (list_items.mealJSON IS NOT NULL OR list_items.mealShoppingJSON IS NOT NULL) " +
            "ORDER BY list_items.listId, list_items.sortOrder, list_items.createdAt",
    )
    public fun observeMealItems(scope: String): Flow<List<ListItemEntity>>

    /** The items of the lists [ClearListDao.observeScheduledLists] returns, in [observeVisibleItems]'s order: what reminders read. */
    @Query(
        "SELECT list_items.* FROM list_items JOIN lists " +
            "ON lists.accountScope = list_items.accountScope AND lists.id = list_items.listId " +
            "WHERE $VISIBLE_TO_SCOPE AND $IS_SCHEDULED_LIST ORDER BY list_items.listId, list_items.sortOrder, list_items.createdAt",
    )
    public fun observeScheduledListItems(scope: String): Flow<List<ListItemEntity>>

    /** The items with details on the lists [ClearListDao.observeHomeTreeLists] returns: what date reminders read. */
    @Query(
        "SELECT list_items.* FROM list_items JOIN lists " +
            "ON lists.accountScope = list_items.accountScope AND lists.id = list_items.listId " +
            "WHERE $VISIBLE_TO_SCOPE AND $IS_HOME_TREE_LIST AND list_items.factsJSON != '' " +
            "ORDER BY list_items.listId, list_items.sortOrder, list_items.createdAt",
    )
    public fun observeDatedItems(scope: String): Flow<List<ListItemEntity>>

    /** The items of the lists [ClearListDao.observeTripLists] returns, in [observeVisibleItems]'s order: the plans Now and next reads. */
    @Query(
        "SELECT list_items.* FROM list_items JOIN lists " +
            "ON lists.accountScope = list_items.accountScope AND lists.id = list_items.listId " +
            "WHERE $VISIBLE_TO_SCOPE AND $IS_LIVE_TRIP_LIST ORDER BY list_items.listId, list_items.sortOrder, list_items.createdAt",
    )
    public fun observeTripTreeItems(scope: String): Flow<List<ListItemEntity>>

    /**
     * The open items with a due date on the lists visible to [scope] that are everyday lists (neither archived nor below a
     * trip: `isEverydayList`, ServicesNotificationService.swift:139) and not templates: what due reminders are armed for.
     */
    @Query(
        "SELECT list_items.* FROM list_items JOIN lists " +
            "ON lists.accountScope = list_items.accountScope AND lists.id = list_items.listId " +
            "WHERE $VISIBLE_TO_SCOPE AND lists.isArchived = 0 AND lists.parentListId IS NULL AND lists.isTemplate = 0 " +
            "AND list_items.isChecked = 0 AND list_items.dueDate IS NOT NULL ORDER BY list_items.dueDate",
    )
    public fun observeOpenDueItems(scope: String): Flow<List<ListItemEntity>>

    /** The plans of every list in a trip's tree visible to [scope] (the root and the lists whose `rootListId` is [rootId]). */
    @Query(
        "SELECT list_items.* FROM list_items JOIN lists " +
            "ON lists.accountScope = list_items.accountScope AND lists.id = list_items.listId " +
            "WHERE (lists.id = :rootId OR lists.rootListId = :rootId) AND $VISIBLE_TO_SCOPE " +
            "ORDER BY list_items.listId, list_items.sortOrder, list_items.createdAt",
    )
    public fun observeTreeItems(
        rootId: UUID,
        scope: String,
    ): Flow<List<ListItemEntity>>

    /** Records who added an item, touching nothing else on the row. Returns the rows changed. */
    @Query("UPDATE list_items SET addedBy = :name WHERE accountScope = :accountScope AND id = :id")
    public suspend fun setAddedBy(
        accountScope: String,
        id: UUID,
        name: String,
    ): Int

    /** Gives an item a new id (Stop Sharing); its photo follows. Returns the rows changed (0 or 1). */
    @Query("UPDATE list_items SET id = :toId WHERE accountScope = :accountScope AND id = :fromId")
    public suspend fun rekey(
        accountScope: String,
        fromId: UUID,
        toId: UUID,
    ): Int

    /** The rows, on any list, that are one of [ids] or show one of them. */
    @Query("SELECT * FROM list_items WHERE id IN (:ids) OR sameItemID IN (:ids)")
    public suspend fun holding(ids: List<UUID>): List<ListItemEntity>

    /** Deletes an item and its photo. */
    @Query("DELETE FROM list_items WHERE accountScope = :accountScope AND id = :id")
    public suspend fun delete(
        accountScope: String,
        id: UUID,
    ): Int

    @Upsert
    public suspend fun upsertPhoto(photo: ListItemPhotoEntity)

    @Query("SELECT * FROM list_item_photos WHERE accountScope = :accountScope AND itemId = :itemId")
    public suspend fun photo(
        accountScope: String,
        itemId: UUID,
    ): ListItemPhotoEntity?

    /** One item's photo as it changes (Item Details), null while it has none. */
    @Query("SELECT photoData FROM list_item_photos WHERE accountScope = :accountScope AND itemId = :itemId")
    public fun observePhoto(
        accountScope: String,
        itemId: UUID,
    ): Flow<ByteArray?>

    @Query("DELETE FROM list_item_photos WHERE accountScope = :accountScope AND itemId = :itemId")
    public suspend fun deletePhoto(
        accountScope: String,
        itemId: UUID,
    ): Int

    /** The items of a list that have a photo (the row's photo badge), without loading any image. */
    @Query(
        "SELECT list_items.id FROM list_items JOIN list_item_photos " +
            "ON list_item_photos.accountScope = list_items.accountScope AND list_item_photos.itemId = list_items.id " +
            "WHERE list_items.accountScope = :accountScope AND list_items.listId = :listId",
    )
    public fun observeItemIdsWithPhotos(
        accountScope: String,
        listId: UUID,
    ): Flow<List<UUID>>
}
