package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ItemUnit
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import java.time.Instant
import java.util.UUID

/**
 * Where a receipt's Buy Again adds its items (iOS `ReceiptDetailView.buyAgainTarget(in:)`, ViewsReceiptDetailView.swift:
 * 28-39): of the lists neither archived nor templates, newest-updated first, the first grocery list [scope] can edit,
 * else the first list it can edit. Templates and view-only shares never receive purchases. Home's Buy Again adds to
 * Home's own primary writable list instead ([HomeContent.primaryWritableList]).
 */
public object BuyAgainTarget {
    public fun forReceipt(
        lists: List<ClearList>,
        scope: String,
    ): ClearList? {
        val candidates =
            lists
                // `isEverydayList`: never a trip's stop (ViewsReceiptDetailView.swift:36, M5 design §3.3).
                .filter { it.isEverydayList && !it.isTemplate && it.isVisible(scope) && !it.isSharedViewer }
                .sortedWith(compareByDescending<ClearList> { it.updatedAt }.thenBy { it.id.toString().uppercase() })
        return candidates.firstOrNull { it.listType == ListType.GROCERY } ?: candidates.firstOrNull()
    }
}

/**
 * The Buy Again sheet's state (iOS `BuyAgainSheet`, ViewsBuyAgainSheet.swift:14-297): the receipts it offers, the one
 * chosen, the lines ticked (by product key, `normalizedName`, as iOS keys them) and how many were just added. The
 * receipts, and the names on the target list, are read again whenever they change ([withReceipts], [withListNames]);
 * the choices stay as iOS's `@State` does.
 */
public data class BuyAgainForm(
    /** The receipts the picker offers (iOS `recentReceipts`). */
    val receipts: List<Receipt>,
    /** Opened on one receipt (the receipt screen's Buy Again): no picker. */
    val preselected: Boolean,
    /** Every item name on the target list, collected or not. */
    val listNames: List<String>,
    /** The picker's choice (iOS `selectedReceiptID`): null until the sheet appears, then the receipt chosen. */
    val selectedReceiptId: UUID? = null,
    /** The ticked lines' product keys (iOS `selectedItems`). */
    val selected: Set<String> = emptySet(),
    /** "N items added" after Add (iOS `addedCount`). */
    val addedCount: Int = 0,
) {
    /** The receipt whose lines show: the one chosen, else the newest. A chosen one that's gone shows nothing. */
    val activeReceipt: Receipt?
        get() = if (selectedReceiptId != null) receipts.firstOrNull { it.id == selectedReceiptId } else receipts.firstOrNull()

    /** Its lines to buy again: one per product, none already on the list, no savings (iOS `availableItems`). */
    val availableItems: List<ReceiptItem>
        get() = activeReceipt?.let { BuyAgain.newItems(it.uniqueItems, listNames) }.orEmpty()

    /** The receipt picker shows when the sheet wasn't opened on one receipt and there's more than one to pick from. */
    val showsPicker: Boolean get() = !preselected && receipts.size > 1

    /** "🧾 No Receipts Yet". */
    val hasNoReceipts: Boolean get() = receipts.isEmpty()

    /** "✅ All items already on list": a receipt, but nothing on it to buy again. Neither the lines nor Add show. */
    val allOnList: Boolean get() = !hasNoReceipts && availableItems.isEmpty()

    /** "Add N Items to List": N counts the ticked keys (iOS `selectedItems.count`); with none ticked it's off. */
    val addCount: Int get() = selected.size

    public fun isSelected(item: ReceiptItem): Boolean = item.normalizedName in selected

    /** The picker card drawn chosen: the receipt chosen, else the newest. */
    public fun isChosen(receipt: Receipt): Boolean = receipt.id == (selectedReceiptId ?: receipts.firstOrNull()?.id)

    /** The sheet appeared (iOS `onAppear`): the newest receipt chosen and every line on it ticked. */
    public fun appeared(): BuyAgainForm = copy(selectedReceiptId = receipts.firstOrNull()?.id).tickingAll()

    /** A picker card tapped: that receipt, every line on it ticked again (iOS `onChange(of: selectedReceiptID)`). */
    public fun choosing(receiptId: UUID): BuyAgainForm =
        if (receiptId == selectedReceiptId) this else copy(selectedReceiptId = receiptId).tickingAll()

    /** A line tapped: ticked or unticked. */
    public fun toggling(item: ReceiptItem): BuyAgainForm =
        copy(selected = if (item.normalizedName in selected) selected - item.normalizedName else selected + item.normalizedName)

    public fun withReceipts(receipts: List<Receipt>): BuyAgainForm = copy(receipts = receipts)

    public fun withListNames(listNames: List<String>): BuyAgainForm = copy(listNames = listNames)

    /** After Add: how many went on the list, nothing ticked any more. */
    public fun added(count: Int): BuyAgainForm = copy(addedCount = count, selected = emptySet())

    private fun tickingAll(): BuyAgainForm = copy(selected = availableItems.map { it.normalizedName }.toSet())

    /**
     * The list items Add makes for the ticked lines, after [existing] (iOS `addSelectedItems`): each line's name, the
     * person's own emoji for it (else none, [remembered] by [EmojiMemory.key]), its quantity (clamped) of "each", its
     * aisle, placed one after another at the end.
     */
    public fun itemsToAdd(
        existing: List<ListItem>,
        remembered: Map<String, String>,
        now: Instant,
    ): List<ListItem> {
        var sortOrder = ListDetail.nextSortOrder(existing)
        return availableItems
            .filter { it.normalizedName in selected }
            .map { line ->
                ListItem(
                    name = line.name,
                    emoji = EmojiMemory.customEmoji(line.name, remembered).orEmpty(),
                    quantity = line.safeQuantity.toDouble(),
                    unit = ItemUnit.EACH.raw,
                    category = line.category,
                    sortOrder = sortOrder++,
                    createdAt = now,
                )
            }
    }

    public companion object {
        /** How many receipts the picker offers (iOS `prefix(5)`). */
        public const val RECENT_RECEIPTS: Int = 5

        /**
         * The sheet over [receipts] (newest first): opened on [preselectedId] (the receipt screen's), only that one
         * while it's still stored; else the five newest.
         */
        public fun of(
            receipts: List<Receipt>,
            preselectedId: UUID?,
            listNames: List<String>,
        ): BuyAgainForm = BuyAgainForm(recent(receipts, preselectedId), preselectedId != null, listNames)

        /** The receipts the sheet offers from [receipts] (newest first). */
        public fun recent(
            receipts: List<Receipt>,
            preselectedId: UUID?,
        ): List<Receipt> =
            if (preselectedId != null) {
                receipts.filter { it.id == preselectedId }.take(1)
            } else {
                receipts.take(RECENT_RECEIPTS)
            }
    }
}
