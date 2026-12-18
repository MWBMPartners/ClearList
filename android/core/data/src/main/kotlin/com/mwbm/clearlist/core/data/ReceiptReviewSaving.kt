package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptCheckOff
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Where receipts are kept on this device, whoever is signed in (iOS's `Receipt` and `ReceiptItem` models; Room
 * implements it in `:core:database`): what the review screen's Save Receipt stores, and the calorie estimate that
 * follows it.
 */
public interface ReceiptStore {
    /** Stores [receipt] with exactly its lines. */
    public suspend fun save(receipt: Receipt)

    /** Whether the receipt [id] is still stored (iOS `ListViewSafety.isAvailable(receipt)`). */
    public suspend fun contains(id: UUID): Boolean

    /** The receipt [id] with its lines, null once it has gone (the Smart Inbox's applier reads what it wrote; A-03). */
    public suspend fun receipt(id: UUID): Receipt?

    /** Every receipt with its lines (the Smart Inbox's proactive checks read them; they never leave the device). */
    public suspend fun all(): List<Receipt>

    /** Removes the receipt [id] and its lines (the Smart Inbox's undo). */
    public suspend fun delete(id: UUID)

    /**
     * Records the receipt [id]'s estimated calories, with nutrition data available (iOS `estimatedTotalCalories`,
     * `nutritionDataAvailable`). Nothing, and false, once the receipt has gone.
     */
    public suspend fun setNutrition(
        id: UUID,
        estimatedTotalCalories: Double,
    ): Boolean
}

/**
 * Save Receipt (iOS `ReceiptReviewView.saveReceipt`, ViewsReceiptReviewView.swift:619-667): the receipt is stored
 * first, then its calories are estimated from its purchase lines' nutrition, cached or from Open Food Facts (iOS
 * `NutritionService.fetchNutritionForReceipt`, ServicesNutritionService.swift:209-227: 200 g a unit bought). The
 * lookups run in [scope], the app's, so they outlive the review screen as iOS's unstructured `Task` does. A receipt
 * deleted meanwhile is left alone, and one with no figures gets none.
 */
public class ReceiptSaver(
    private val store: ReceiptStore,
    private val nutrition: NutritionRepository,
    private val scope: CoroutineScope,
) {
    /** Stores [receipt] and starts its calorie estimate (returned, for tests to wait on). */
    public suspend fun save(receipt: Receipt): Job {
        store.save(receipt)
        return scope.launch { estimateNutrition(receipt) }
    }

    private suspend fun estimateNutrition(receipt: Receipt) {
        if (!store.contains(receipt.id)) return
        val lines = receipt.items.filter { it.isPurchaseLine }.map { it.normalizedName to it.safeQuantity }
        val calories = nutrition.receiptCalories(lines) ?: return
        store.setNutrition(receipt.id, calories)
    }
}

/**
 * Checking a list's items off from a saved receipt (iOS `ReceiptReviewView.checkOffList` and `checkOffGroceryItems`,
 * ViewsReceiptReviewView.swift): the list the scan was started from (followed through Stop Sharing), else the
 * oldest permanent grocery list, and never one this account can't edit ([ReceiptCheckOff.targetList]); its unticked
 * items whose product key a receipt line has. Each is ticked as a tap in the list ticks it ([ListRepository.setChecked]:
 * signed with the user's name and sent at once on a shared list, an item a collaborator ticked meanwhile left alone)
 * and, on a grocery list, recorded as a purchase. Both calls read the list as it is then, as iOS reads it at Save and
 * again at the alert's button.
 */
public class ReceiptListCheckOff(
    private val store: ListStore,
    private val repository: ListRepository,
    private val recorder: PurchaseHistoryRecorder,
    private val rekeyed: (UUID) -> UUID?,
) {
    /** What the alert offers: "Found [count] matching items in [listName]." */
    public data class Offer(
        val listName: String,
        val count: Int,
    )

    /** The list check-off would tick and how many of its items; null with no list, or nothing on it to tick. */
    public suspend fun offer(
        targetListId: UUID?,
        scope: String,
        receiptKeys: Set<String>,
    ): Offer? {
        val list = targetList(targetListId, scope) ?: return null
        val count = ReceiptCheckOff.matches(store.items(list.key), receiptKeys).size
        return Offer(list.name, count).takeIf { count > 0 }
    }

    /**
     * The list the grocery split would go on (M9.9): the one check-off targets ([targetList]), whatever is on it to tick; null with no
     * list. The offer then decides whether it's shared and billable.
     */
    public suspend fun splitTarget(
        targetListId: UUID?,
        scope: String,
    ): ClearList? = targetList(targetListId, scope)

    /** "Check Off N Items": ticks them; how many were ticked. */
    public suspend fun checkOff(
        targetListId: UUID?,
        scope: String,
        receiptKeys: Set<String>,
    ): Int {
        val list = targetList(targetListId, scope) ?: return 0
        var ticked = 0
        for (item in ReceiptCheckOff.matches(store.items(list.key), receiptKeys)) {
            val checked = repository.setChecked(list, item.id, checked = true) ?: continue
            ticked++
            if (list.listType == ListType.GROCERY) recorder.toggled(list, checked)
        }
        return ticked
    }

    private suspend fun targetList(
        targetListId: UUID?,
        scope: String,
    ): ClearList? {
        // A scan from a list that has gone checks nothing off: it doesn't fall back to the grocery list.
        val target = targetListId?.let { id -> store.observeListFollowingRekeys(id, scope, rekeyed).first() ?: return null }
        // iOS's `@Query` of permanent lists, oldest first; the rule keeps only active grocery ones this account sees.
        val candidates =
            if (target ==
                null
            ) {
                store
                    .activeLists(scope)
                    .first()
                    .filter { it.isPermanent }
                    .sortedBy { it.createdAt }
            } else {
                emptyList()
            }
        // Both were read from the store just now, so they're there.
        return ReceiptCheckOff.targetList(target, candidates, scope) { true }
    }
}
