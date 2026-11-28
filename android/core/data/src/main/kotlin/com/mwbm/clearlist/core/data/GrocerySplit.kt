package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.catalog.ProductName
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.featureslogic.BillDates
import com.mwbm.clearlist.core.featureslogic.BillDraft
import com.mwbm.clearlist.core.featureslogic.BillMath
import com.mwbm.clearlist.core.featureslogic.BillPerson
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.BillSource
import com.mwbm.clearlist.core.featureslogic.BillSplit
import com.mwbm.clearlist.core.featureslogic.ReceiptParser
import com.mwbm.clearlist.core.model.ClearList
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlin.math.abs

/**
 * Grocery splits (holiday plan M9.9, docs/plans/designs/M9d-grocery-splits-optout-price.md §1.3-1.4): a grocery receipt saved
 * on a shared list becomes an ordinary M7 bill whose lines are the receipt's and whose claims start from who each matched
 * list item is for. These are the pure values: the receipt to draft conversion, which list items each line matches, and who
 * each line goes to. A port of iOS `GrocerySplit` (UtilitiesGrocerySplit.swift). Pure Kotlin on java.time, so it runs on ART
 * at minSdk 26 as on the JVM; the "device's zone" is a parameter: the caller's [DeviceZone], [DeviceZone.system] by default.
 */
public object GrocerySplit {
    // Receipt to bill draft (§1.3)

    /**
     * A saved grocery receipt as values. Items in order: right after a scan, the order the review saved them; from Receipt
     * details, sorted by (name, lowercase id).
     */
    public data class Receipt(
        val id: UUID,
        val storeName: String,
        val receiptDate: Instant,
        /** The currency the receipt was reviewed in. */
        val currency: String,
        val total: Double,
        val tax: Double?,
        val items: List<Item>,
    ) {
        public data class Item(
            val id: UUID,
            val name: String,
            val normalizedName: String,
            val quantity: Int,
            val unitPrice: Double,
            val totalPrice: Double,
        )
    }

    /** The receipt names one bill line was read from, which the matching reads (§1.4). */
    public data class LineNames(
        val lineId: UUID,
        val name: String,
        val normalizedName: String,
    )

    /** A receipt's bill draft, and the names behind each of its lines. */
    public data class Draft(
        val bill: BillDraft,
        /** One per line of [bill], in the same order. */
        val lines: List<LineNames>,
    ) {
        /** The bill with each line pre-claimed for its people ([claimants]); a line with none stays unclaimed. */
        public fun prefilled(claimants: Map<UUID, List<BillPerson>>): BillDraft =
            bill.copy(lines = bill.lines.map { it.copy(claimants = claimants[it.id].orEmpty()) })
    }

    /**
     * The receipt as a bill draft (bounded), paid by the scanner (the editor's default payer):
     * - the receipt's currency when it's valid (else [deviceCurrency], else GBP), and it was reviewed in it, so
     *   `currencyFromReceipt`;
     * - each item's total in minor units ([BillScanner.ocrMinor]; one that isn't a number is skipped): a negative one (a
     *   saving or a coupon) is taken off as the bill's discount, shared by what each person had; one of 0 is dropped; the
     *   rest are lines, the quantity 1...999, with a unit price only when there's more than one and unit x quantity is the
     *   total;
     * - the tax is added on top (US sales tax) only when the printed total says so to within 1 minor unit and the lines alone
     *   don't; otherwise it's VAT already in the prices (information only);
     * - the printed total (so the editor flags a misread), the store unless it's unknown, the receipt's day in [zone], and
     *   the receipt's id.
     */
    public fun draft(
        receipt: Receipt,
        deviceCurrency: String,
        zone: ZoneId = DeviceZone.system.current(),
    ): Draft {
        val currency = BillDraft.validCurrency(receipt.currency) ?: BillDraft.validCurrency(deviceCurrency) ?: "GBP"
        var bill = BillDraft(currency = currency, source = BillSource.SCAN, currencyFromReceipt = true, receiptId = receipt.id)
        val names = HashMap<UUID, LineNames>()
        var discount = 0L
        val lines = mutableListOf<BillDraft.Line>()
        for (item in receipt.items) {
            val total = BillScanner.ocrMinor(item.totalPrice, currency) ?: continue
            if (total < 0) {
                discount += -total
                continue
            }
            if (total == 0L) continue
            // ReceiptQuantity's 1...999, which is the bill's.
            val quantity = ServerBounds.billQuantity(item.quantity.toLong())
            val unit = if (quantity > 1) BillScanner.ocrMinor(item.unitPrice, currency)?.takeIf { it * quantity == total } else null
            val line = BillDraft.Line(name = item.name, quantity = quantity, unitPriceMinor = unit, totalMinor = total)
            lines += line
            names[line.id] = LineNames(line.id, item.name, item.normalizedName)
        }
        val linesSum = lines.sumOf { it.totalMinor }
        val printed = BillScanner.ocrMinor(receipt.total, currency)?.takeIf { it >= 0 }
        var tax = BillMath.Extra.ZERO
        var included: Long? = null
        val printedTax = receipt.tax?.let { BillScanner.ocrMinor(it, currency) }
        if (printedTax != null && printedTax > 0) {
            if (printed != null &&
                abs(linesSum - discount + printedTax - printed) <= TAX_TOLERANCE &&
                abs(linesSum - discount - printed) > TAX_TOLERANCE
            ) {
                tax = BillMath.Extra(printedTax, BillSplit.PRO_RATA)
            } else {
                included = printedTax
            }
        }
        val store = SwiftText.trimmed(receipt.storeName)
        bill =
            bill
                .copy(
                    lines = lines,
                    discount = BillMath.Extra(discount, BillSplit.PRO_RATA),
                    tax = tax,
                    taxIncludedMinor = included,
                    receiptTotalMinor = printed,
                    merchant = if (store.isEmpty() || store == "Unknown Store") null else store,
                    billDate = BillDates.string(receipt.receiptDate.atZone(zone).toLocalDate()),
                ).bounded()
        return Draft(bill, bill.lines.mapNotNull { names[it.id] })
    }

    /** How far the printed total may be from the computed one, in minor units, for the tax to count as added on top (G5). */
    public const val TAX_TOLERANCE: Long = 1L

    // Matched items to people (§1.4)

    /** A live item of the receipt's target list, as the matching reads it. */
    public data class Candidate(
        val id: UUID,
        val name: String,
        val sortOrder: Int,
        val isChecked: Boolean,
        val checkedAt: Instant?,
        /** The assignee's name. */
        val assignedTo: String?,
        /** The assignee's account, when they have one. */
        val assignedToUserId: String?,
        /** The adder's display name. */
        val addedBy: String?,
    )

    /** A member of the list, the device's user included (as the M7 editor builds them). */
    public data class Member(
        /** Lowercase. */
        val userId: String,
        val name: String,
    )

    /**
     * 00:00 of the day before the receipt's day in [zone] (the device's): an item ticked since then still matches (a late shop
     * scanned the next morning); one ticked before doesn't. A calendar day, not 24 hours: across the clocks going forward in
     * London, 2026-03-30 08:00 gives 2026-03-29T00:00Z.
     */
    public fun cutoff(
        receiptDate: Instant,
        zone: ZoneId = DeviceZone.system.current(),
    ): Instant =
        receiptDate
            .atZone(zone)
            .truncatedTo(ChronoUnit.DAYS)
            .minusDays(1)
            .toInstant()

    /**
     * Each line's matching list items, M(l): those whose canonical name is one of the line's match keys and that are unticked,
     * or ticked at or after the cutoff (a tick with no time is old). Crossed-out items count: someone bought it. In list
     * order (sortOrder, then lowercase id); every line has an entry.
     */
    public fun matches(
        lines: List<LineNames>,
        candidates: List<Candidate>,
        receiptDate: Instant,
        zone: ZoneId = DeviceZone.system.current(),
    ): Map<UUID, List<Candidate>> {
        val since = cutoff(receiptDate, zone)
        val eligible =
            candidates
                .filter { !it.isChecked || (it.checkedAt?.let { at -> at >= since } ?: false) }
                .sortedWith(compareBy<Candidate> { it.sortOrder }.thenBy { it.id.toString() })
                .map { it to ProductName.canonical(it.name) }
        val result = LinkedHashMap<UUID, List<Candidate>>()
        for (line in lines) {
            val keys = ReceiptParser.matchKeys(line.name, line.normalizedName)
            result[line.lineId] = eligible.filter { it.second in keys }.map { it.first }
        }
        return result
    }

    /**
     * The matched items whose adder only the server knows: those the assignee rules (§1.4 3.1-3.2) leave open, in line order
     * then list order, each once. `SupabaseRest.itemAdders` fetches them (§1.6.4).
     */
    public fun itemsNeedingAdders(
        lines: List<LineNames>,
        candidates: List<Candidate>,
        members: List<Member>,
        me: String,
        receiptDate: Instant,
        zone: ZoneId = DeviceZone.system.current(),
    ): List<UUID> {
        val roster = Roster(me, members)
        val matched = matches(lines, candidates, receiptDate, zone)
        val seen = HashSet<UUID>()
        val ids = mutableListOf<UUID>()
        for (line in lines) {
            for (item in matched[line.lineId].orEmpty()) {
                if (assignee(item, roster) == null && seen.add(item.id)) ids += item.id
            }
        }
        return ids
    }

    /**
     * Who each line is pre-claimed for, by line id (every line has an entry; empty: unclaimed). Each matched item resolves to
     * at most one person, the first rule that answers:
     * 1. its assignee's account, when they're a member ([BillPerson.Me] for the device's user);
     * 2. its assignee's name: the one member of that name (case-insensitive), else a guest by it;
     * 3. its adder: with [adders] (the server's `list_items.user_id`, by item), that member, or [BillPerson.Me] for an item the
     *    server has no row of yet (added on this device); without (offline), the one member named its `addedBy`;
     * 4. nobody.
     * A line's people are the distinct people of its items, in list order; a guest is one person by case-insensitive name,
     * spelt as first met in line order.
     */
    public fun claimants(
        lines: List<LineNames>,
        candidates: List<Candidate>,
        members: List<Member>,
        me: String,
        adders: Map<UUID, String>?,
        receiptDate: Instant,
        zone: ZoneId = DeviceZone.system.current(),
    ): Map<UUID, List<BillPerson>> {
        val roster = Roster(me, members)
        val matched = matches(lines, candidates, receiptDate, zone)
        val guestSpellings = mutableListOf<String>()
        val result = LinkedHashMap<UUID, List<BillPerson>>()
        for (line in lines) {
            val people = mutableListOf<BillPerson>()
            for (item in matched[line.lineId].orEmpty()) {
                var person = assignee(item, roster) ?: adder(item, roster, adders) ?: continue
                if (person is BillPerson.Guest) {
                    val spelt = person.name
                    val first = guestSpellings.firstOrNull { sameName(it, spelt) }
                    if (first != null) {
                        person = BillPerson.Guest(first)
                    } else {
                        guestSpellings += spelt
                    }
                }
                if (person !in people) people += person
            }
            result[line.lineId] = people
        }
        return result
    }

    /** The bill's people: the device's user, every other member (all included, as M7's editor does), then each guest the lines name. */
    public fun people(
        members: List<Member>,
        me: String,
        lines: List<LineNames>,
        claimants: Map<UUID, List<BillPerson>>,
    ): List<BillPerson> {
        val mine = SwiftText.lowercased(me)
        val people = mutableListOf<BillPerson>(BillPerson.Me)
        for (member in members) {
            if (SwiftText.lowercased(member.userId) == mine) continue
            val person = BillPerson.Member(SwiftText.lowercased(member.userId))
            if (person !in people) people += person
        }
        for (line in lines) {
            for (person in claimants[line.lineId].orEmpty()) {
                if (person is BillPerson.Guest && person !in people) people += person
            }
        }
        return people
    }

    // Rules

    /** The list's members as the rules look them up. */
    private class Roster(
        me: String,
        val members: List<Member>,
    ) {
        val me: String = SwiftText.lowercased(me)

        /** The person for an account: [BillPerson.Me] for the device's user, a member when they're on the list, else null. */
        fun byAccount(userId: String): BillPerson? {
            val id = SwiftText.lowercased(SwiftText.trimmed(userId))
            if (id.isEmpty()) return null
            if (id == me) return BillPerson.Me
            return if (members.any { SwiftText.lowercased(it.userId) == id }) BillPerson.Member(id) else null
        }

        /** The one member called [name] (case-insensitive), else null (none, or several). */
        fun byName(named: String): BillPerson? {
            val found = members.filter { sameName(SwiftText.trimmed(it.name), named) }
            return if (found.size == 1) byAccount(found[0].userId) else null
        }
    }

    /** Rules 3.1 and 3.2: the assignee, by account, then by name (a member, else a guest). */
    private fun assignee(
        item: Candidate,
        roster: Roster,
    ): BillPerson? {
        item.assignedToUserId?.let { id -> roster.byAccount(id)?.let { return it } }
        val name = item.assignedTo?.let(SwiftText::trimmed)?.takeIf { it.isNotEmpty() } ?: return null
        roster.byName(name)?.let { return it }
        return ServerBounds.billText(name, ServerBounds.BILL_GUEST_NAME_LENGTH)?.let { BillPerson.Guest(it) }
    }

    /** Rule 3.3: the adder, from the server's rows, else (offline) by name. */
    private fun adder(
        item: Candidate,
        roster: Roster,
        adders: Map<UUID, String>?,
    ): BillPerson? {
        if (adders != null) {
            // No row on the server: the item is still waiting to upload, so it was added on this device.
            val userId = adders[item.id] ?: return BillPerson.Me
            return roster.byAccount(userId)
        }
        val name = item.addedBy?.let(SwiftText::trimmed)?.takeIf { it.isNotEmpty() } ?: return null
        return roster.byName(name)
    }

    // The offer (§1.2), over the shared store (iOS ServicesSharedBills.swift `extension GrocerySplit`)

    /**
     * Whether to offer splitting a grocery receipt on [target] (the receipt's list as check-off finds it): a shared list that isn't a
     * template, on a server with the bill extras, where the device's user can start bills (owners and editors), and the draft has a
     * line with something to owe. Personal lists, viewers, signed-out users and older servers get no offer.
     */
    public suspend fun canOffer(
        target: ClearList?,
        draft: Draft,
        bills: SharedBills,
    ): Boolean {
        if (target == null || !target.isSharedRemotely || target.isTemplate) return false
        return bills.canSplitReceipts(target.id) && draft.bill.lines.any { it.totalMinor > 0 }
    }

    /**
     * The live bill already splitting [receiptId] on [list] (after `open`'s pull), which the offer then opens instead of a second
     * split ("This receipt is already split.").
     */
    public fun existingSplit(
        receiptId: UUID,
        list: ClearList?,
        bills: SharedBills,
    ): BillSnapshot? {
        if (list == null || !list.isSharedRemotely) return null
        return bills.split(receiptId, list.id)
    }

    /** Names compare case-insensitively (iOS `caseInsensitiveCompare`). */
    private fun sameName(
        first: String,
        second: String,
    ): Boolean = first.equals(second, ignoreCase = true)
}
