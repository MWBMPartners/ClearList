package com.mwbm.clearlist.core.database

import androidx.room3.withWriteTransaction
import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.PendingItemDelete
import com.mwbm.clearlist.core.data.SharedListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.database.entity.ClearListEntity.Companion.PERSONAL_SCOPE
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.featureslogic.ListCompletion
import com.mwbm.clearlist.core.featureslogic.PermanentListCycle
import com.mwbm.clearlist.core.featureslogic.ReceiptMaintenance
import com.mwbm.clearlist.core.featureslogic.StarterGroceryList
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.sync.PreferenceStore
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * The start-up pipeline's local steps over Room (iOS ContentView `seedOrSettleStarterList`, `CompanionInboxApplier.deleteOrphanedItem`,
 * `ReceiptMaintenance.runAtLaunch`, `archiveEndedPermanentTrips` and `updateListCompletionDates`). Each is safe to
 * run again: a second run finds nothing left to do.
 */
public class RoomStartupMaintenance(
    private val db: ClearlistDatabase,
    private val store: SharedListStore,
    private val settings: AppSettings,
    private val prefs: PreferenceStore,
    private val engine: SharedListSyncEngine,
    private val auth: AuthClient,
    private val pendingItemDelete: PendingItemDelete,
    private val clock: () -> Instant = Instant::now,
    /** The archive's date is written in the person's calendar and language. */
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val locale: () -> Locale = Locale::getDefault,
) {
    private val lists = db.clearListDao()
    private val items = db.listItemDao()

    /** iOS `AccountDataMigration.bindNewPersonalList`: a new personal list is backed up by the signed-in account. */
    private fun backupScope(): String = if (auth.isAuthenticated) auth.accountScope else ClearList.UNASSIGNED_SCOPE

    /**
     * Seeds the starter Groceries into an empty store, decided once per install through
     * [AppSetting.NATIVE_GROCERY_LIST_ID] (its id, or "none"), then removes it if it turns out to duplicate an older
     * grocery list (ContentView.swift:271-283). True once nothing more needs deciding.
     */
    public suspend fun seedOrSettleStarterList(): Boolean {
        if (settings[AppSetting.NATIVE_GROCERY_LIST_ID].isEmpty()) {
            val starter =
                db.withWriteTransaction {
                    StarterGroceryList.seed(lists.count(), backupScope(), clock())?.also { lists.upsert(it.toEntity()) }
                }
            // iOS keeps `uuidString`, upper case.
            settings.set(AppSetting.NATIVE_GROCERY_LIST_ID, starter?.id?.toString()?.uppercase() ?: StarterGroceryList.NOT_SEEDED)
        }
        val id = Ids.parse(settings[AppSetting.NATIVE_GROCERY_LIST_ID]) ?: return true
        val all = lists.allLists().map { it.toDomain() }
        return when (StarterGroceryList.settle(id, all, items.items(PERSONAL_SCOPE, id).size)) {
            StarterGroceryList.Settlement.SETTLED -> true
            StarterGroceryList.Settlement.UNDECIDED -> false
            StarterGroceryList.Settlement.DELETE_STARTER -> {
                lists.delete(PERSONAL_SCOPE, id)
                true
            }
        }
    }

    /**
     * Finishes an item deletion the app died during, after its Undo window had begun (ServicesCompanionInbox.swift `deleteOrphanedItem`).
     * Android keeps the item on its list during the window (iOS detaches it), so the recorded item itself is
     * deleted; a shared one sends its deletion first, as the window's end would have.
     */
    public suspend fun finishInterruptedItemDelete() {
        val id = pendingItemDelete.takeInterrupted() ?: return
        val scope = auth.accountScope
        val shared = store.item(id, scope)
        if (shared == null) {
            items.delete(PERSONAL_SCOPE, id)
            return
        }
        engine.localEdit {
            val list = store.list(shared.listId, scope) ?: return@localEdit
            engine.itemWillBeDeleted(shared.item, list)
            store.deleteItem(id, scope)
        }
    }

    /**
     * Rebuilds every stored product key once per [ReceiptMaintenance.PRODUCT_KEYS_VERSION] (iOS
     * `ReceiptMaintenance.rebuildProductKeysIfNeeded`): receipt lines, tracked basket items and nutrition rows.
     * Only changed keys are written. iOS also clears receipt photos older builds kept; Android never stored any.
     */
    public suspend fun rebuildProductKeysIfNeeded() {
        val stored = prefs.getString(ReceiptMaintenance.PRODUCT_KEYS_VERSION_KEY)?.toIntOrNull() ?: 0
        if (!ReceiptMaintenance.needsKeyRebuild(stored)) return
        val receipts = db.receiptDao()
        val baskets = db.trackedBasketDao()
        val nutrition = db.nutritionCacheDao()
        db.withWriteTransaction {
            receipts.upsertItems(
                receipts.allItems().mapNotNull { row ->
                    ReceiptMaintenance.rebuiltKey(row.normalizedName, row.name)?.let { row.copy(normalizedName = it) }
                },
            )
            baskets.upsertItems(
                baskets.allItems().mapNotNull { row ->
                    ReceiptMaintenance.rebuiltKey(row.normalizedItemName, row.displayName)?.let { row.copy(normalizedItemName = it) }
                },
            )
            for (row in nutrition.allRows()) {
                val key = ReceiptMaintenance.rebuiltKey(row.normalizedItemName, row.normalizedItemName) ?: continue
                nutrition.upsert(row.copy(normalizedItemName = key))
            }
        }
        prefs.putString(ReceiptMaintenance.PRODUCT_KEYS_VERSION_KEY, ReceiptMaintenance.PRODUCT_KEYS_VERSION.toString())
    }

    /**
     * Archives and clears permanent lists shopped without pressing Finish, once the trip is over
     * ([PermanentListCycle.archiveEndedTrip]; ContentView.swift:302-311). Personal lists only: clearing a shared
     * list would clear it for everyone. Each list is read and written in one transaction, so a list is never
     * archived twice.
     */
    public suspend fun archiveEndedPermanentTrips() {
        val now = clock()
        val candidates =
            lists.allLists().filter {
                it.accountScope == PERSONAL_SCOPE && it.isPermanent && !it.isArchived && !it.isTemplate && !it.isSharedRemotely
            }
        for (candidate in candidates) {
            db.withWriteTransaction {
                val list = lists.list(PERSONAL_SCOPE, candidate.id)?.toDomain() ?: return@withWriteTransaction
                val listItems = items.items(PERSONAL_SCOPE, list.id).map { it.toDomain() }
                val trip =
                    PermanentListCycle.archiveEndedTrip(list, listItems, now, backupScope(), zone(), locale())
                        ?: return@withWriteTransaction
                lists.upsert(trip.archive.toEntity())
                items.upsertAll(trip.archivedItems.map { it.toEntity(trip.archive.id, PERSONAL_SCOPE) })
                for (id in trip.clearedItemIds) items.delete(PERSONAL_SCOPE, id)
                lists.upsert(trip.updatedList.toEntity())
            }
        }
    }

    /**
     * Sets the completion date on lists that just had every item ticked and clears it where one isn't
     * ([ListCompletion]; ContentView.swift:445-469). Only the date is written, so nothing else on the row changes.
     */
    public suspend fun updateListCompletionDates() {
        val scope = auth.accountScope
        val now = clock()
        for (entity in lists.allLists()) {
            val list = entity.toDomain()
            if (!ListCompletion.isTracked(list, scope)) continue
            val completedAt = ListCompletion.completedAt(list, items.items(entity.accountScope, list.id).map { it.toDomain() }, now)
            if (completedAt != list.completedAt) lists.setCompletedAt(entity.accountScope, list.id, completedAt)
        }
    }
}
