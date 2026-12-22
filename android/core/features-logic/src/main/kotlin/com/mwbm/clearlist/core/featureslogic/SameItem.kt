package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ClearList
import java.util.UUID

/**
 * One item shown in several lists, counted and done once (ClearList V2 A12, UNI-04). An item's identity is
 * `sameItemID ?? id`; its main row is the one whose id is that. iOS ports this; both run SameItemVectors.json.
 */
public object SameItem {
    /** One row, from any list. Ids are compared as given (lower-case UUIDs). */
    public data class Row(
        val id: String,
        /** `sameItemID`: the item this row shows; null on an ordinary row. */
        val same: String? = null,
        /** The row's list is shared: other people tick it, so it stays independent. */
        val shared: Boolean = false,
        val done: Boolean = false,
        /** The row's list records purchases (an everyday grocery list). */
        val records: Boolean = false,
        /** The row's own price or budget amount. */
        val amount: Double? = null,
        /** Ticked since the reset being applied, so it belongs to the new cycle. */
        val since: Boolean = false,
    ) {
        val identity: String get() = same ?: id
    }

    public data class Combined(
        val total: Int,
        val done: Int,
        val left: Int,
        /** One row for each item, the one shopping mode shows, in the order the items first appear. */
        val shown: List<String>,
        /** Which of [shown] are done. */
        val doneShown: List<String>,
        val amount: Double,
    )

    public data class Tick(
        /** The rows whose done state changes, in [tick]'s order of rows. Undo sets exactly these back. */
        val changed: List<String>,
        /** "record", "remove" or null. */
        val purchase: String? = null,
        /** The row the purchase is recorded or removed as (its name and its list). */
        val purchaseRow: String? = null,
    )

    /**
     * Several lists added together: [counted] are the ids of the rows that would be counted (the caller leaves out what it
     * always leaves out), [all] every row of the person's lists, so a main row outside [counted] is still found.
     */
    public fun combined(
        all: List<Row>,
        counted: List<String>,
    ): Combined {
        val byId = all.associateBy { it.id }
        val groups = counted.mapNotNull(byId::get).groupBy { it.identity }
        var done = 0
        var amount = 0.0
        val shown = ArrayList<String>(groups.size)
        val doneShown = ArrayList<String>()
        for ((identity, rows) in groups) {
            val main = byId[identity]
            val own = rows.filter { !it.shared }
            val show = rows.firstOrNull { it.id == identity } ?: own.firstOrNull() ?: rows.first()
            shown += show.id
            // Only shared copies counted: they are independent, and keep what they hold.
            val copiesOnly = own.isEmpty() && show.id != identity
            val isDone = if (copiesOnly || main == null) show.done else main.done
            if (isDone) {
                done++
                doneShown += show.id
            }
            amount += (if (copiesOnly || main == null) rows.firstNotNullOfOrNull { it.amount } else main.amount) ?: 0.0
        }
        return Combined(groups.size, done, groups.size - done, shown, doneShown, amount)
    }

    /** The row whose price or budget field [id] shows and edits: a linked row of one's own lists edits its item's. */
    public fun amountRow(
        all: List<Row>,
        id: String,
    ): String {
        val row = all.firstOrNull { it.id == id } ?: return id
        if (row.shared || row.same == null) return id
        return if (all.any { it.id == row.same }) row.same else id
    }

    /** What [id] adds to its own list's total (a single list counts its own rows). */
    public fun amount(
        all: List<Row>,
        id: String,
    ): Double? {
        val source = amountRow(all, id)
        return all.firstOrNull { it.id == source }?.amount
    }

    /** Whether a row newly made to show [main] starts done. */
    public fun startsDone(
        mainDone: Boolean,
        sharedTarget: Boolean,
    ): Boolean = mainDone && !sharedTarget

    /**
     * Ticking or unticking [id]: on one of the person's own lists the item's other rows on their own lists follow; a row
     * on a shared list changes alone. The purchase is recorded when the item becomes bought, and removed only when it
     * no longer is.
     */
    public fun tick(
        all: List<Row>,
        id: String,
        done: Boolean,
    ): Tick {
        val row = all.firstOrNull { it.id == id } ?: return Tick(emptyList())
        val changed =
            all
                .filter { it.done != done && (it.id == id || (!row.shared && !it.shared && it.identity == row.identity)) }
                .map { it.id }
        val after = all.map { if (it.id in changed) it.copy(done = done) else it }
        val before = bought(all, row.identity)
        val now = bought(after, row.identity)
        if ((before == null) == (now == null)) return Tick(changed)
        return if (now != null) Tick(changed, "record", now) else Tick(changed, "remove", before)
    }

    /**
     * Undo of a tick: [changed] are the rows the tick changed and [done] what it made them. Those still as it left them go
     * back; a row that already disagreed, or changed again since, is left as it is.
     */
    public fun undo(
        all: List<Row>,
        changed: List<String>,
        done: Boolean,
    ): Tick {
        val back = all.filter { it.id in changed && it.done == done }
        val ids = back.map { it.id }
        val identity = back.firstOrNull()?.identity ?: return Tick(ids)
        val before = bought(all, identity)
        val now = bought(all.map { if (it.id in ids) it.copy(done = !done) else it }, identity)
        if ((before == null) == (now == null)) return Tick(ids)
        return if (now != null) Tick(ids, "record", now) else Tick(ids, "remove", before)
    }

    /**
     * A scheduled reset unticked [unticked]: the same items' other rows on the person's own lists that were ticked before
     * it follow. A shared list's row neither leads nor follows, and what was bought stays bought.
     */
    public fun reset(
        all: List<Row>,
        unticked: List<String>,
    ): List<String> {
        val identities = all.filter { it.id in unticked && !it.shared }.map { it.identity }.toSet()
        return all.filter { it.id !in unticked && !it.shared && it.done && !it.since && it.identity in identities }.map { it.id }
    }

    /**
     * The row [identity] counts as bought by, or null. When the main row's list records purchases it alone decides;
     * otherwise any ticked row on a list that does.
     */
    private fun bought(
        all: List<Row>,
        identity: String,
    ): String? {
        val main = all.firstOrNull { it.id == identity }
        if (main?.records == true) return main.id.takeIf { main.done }
        return all.firstOrNull { it.identity == identity && it.records && it.done }?.id
    }

    /** [lists] added together, over every row there is ([items]): [counts] leaves out what the count always leaves out. */
    public fun across(
        items: Map<ListKey, List<ListItem>>,
        lists: List<ClearList>,
        counts: (ListItem) -> Boolean = { true },
    ): Combined {
        val rows = LinkedHashMap<String, Row>()
        for (row in items.values.flatten()) rows[row.id.toString()] = row(row, shared = false)
        val counted = ArrayList<String>()
        for (list in lists) {
            for (item in items[list.key].orEmpty().filter(counts)) {
                rows[item.id.toString()] = row(item, list.isSharedRemotely)
                counted += item.id.toString()
            }
        }
        return combined(rows.values.toList(), counted)
    }

    public fun row(
        item: ListItem,
        shared: Boolean,
        records: Boolean = false,
    ): Row = Row(item.id.toString(), item.sameItemId?.toString(), shared, item.isChecked, records, item.estimatedPrice)

    /** [items] as each list's total reads them: a linked row on one's own list carries its item's price ([amount]). */
    public fun withItemAmounts(items: Map<ListKey, List<ListItem>>): Map<ListKey, List<ListItem>> {
        if (items.values.none { rows -> rows.any { it.sameItemId != null } }) return items
        val byId = items.values.flatten().associateBy { it.id }
        return items.mapValues { (key, rows) ->
            if (key.accountScope != null) {
                rows
            } else {
                rows.map { row -> row.sameItemId?.let(byId::get)?.let { row.copy(estimatedPrice = it.estimatedPrice) } ?: row }
            }
        }
    }

    /** For the open list [key]: the price each linked row on one's own list carries, its item's ([amount]). */
    public fun linkedAmounts(
        items: Map<ListKey, List<ListItem>>,
        key: ListKey,
    ): Map<UUID, Double?> {
        if (key.accountScope != null || items[key].orEmpty().none { it.sameItemId != null }) return emptyMap()
        val byId = items.values.flatten().associateBy { it.id }
        return items[key].orEmpty().mapNotNull { row -> row.sameItemId?.let(byId::get)?.let { row.id to it.estimatedPrice } }.toMap()
    }
}
