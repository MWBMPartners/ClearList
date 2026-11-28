package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.ListShareMember
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import java.time.ZoneId
import java.util.UUID
import com.mwbm.clearlist.core.featureslogic.Receipt as StoredReceipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem as StoredReceiptItem

// Automatic grocery splits, the decisions behind the screens (holiday plan M9.9, docs/plans/designs/M9d-grocery-splits-optout-price.md
// §1.2, §1.7). A port of iOS `GrocerySplitFlow` (ViewsGrocerySplitSheet.swift:21-150): the receipt as values, the list's items and
// members, which lines matched, the draft the editor starts from, and the offer's routing, so all of it is tested without a screen.

/** What the offer and the split sheet need once the lines are matched to people (iOS `GrocerySplitPrepared`). */
public data class GrocerySplitPrepared(
    /** The bill draft with each line's claimants ([GrocerySplit.Draft.prefilled]). */
    val draft: BillDraft,
    /** The bill's people: the device's user, the other members, then the guests the lines name. */
    val people: List<BillPerson>,
    /** The names the editor shows, by person (the device's user is "You"). */
    val names: Map<BillPerson, String>,
    /** Lines with at least one matched list item, of all the lines. */
    val matchedLines: Int,
    /** The adders couldn't be asked, so items were matched to who added them by name. */
    val offline: Boolean,
) {
    public val totalLines: Int get() = draft.lines.size

    /** The note under Who Had What: "<m> of <n> lines matched to the list.", and the offline line. */
    public val note: GroceryNote get() = GroceryNote(matchedLines, totalLines, offline)

    /** What a grocery split matched to the list (iOS `BillEditorForm.GroceryNote`). */
    public data class GroceryNote(
        val matchedLines: Int,
        val totalLines: Int,
        val offline: Boolean,
    )
}

/** What the split sheet is for (iOS `GrocerySplitRequest`). */
public data class GrocerySplitRequest(
    val target: ClearList,
    val kind: Kind,
) {
    public sealed interface Kind {
        /** Match the receipt to people and split it. */
        public data class Split(
            val receipt: GrocerySplit.Receipt,
        ) : Kind

        /** The receipt's bill is already there: open it. */
        public data class Open(
            val billId: UUID,
        ) : Kind
    }
}

public object GrocerySplitFlow {
    /** What the split offer shows for a receipt on its target list. */
    public sealed interface Offer {
        /** No offer: not a shared list you can bill, no extras server, or nothing to owe. */
        public data object None : Offer

        /** "Split this shop?". */
        public data object Ask : Offer

        /** "This receipt is already split." */
        public data class AlreadySplit(
            val bill: BillSnapshot,
        ) : Offer
    }

    // The receipt as values

    /** [receipt] with [items] as given (right after a scan: the order the review saved them). */
    public fun snapshot(
        receipt: StoredReceipt,
        items: List<StoredReceiptItem> = receipt.items,
    ): GrocerySplit.Receipt =
        GrocerySplit.Receipt(
            id = receipt.id,
            storeName = receipt.storeName,
            receiptDate = receipt.receiptDate,
            currency = receipt.currency,
            total = receipt.total,
            tax = receipt.tax,
            items =
                items.map {
                    GrocerySplit.Receipt.Item(
                        it.id,
                        it.name,
                        it.normalizedName.ifEmpty { ProductName.canonical(it.name) },
                        it.quantity,
                        it.unitPrice,
                        it.totalPrice,
                    )
                },
        )

    /** A saved receipt from Receipt details: its lines have no stable order, so by (name, lowercase id). */
    public fun sorted(receipt: StoredReceipt): GrocerySplit.Receipt =
        snapshot(receipt, receipt.uniqueItems.sortedWith(compareBy<StoredReceiptItem> { it.name }.thenBy { it.id.toString() }))

    public fun draft(
        receipt: GrocerySplit.Receipt,
        deviceCurrency: String,
        zone: ZoneId = DeviceZone.system.current(),
    ): GrocerySplit.Draft = GrocerySplit.draft(receipt, deviceCurrency, zone)

    // The list

    /** The target list's live items, as the matching reads them (iOS `candidates(of:)`). */
    public fun candidates(items: List<ListItem>): List<GrocerySplit.Candidate> =
        items.map {
            GrocerySplit.Candidate(it.id, it.name, it.sortOrder, it.isChecked, it.checkedAt, it.assignedTo, it.assignedToUserId, it.addedBy)
        }

    /**
     * The list's members (lowercase ids) as the M7 editor builds them: [shared] (the engine's, which may or may not hold the device's
     * user) with the device's user in, first, under their real name. A member with no name is [unnamed].
     */
    public fun members(
        shared: List<ListShareMember>,
        me: String,
        myName: String,
        unnamed: String = "Member",
    ): List<GrocerySplit.Member> {
        val mine = SwiftText.lowercased(me)

        fun name(member: ListShareMember): String = SwiftText.trimmed(member.displayName.orEmpty()).ifEmpty { unnamed }
        val myOwn = shared.firstOrNull { SwiftText.lowercased(it.userId) == mine }?.let(::name) ?: myName
        val members = mutableListOf(GrocerySplit.Member(mine, myOwn))
        val seen = hashSetOf(mine)
        for (member in shared) {
            val id = SwiftText.lowercased(member.userId)
            if (seen.add(id)) members += GrocerySplit.Member(id, name(member))
        }
        return members
    }

    // Matching

    /** How many of the draft's lines have at least one matched list item ("<m> of <n> lines matched to the list."): lines, not items. */
    public fun matchedLineCount(
        draft: GrocerySplit.Draft,
        candidates: List<GrocerySplit.Candidate>,
        receiptDate: java.time.Instant,
        zone: ZoneId = DeviceZone.system.current(),
    ): Int {
        val matched = GrocerySplit.matches(draft.lines, candidates, receiptDate, zone)
        return draft.lines.count { matched[it.lineId].orEmpty().isNotEmpty() }
    }

    /**
     * The draft with each line pre-claimed for the people its matched items are for. [adders] is the server's answer
     * (`itemAdders`), null when it couldn't be asked.
     */
    public fun prepare(
        receipt: GrocerySplit.Receipt,
        candidates: List<GrocerySplit.Candidate>,
        members: List<GrocerySplit.Member>,
        me: String,
        adders: Map<UUID, String>?,
        deviceCurrency: String = "GBP",
        zone: ZoneId = DeviceZone.system.current(),
        you: String = "You",
    ): GrocerySplitPrepared {
        val draft = draft(receipt, deviceCurrency, zone)
        val claimants = GrocerySplit.claimants(draft.lines, candidates, members, me, adders, receipt.receiptDate, zone)
        val people = GrocerySplit.people(members, me, draft.lines, claimants)
        val names = linkedMapOf<BillPerson, String>(BillPerson.Me to you)
        for (member in members) {
            if (SwiftText.lowercased(member.userId) != SwiftText.lowercased(me)) {
                names[BillPerson.Member(SwiftText.lowercased(member.userId))] = member.name
            }
        }
        for (person in people) if (person is BillPerson.Guest) names[person] = person.name
        return GrocerySplitPrepared(
            draft = draft.prefilled(claimants),
            people = people,
            names = names,
            matchedLines = matchedLineCount(draft, candidates, receipt.receiptDate, zone),
            offline = adders == null,
        )
    }

    /**
     * [prepare] with the adders fetched first: only for the matched items the assignee rules leave open, none at all when there are none
     * (the split isn't offline then), and any failure (offline, a timeout) reads no adders for the whole split.
     */
    public suspend fun prepare(
        receipt: GrocerySplit.Receipt,
        candidates: List<GrocerySplit.Candidate>,
        members: List<GrocerySplit.Member>,
        me: String,
        deviceCurrency: String = "GBP",
        zone: ZoneId = DeviceZone.system.current(),
        you: String = "You",
        fetchAdders: suspend (List<UUID>) -> Map<UUID, String>,
    ): GrocerySplitPrepared {
        val draft = draft(receipt, deviceCurrency, zone)
        val needing = GrocerySplit.itemsNeedingAdders(draft.lines, candidates, members, me, receipt.receiptDate, zone)
        val adders: Map<UUID, String>? =
            if (needing.isEmpty()) {
                emptyMap()
            } else {
                try {
                    fetchAdders(needing)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
        return prepare(receipt, candidates, members, me, adders, deviceCurrency, zone, you)
    }

    // Routing

    /** The offer for [receipt] on [target]: none, "Split this shop?", or "already split" with the bill there (iOS `offer(receipt:target:)`). */
    public suspend fun offer(
        receipt: GrocerySplit.Receipt,
        target: ClearList?,
        bills: SharedBills,
        deviceCurrency: String = "GBP",
        zone: ZoneId = DeviceZone.system.current(),
    ): Offer {
        if (!GrocerySplit.canOffer(target, draft(receipt, deviceCurrency, zone), bills)) return Offer.None
        GrocerySplit.existingSplit(receipt.id, target, bills)?.let { return Offer.AlreadySplit(it) }
        return Offer.Ask
    }

    /**
     * The lists Receipt details can split [receipt] on: shared, not templates, visible, where the device's user can start bills on an
     * extras server, and the receipt has something to owe. Order as given.
     */
    public suspend fun eligibleLists(
        lists: List<ClearList>,
        receipt: GrocerySplit.Receipt,
        bills: SharedBills,
        scope: String,
        deviceCurrency: String = "GBP",
        zone: ZoneId = DeviceZone.system.current(),
    ): List<ClearList> {
        val draft = draft(receipt, deviceCurrency, zone)
        return lists.filter { it.isVisible(scope) && GrocerySplit.canOffer(it, draft, bills) }
    }

    /**
     * The receipt's split the server kept instead of the bill just [saved] (another phone's, which arrived with the list's pull after
     * the server refused this one `23505`), once [saved] is gone; null while [saved] is there, or when no other split of the receipt is
     * on the list (iOS `replacement(of:receiptID:in:bills:)`, the iOS review's finding 2).
     */
    public fun replacement(
        saved: UUID,
        receiptId: UUID,
        list: ClearList,
        bills: SharedBills,
    ): BillSnapshot? {
        if (bills.billNow(saved) != null) return null
        return GrocerySplit.existingSplit(receiptId, list, bills)
    }
}

/**
 * What the screens ask of the grocery split (the view models' seam; [SharedBillsGrocerySplitting] is the app's): the offer for a
 * receipt just saved, and Receipt details' lists and route. Scripted in the screens' tests.
 */
public interface GrocerySplitting {
    /**
     * The server's extras answer (null until asked), again whenever the account's lists change (a list shared, left or deleted, a role
     * changed): each time, Receipt details asks again which lists can take a split (iOS reads them on every body).
     */
    public val availability: Flow<Boolean?>

    /** The offer for [receipt] on its [target] list (the review: nothing can have split a fresh scan, so no pull first). */
    public suspend fun offer(
        receipt: GrocerySplit.Receipt,
        target: ClearList?,
    ): GrocerySplitFlow.Offer

    /** The shared lists [receipt] can be split on, newest first (Receipt details' `Split This Receipt`). */
    public suspend fun eligibleLists(receipt: GrocerySplit.Receipt): List<ClearList>

    /** Pulls [list]'s bills (another phone may have split the receipt), then the offer (Receipt details). */
    public suspend fun route(
        receipt: GrocerySplit.Receipt,
        list: ClearList,
    ): GrocerySplitFlow.Offer
}

/** [GrocerySplitting] over the shared bills and the device's lists. */
public class SharedBillsGrocerySplitting(
    private val bills: SharedBills,
    private val lists: ListStore,
    private val scope: () -> String,
    private val deviceCurrency: () -> String,
    /** The phone's zone, read at each ask (the app passes its [DeviceZone]): the receipt's day and the matching's cutoff are its days. */
    private val zone: () -> ZoneId = DeviceZone.system::current,
) : GrocerySplitting {
    override val availability: Flow<Boolean?>
        get() = combine(bills.extrasAvailable, lists.activeLists(scope())) { extras, _ -> extras }

    override suspend fun offer(
        receipt: GrocerySplit.Receipt,
        target: ClearList?,
    ): GrocerySplitFlow.Offer = GrocerySplitFlow.offer(receipt, target, bills, deviceCurrency(), zone())

    override suspend fun eligibleLists(receipt: GrocerySplit.Receipt): List<ClearList> {
        val all = lists.activeLists(scope()).first().sortedByDescending { it.updatedAt }
        return GrocerySplitFlow.eligibleLists(all, receipt, bills, scope(), deviceCurrency(), zone())
    }

    override suspend fun route(
        receipt: GrocerySplit.Receipt,
        list: ClearList,
    ): GrocerySplitFlow.Offer {
        bills.refresh(listOf(list.id))
        return GrocerySplitFlow.offer(receipt, list, bills, deviceCurrency(), zone())
    }
}
