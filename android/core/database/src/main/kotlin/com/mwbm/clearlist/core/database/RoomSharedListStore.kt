package com.mwbm.clearlist.core.database

import androidx.room3.withWriteTransaction
import com.mwbm.clearlist.core.data.SharedListStore
import com.mwbm.clearlist.core.data.StoredItem
import com.mwbm.clearlist.core.database.entity.ClearListEntity
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import java.util.UUID

/**
 * The sync engine's [SharedListStore] on Room. Rows are keyed by
 * `(accountScope, id)`; a call for a scope resolves a list id the way iOS
 * `fetchList` does: that account's shared copy first, then the personal list
 * (which every account sees), never another account's copy. Item calls act
 * on the items of that same copy.
 */
public class RoomSharedListStore(
    private val db: ClearlistDatabase,
    private val listRemoved: ListRemoved = { _, _ -> },
) : SharedListStore {
    private val lists = db.clearListDao()
    private val items = db.listItemDao()
    private val bills = db.billDao()

    /**
     * A list's personal bills and settlements follow it to its new id, in the same transaction: `bills.listId` has no
     * foreign key, so nothing else would, and its "Bills (n)" would lose them to Receipts ▸ Bills (seams review S5; iOS
     * re-points `Bill.listID` in `TripTreeEdits.reidentify` and `TripTreeSync.detach`).
     */
    private suspend fun rekeyBills(
        old: UUID,
        new: UUID,
    ) {
        if (old == new) return
        bills.rekeyBills(old, new)
        bills.rekeySettlements(old, new)
    }

    /** The row [scope] means by [listId], or null when it can see none (iOS `fetchList`, `isVisible(in:)`). */
    private suspend fun row(
        listId: UUID,
        scope: String,
    ): ClearListEntity? {
        val shared = if (scope != PERSONAL_SCOPE && scope != ClearList.GUEST_SCOPE) lists.list(scope, listId) else null
        return shared?.takeIf { it.isSharedRemotely } ?: lists.list(PERSONAL_SCOPE, listId)?.takeIf { !it.isSharedRemotely }
    }

    /** The key scope of the item [scope] means by [itemId]: in that account's shared copies first, then in a personal list. */
    private suspend fun itemScope(
        itemId: UUID,
        scope: String,
    ): String? {
        val shared = if (scope != PERSONAL_SCOPE && scope != ClearList.GUEST_SCOPE) items.item(scope, itemId) else null
        if (shared != null && row(shared.listId, scope)?.accountScope == scope) return scope
        val personal = items.item(PERSONAL_SCOPE, itemId) ?: return null
        return PERSONAL_SCOPE.takeIf { row(personal.listId, PERSONAL_SCOPE) != null }
    }

    override suspend fun list(
        listId: UUID,
        scope: String,
    ): ClearList? = row(listId, scope)?.toDomain()

    override suspend fun allLists(): List<ClearList> = lists.allLists().map { it.toDomain() }

    override suspend fun sharedLists(scope: String): List<ClearList> = lists.sharedLists(scope).map { it.toDomain() }

    override suspend fun items(
        listId: UUID,
        scope: String,
    ): List<ListItem> {
        val list = row(listId, scope) ?: return emptyList()
        return items.items(list.accountScope, listId).map { it.toDomain() }
    }

    override suspend fun item(
        itemId: UUID,
        scope: String,
    ): StoredItem? {
        if (scope == PERSONAL_SCOPE || scope == ClearList.GUEST_SCOPE) return null
        val stored = items.item(scope, itemId) ?: return null
        // Only an item of one of this account's shared copies (iOS `fetchItem`).
        if (lists.list(scope, stored.listId)?.isSharedRemotely != true) return null
        return StoredItem(stored.toDomain(), stored.listId)
    }

    override suspend fun saveItem(
        listId: UUID,
        item: ListItem,
        scope: String,
    ) {
        // A list deleted meanwhile took its items with it: there's nothing to save onto.
        val list = row(listId, scope) ?: return
        items.upsert(item.toEntity(listId, list.accountScope))
    }

    override suspend fun saveList(list: ClearList) {
        val entity = list.toEntity()
        db.withWriteTransaction {
            if (entity.accountScope != PERSONAL_SCOPE && lists.list(entity.accountScope, entity.id) == null) {
                // A personal list shared (or joined onto) in place: it becomes the account's copy, items, photos and recipes too.
                lists.moveToScope(entity.id, PERSONAL_SCOPE, entity.accountScope)
            }
            lists.upsert(entity)
        }
    }

    override suspend fun updateList(
        listId: UUID,
        scope: String,
        change: (ClearList) -> ClearList,
    ): ClearList? =
        db.withWriteTransaction {
            val current = row(listId, scope)?.toDomain() ?: return@withWriteTransaction null
            val changed = change(current)
            require(changed.key == current.key) { "An update keeps the copy it changes" }
            if (changed != current) lists.upsert(changed.toEntity())
            changed
        }

    override suspend fun updateItem(
        listId: UUID,
        itemId: UUID,
        scope: String,
        change: (ListItem) -> ListItem,
    ): ListItem? =
        db.withWriteTransaction {
            val list = row(listId, scope) ?: return@withWriteTransaction null
            val current =
                items.item(list.accountScope, itemId)?.takeIf { it.listId == listId }?.toDomain() ?: return@withWriteTransaction null
            val changed = change(current)
            require(changed.id == current.id) { "An update keeps the item it changes" }
            if (changed != current) items.upsert(changed.toEntity(listId, list.accountScope))
            changed
        }

    override suspend fun deleteItem(
        itemId: UUID,
        scope: String,
    ) {
        val key = itemScope(itemId, scope) ?: return
        items.delete(key, itemId)
    }

    override suspend fun deleteList(
        listId: UUID,
        scope: String,
    ) {
        val list = row(listId, scope) ?: return
        db.deleteList(list.accountScope, listId, listRemoved)
    }

    override suspend fun rekeyList(
        listId: UUID,
        scope: String,
        detached: ClearList,
    ) {
        val target = detached.toEntity()
        db.withWriteTransaction {
            val list = row(listId, scope) ?: return@withWriteTransaction
            // Keys change in place (iOS assigns new ids to the same models), so nothing is deleted and the
            // cascades carry every photo with its item, and the recipes and items with the list.
            for (item in items.items(list.accountScope, listId)) items.rekey(list.accountScope, item.id, UUID.randomUUID())
            lists.rekey(list.accountScope, listId, target.accountScope, target.id)
            lists.upsert(target)
            rekeyBills(listId, target.id)
        }
    }

    override suspend fun listsInTree(
        rootId: UUID,
        scope: String,
    ): List<ClearList> = lists.listsInTree(rootId, scope).map { it.toDomain() }

    override suspend fun saveLists(lists: List<ClearList>) {
        val dao = this.lists
        db.withWriteTransaction {
            for (entity in lists.map { it.toEntity() }) {
                // As [saveList]: a personal list shared in place becomes the account's copy, items, photos and recipes too.
                if (entity.accountScope != PERSONAL_SCOPE && dao.list(entity.accountScope, entity.id) == null) {
                    dao.moveToScope(entity.id, PERSONAL_SCOPE, entity.accountScope)
                }
                dao.upsert(entity)
            }
        }
    }

    override suspend fun saveTree(
        lists: List<ClearList>,
        items: Map<UUID, List<ListItem>>,
        scope: String,
    ) {
        db.withWriteTransaction {
            saveLists(lists)
            for ((listId, changed) in items) {
                val list = checkNotNull(row(listId, scope)) { "The list has gone" }
                this@RoomSharedListStore.items.upsertAll(changed.map { it.toEntity(listId, list.accountScope) })
            }
        }
    }

    override suspend fun deleteSubtree(
        listIds: List<UUID>,
        scope: String,
    ) {
        db.withWriteTransaction {
            for (id in listIds) row(id, scope)?.let { lists.delete(it.accountScope, id) }
        }
    }

    override suspend fun rekeyTree(
        scope: String,
        lists: List<Pair<UUID, ClearList>>,
        itemIds: Map<UUID, UUID>,
    ) {
        db.withWriteTransaction {
            for ((old, detached) in lists) {
                val target = detached.toEntity()
                val list = row(old, scope) ?: continue
                // Keys change in place, as [rekeyList]'s: the cascades carry every photo with its item, and the recipes and
                // items with the list.
                for (item in items.items(list.accountScope, old)) {
                    items.rekey(list.accountScope, item.id, itemIds[item.id] ?: UUID.randomUUID())
                }
                this@RoomSharedListStore.lists.rekey(list.accountScope, old, target.accountScope, target.id)
                this@RoomSharedListStore.lists.upsert(target)
                rekeyBills(old, target.id)
            }
        }
    }

    override suspend fun setAddedBy(
        itemId: UUID,
        name: String,
        scope: String,
    ) {
        val key = itemScope(itemId, scope) ?: return
        items.setAddedBy(key, itemId, name)
    }
}
