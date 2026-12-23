package com.mwbm.clearlist.core.database.dao

import androidx.room3.Dao
import androidx.room3.Query
import androidx.room3.Upsert
import com.mwbm.clearlist.core.database.entity.ClearListEntity
import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.flow.Flow
import java.time.Instant
import java.util.UUID

/**
 * Lists visible to [scope] (iOS `ClearList.isVisible(in:)`): every personal
 * list, plus the shared copies of a signed-in account. Expects `:scope`.
 */
internal const val VISIBLE_TO_SCOPE: String = "(lists.isSharedRemotely = 0 OR (:scope != 'guest' AND lists.accountScope = :scope))"

/** Home's lists and everything below them (its trips' stops and its projects' lists). Expects `:scope`. */
internal const val IS_HOME_TREE_LIST: String =
    "((lists.isArchived = 0 AND lists.parentListId IS NULL AND lists.isTemplate = 0) " +
        "OR lists.rootListId IN (SELECT roots.id FROM lists AS roots WHERE roots.isArchived = 0 " +
        "AND roots.parentListId IS NULL AND roots.isTemplate = 0 " +
        "AND (roots.isSharedRemotely = 0 OR (:scope != 'guest' AND roots.accountScope = :scope))))"

/** The lists [ClearListDao.observeScheduledLists] returns (qualified, so [ListItemDao.observeScheduledListItems] joins on the same rule). */
internal const val IS_SCHEDULED_LIST: String =
    "lists.isArchived = 0 AND lists.parentListId IS NULL AND (lists.recurrenceFrequency != 0 OR lists.reminderEnabled = 1)"

/** The lists [ClearListDao.observeTripLists] returns: live trip roots and the lists below them. Expects `:scope`. */
internal const val IS_LIVE_TRIP_LIST: String =
    "((lists.layout = 'itinerary' AND lists.parentListId IS NULL AND lists.isArchived = 0 AND lists.isTemplate = 0) " +
        "OR lists.rootListId IN (SELECT roots.id FROM lists AS roots WHERE roots.layout = 'itinerary' " +
        "AND roots.parentListId IS NULL AND roots.isArchived = 0 AND roots.isTemplate = 0 " +
        "AND (roots.isSharedRemotely = 0 OR (:scope != 'guest' AND roots.accountScope = :scope))))"

/** Lists, keyed by `(accountScope, id)`. Saving an existing list updates it in place, so its items stay. */
@Dao
public interface ClearListDao {
    @Upsert
    public suspend fun upsert(list: ClearListEntity)

    @Upsert
    public suspend fun upsertAll(lists: List<ClearListEntity>)

    @Query("SELECT * FROM lists WHERE accountScope = :accountScope AND id = :id")
    public suspend fun list(
        accountScope: String,
        id: UUID,
    ): ClearListEntity?

    @Query("SELECT * FROM lists WHERE accountScope = :accountScope AND id = :id")
    public fun observeList(
        accountScope: String,
        id: UUID,
    ): Flow<ClearListEntity?>

    /**
     * The copy of [id] that [scope] sees (iOS `isVisible(in:)`): the account's shared copy before a personal list of
     * the same id, should both ever exist. Follows the list when it is shared in place (its key's scope changes).
     */
    @Query("SELECT * FROM lists WHERE id = :id AND $VISIBLE_TO_SCOPE ORDER BY isSharedRemotely DESC LIMIT 1")
    public fun observeVisibleList(
        id: UUID,
        scope: String,
    ): Flow<ClearListEntity?>

    /** Every copy of [id] on the device: a personal list and any account's shared copy. */
    @Query("SELECT * FROM lists WHERE id = :id")
    public suspend fun copies(id: UUID): List<ClearListEntity>

    /** Every list on the device, personal and shared (the personal backup picks its own). */
    @Query("SELECT * FROM lists")
    public suspend fun allLists(): List<ClearListEntity>

    /** How many lists the device holds of any kind (the starter Groceries goes only into an empty store). */
    @Query("SELECT COUNT(*) FROM lists")
    public suspend fun count(): Int

    /** Sets only a list's completion date, so an edit saved meanwhile is kept (launch's completion pass). */
    @Query("UPDATE lists SET completedAt = :completedAt WHERE accountScope = :accountScope AND id = :id")
    public suspend fun setCompletedAt(
        accountScope: String,
        id: UUID,
        completedAt: Instant?,
    ): Int

    /**
     * Home (iOS `HomeView`), and the widgets, watch, App Actions and AI export through it (iOS `ContentView.activeLists`):
     * everyday lists (`isEverydayList`: neither archived nor below a trip; ViewsHomeView.swift:18-26, ContentView.swift `activeLists`)
     * that aren't templates, pinned first, then most recently updated.
     */
    @Query(
        "SELECT * FROM lists WHERE $VISIBLE_TO_SCOPE AND isArchived = 0 AND parentListId IS NULL AND isTemplate = 0 " +
            "ORDER BY isPinned DESC, updatedAt DESC",
    )
    public fun observeHomeLists(scope: String): Flow<List<ClearListEntity>>

    /**
     * The everyday lists [scope] sees that recur or remind (not archived, not below a trip: iOS `NotificationService.reconcile`'s
     * fetch, ServicesNotificationService.swift:205, with the one-time reminders iOS's notification centre keeps for it):
     * what their own notices are armed for.
     */
    @Query(
        "SELECT * FROM lists WHERE $VISIBLE_TO_SCOPE AND $IS_SCHEDULED_LIST",
    )
    public fun observeScheduledLists(scope: String): Flow<List<ClearListEntity>>

    /** The lists [ListItemDao.observeDatedItems] reads its items from. */
    @Query("SELECT * FROM lists WHERE $VISIBLE_TO_SCOPE AND $IS_HOME_TREE_LIST")
    public fun observeHomeTreeLists(scope: String): Flow<List<ClearListEntity>>

    /** Home's templates (iOS `HomeView.templateFilter`, ViewsHomeView.swift:24-26), by name. */
    @Query(
        "SELECT * FROM lists WHERE $VISIBLE_TO_SCOPE AND isArchived = 0 AND parentListId IS NULL AND isTemplate = 1 " +
            "ORDER BY name COLLATE NOCASE",
    )
    public fun observeTemplates(scope: String): Flow<List<ClearListEntity>>

    /** The archive (iOS `ArchivedListsView`), most recently updated first. */
    @Query("SELECT * FROM lists WHERE $VISIBLE_TO_SCOPE AND isArchived = 1 ORDER BY updatedAt DESC")
    public fun observeArchivedLists(scope: String): Flow<List<ClearListEntity>>

    /** The lists visible to [scope] that are [rootId] or sit in its tree (M5 design §8; the root and stop indices). */
    @Query("SELECT * FROM lists WHERE (id = :rootId OR rootListId = :rootId) AND $VISIBLE_TO_SCOPE")
    public suspend fun listsInTree(
        rootId: UUID,
        scope: String,
    ): List<ClearListEntity>

    /** [listsInTree], followed as it changes: what a trip's screens draw. */
    @Query("SELECT * FROM lists WHERE (id = :rootId OR rootListId = :rootId) AND $VISIBLE_TO_SCOPE")
    public fun observeListsInTree(
        rootId: UUID,
        scope: String,
    ): Flow<List<ClearListEntity>>

    /**
     * What Now and next reads (M9a §2.2): the live trips [scope] sees (roots with `layout = 'itinerary'`, not archived, not templates)
     * and every list whose `rootListId` is one of them (a stop is archived by convention, so it isn't filtered by that).
     */
    @Query(
        "SELECT * FROM lists WHERE $VISIBLE_TO_SCOPE AND $IS_LIVE_TRIP_LIST",
    )
    public fun observeTripLists(scope: String): Flow<List<ClearListEntity>>

    /** [scope]'s shared copies; none for a guest. */
    @Query("SELECT * FROM lists WHERE isSharedRemotely = 1 AND accountScope = :scope AND :scope != 'guest'")
    public suspend fun sharedLists(scope: String): List<ClearListEntity>

    /**
     * Moves a list to another key scope (sharing a personal list in place);
     * its items, photos and recipes follow. Returns the rows moved (0 or 1).
     */
    @Query("UPDATE lists SET accountScope = :toScope WHERE accountScope = :fromScope AND id = :id")
    public suspend fun moveToScope(
        id: UUID,
        fromScope: String,
        toScope: String,
    ): Int

    /**
     * Gives a list a new key (Stop Sharing's personal copy); its items, photos
     * and recipes follow. Returns the rows changed (0 or 1).
     */
    @Query("UPDATE lists SET accountScope = :toScope, id = :toId WHERE accountScope = :fromScope AND id = :fromId")
    public suspend fun rekey(
        fromScope: String,
        fromId: UUID,
        toScope: String,
        toId: UUID,
    ): Int

    /** Deletes a list with its items, photos and recipes. */
    @Query("DELETE FROM lists WHERE accountScope = :accountScope AND id = :id")
    public suspend fun delete(
        accountScope: String,
        id: UUID,
    ): Int

    /**
     * Settings ▸ Back Up Unassigned Personal Lists (iOS `AccountDataMigration.adoptUnassignedPersonalLists`,
     * ServicesAccountLifecycle.swift:104-111): every personal list no account backs up yet ("unassigned", or none)
     * becomes [scope]'s, templates and archived lists too. Returns how many.
     */
    @Query(
        "UPDATE lists SET backupAccountScope = :scope WHERE accountScope = '${ClearListEntity.PERSONAL_SCOPE}' AND " +
            "isSharedRemotely = 0 AND (backupAccountScope IS NULL OR backupAccountScope = '${ClearList.UNASSIGNED_SCOPE}')",
    )
    public suspend fun adoptUnassignedPersonalLists(scope: String): Int

    /** Deletes every shared copy of [scope] with their items (iOS `removeDeletedAccountData`); personal lists stay. */
    @Query("DELETE FROM lists WHERE isSharedRemotely = 1 AND accountScope = :scope")
    public suspend fun deleteSharedLists(scope: String): Int
}
