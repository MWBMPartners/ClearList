package com.mwbm.clearlist.core.database

import androidx.room3.withWriteTransaction
import com.mwbm.clearlist.core.data.CustomEmojiStore
import com.mwbm.clearlist.core.data.ListRows
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.MealRows
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.TripTreeRows
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import com.mwbm.clearlist.core.database.entity.ListItemEntity
import com.mwbm.clearlist.core.database.entity.ListItemPhotoEntity
import com.mwbm.clearlist.core.database.entity.storageScope
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.EmojiMemory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.Recipe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * The screens' [ListStore] on Room. A [ListKey] is a row key: the list's id and its account scope, or
 * [PERSONAL_SCOPE] for a personal list. Reads that a screen shows are `Flow`s over the DAOs' queries; every edit is
 * one write transaction, so a pull applied meanwhile waits for it rather than being overwritten.
 */
public class RoomListStore(
    private val db: ClearlistDatabase,
    private val listRemoved: ListRemoved = { _, _ -> },
    /** Where whole-account reads are made into domain objects: the app passes a background dispatcher. */
    private val compute: CoroutineContext = EmptyCoroutineContext,
) : ListStore {
    private val listDao = db.clearListDao()
    private val itemDao = db.listItemDao()
    private val householdDao = db.householdMemberDao()
    private val recipeDao = db.recipeDao()

    private val ListKey.storage: String get() = accountScope ?: PERSONAL_SCOPE

    override fun activeLists(scope: String): Flow<List<ClearList>> =
        listDao.observeHomeLists(scope).map { rows -> rows.map { it.toDomain() } }

    override fun templates(scope: String): Flow<List<ClearList>> =
        listDao.observeTemplates(scope).map { rows -> rows.map { it.toDomain() } }

    override fun archivedLists(scope: String): Flow<List<ClearList>> =
        listDao.observeArchivedLists(scope).map { rows -> rows.map { it.toDomain() } }

    /** The list a stored item is on, as the domain keys it (no scope for a personal list). */
    private val ListItemEntity.listKey: ListKey get() = ListKey(listId, accountScope.takeUnless { it == PERSONAL_SCOPE })

    override fun visibleItems(scope: String): Flow<Map<ListKey, List<ListItem>>> = itemDao.observeVisibleItems(scope).byList()

    override fun linkedItems(scope: String): Flow<Map<ListKey, List<ListItem>>> = itemDao.observeLinkedItems(scope).byList()

    private fun Flow<List<ListItemEntity>>.byList(): Flow<Map<ListKey, List<ListItem>>> =
        map { rows -> rows.groupBy({ it.listKey }, { it.toDomain() }) }.flowOn(compute)

    override fun recipes(scope: String): Flow<List<Recipe>> = recipeDao.observeAll(scope).map { rows -> rows.map { it.toDomain() } }

    override fun recipeListIds(scope: String): Flow<Map<UUID, UUID>> =
        recipeDao.observeAll(scope).map { rows -> rows.mapNotNull { row -> row.listId?.let { row.id to it } }.toMap() }

    override fun observeTree(
        rootId: UUID,
        scope: String,
    ): Flow<List<ClearList>> = listDao.observeListsInTree(rootId, scope).map { rows -> rows.map { it.toDomain() } }

    override fun observeTreeItems(
        rootId: UUID,
        scope: String,
    ): Flow<Map<UUID, List<ListItem>>> =
        itemDao.observeTreeItems(rootId, scope).map { rows -> rows.groupBy({ it.listId }, { it.toDomain() }) }

    override fun tripTrees(scope: String): Flow<List<TripTreeRows>> =
        combine(listDao.observeTripLists(scope), itemDao.observeTripTreeItems(scope)) { rows, itemRows ->
            val lists = rows.map { it.toDomain() }
            // The trips' plans only: the query joins them, so a write elsewhere converts nothing.
            val items = itemRows.groupBy({ it.listId }, { it.toDomain() })
            lists.filter { it.rootListId == null }.map { root ->
                val own = lists.filter { it.id == root.id || it.rootListId == root.id }
                TripTreeRows(own, own.associate { it.id to items[it.id].orEmpty() })
            }
        }

    override fun mealRows(scope: String): Flow<MealRows> =
        combine(listDao.observeHomeLists(scope), itemDao.observeMealItems(scope)) { rows, itemRows ->
            MealRows(rows.map { it.toDomain() }, itemRows.groupBy({ it.listId }, { it.toDomain() }))
        }

    override fun dueItems(scope: String): Flow<List<Pair<ListItem, ClearList>>> =
        combine(listDao.observeHomeLists(scope), itemDao.observeOpenDueItems(scope)) { lists, rows ->
            val byKey = lists.associate { row -> row.toDomain().let { it.key to it } }
            rows.mapNotNull { row ->
                val list = byKey[row.listKey] ?: return@mapNotNull null
                row.toDomain() to list
            }
        }

    override fun scheduledLists(scope: String): Flow<List<Pair<ClearList, List<ListItem>>>> =
        combine(listDao.observeScheduledLists(scope), itemDao.observeScheduledListItems(scope)) { rows, itemRows ->
            val lists = rows.map { it.toDomain() }
            // The scheduled lists' items only: the query joins them, so a write elsewhere converts nothing.
            val items = itemRows.groupBy({ it.listKey }, { it.toDomain() })
            lists.map { list -> list to items[list.key].orEmpty() }
        }

    override fun datedItems(scope: String): Flow<List<Pair<ListItem, ClearList>>> =
        combine(listDao.observeHomeTreeLists(scope), itemDao.observeDatedItems(scope)) { rows, itemRows ->
            val lists = rows.map { it.toDomain() }.associateBy { it.key }
            itemRows.mapNotNull { row -> lists[row.listKey]?.let { row.toDomain() to it } }
        }.flowOn(compute)

    override fun householdMeName(): Flow<String?> = householdDao.observeCurrentUsers().map { it.firstOrNull()?.name }

    override fun householdMembers(): Flow<List<HouseholdMember>> = householdDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override suspend fun saveHouseholdMember(member: HouseholdMember): Unit = householdDao.upsert(member.toEntity())

    override fun observeList(
        id: UUID,
        scope: String,
    ): Flow<ClearList?> = listDao.observeVisibleList(id, scope).map { it?.toDomain() }

    override fun observeItems(key: ListKey): Flow<List<ListItem>> =
        itemDao.observeItems(key.storage, key.id).map { rows -> rows.map { it.toDomain() } }

    override fun observeItemIdsWithPhotos(key: ListKey): Flow<Set<UUID>> =
        itemDao.observeItemIdsWithPhotos(key.storage, key.id).map {
            it.toSet()
        }

    // Room reruns the query after any photo changes, so the same image would come again as a new array.
    override fun observePhoto(
        key: ListKey,
        itemId: UUID,
    ): Flow<ByteArray?> = itemDao.observePhoto(key.storage, itemId).distinctUntilChanged { old, new -> old contentEquals new }

    override suspend fun list(key: ListKey): ClearList? = listDao.list(key.storage, key.id)?.toDomain()

    override suspend fun copies(id: UUID): List<ClearList> = listDao.copies(id).map { it.toDomain() }

    override suspend fun items(key: ListKey): List<ListItem> = itemDao.items(key.storage, key.id).map { it.toDomain() }

    override suspend fun <T> transaction(block: suspend () -> T): T = db.withWriteTransaction { block() }

    override suspend fun insertList(
        list: ClearList,
        items: List<ListItem>,
    ) {
        db.withWriteTransaction {
            listDao.upsert(list.toEntity())
            itemDao.upsertAll(items.map { it.toEntity(list.id, list.storageScope) })
        }
    }

    override suspend fun adoptUnassignedPersonalLists(scope: String): Int = listDao.adoptUnassignedPersonalLists(scope)

    override suspend fun <T> edit(
        key: ListKey,
        change: suspend ListRows.(list: ClearList) -> T,
    ): T? =
        db.withWriteTransaction {
            val list = listDao.list(key.storage, key.id)?.toDomain() ?: return@withWriteTransaction null
            Rows(key).change(list)
        }

    /** One copy's rows: items are read and written only within that copy. */
    private inner class Rows(
        private val key: ListKey,
    ) : ListRows {
        private val scope = key.storage

        override suspend fun items(): List<ListItem> = itemDao.items(scope, key.id).map { it.toDomain() }

        override suspend fun item(id: UUID): ListItem? = itemDao.item(scope, id)?.takeIf { it.listId == key.id }?.toDomain()

        override suspend fun saveList(list: ClearList) {
            require(list.key == key) { "An edit saves only the list it is editing" }
            listDao.upsert(list.toEntity())
        }

        override suspend fun saveItem(item: ListItem) {
            itemDao.upsert(item.toEntity(key.id, scope))
        }

        override suspend fun deleteItem(id: UUID) {
            if (itemDao.item(scope, id)?.listId == key.id) itemDao.delete(scope, id)
        }

        override suspend fun savePhoto(
            itemId: UUID,
            photo: ByteArray,
        ) {
            if (itemDao.item(scope, itemId)?.listId == key.id) itemDao.upsertPhoto(ListItemPhotoEntity(scope, itemId, photo))
        }

        override suspend fun deletePhoto(itemId: UUID) {
            if (itemDao.item(scope, itemId)?.listId == key.id) itemDao.deletePhoto(scope, itemId)
        }

        override suspend fun saveRecipe(recipe: Recipe) {
            recipeDao.upsert(recipe.toEntity(scope, key.id))
        }

        override suspend fun deleteList() {
            db.deleteList(scope, key.id, listRemoved)
        }
    }
}

/** The person's emoji per item name, read from the stored mappings (iOS `RememberedEmoji.reload`). */
public class RoomRememberedEmoji(
    private val db: ClearlistDatabase,
) : RememberedEmoji {
    override suspend fun remembered(): Map<String, String> = EmojiMemory.remembered(db.customEmojiMappingDao().all().map { it.toDomain() })

    override fun observe(): Flow<Map<String, String>> =
        db
            .customEmojiMappingDao()
            .observeAll()
            .map { rows -> EmojiMemory.remembered(rows.map { it.toDomain() }) }
            .distinctUntilChanged()
}

/** Choosing an item's emoji on Room (iOS `CustomEmojiService.saveMapping` / `removeMapping`), one write transaction each. */
public class RoomCustomEmojiStore(
    private val db: ClearlistDatabase,
    private val clock: () -> Instant = Instant::now,
) : CustomEmojiStore {
    private val dao = db.customEmojiMappingDao()

    override suspend fun save(
        itemName: String,
        emoji: String,
    ) {
        val key = EmojiMemory.key(itemName)
        if (key.isEmpty()) return
        db.withWriteTransaction {
            val saved = EmojiMemory.saving(dao.all().map { it.toDomain() }, itemName, emoji, clock())
            saved.firstOrNull { it.itemName == key }?.let { dao.upsert(it.toEntity()) }
        }
    }

    override suspend fun remove(itemName: String) {
        val key = EmojiMemory.key(itemName)
        if (key.isNotEmpty()) dao.deleteForItemName(key)
    }
}
