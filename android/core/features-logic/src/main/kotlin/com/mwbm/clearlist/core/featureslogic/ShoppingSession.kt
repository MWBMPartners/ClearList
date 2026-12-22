package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ItemEmoji
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.common.QuantityFormat
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import java.text.Collator
import java.time.Instant
import java.util.Locale
import java.util.UUID

/** A row in shopping mode, solo or combined (iOS `ShoppingModeItem`). */
public interface ShoppingRow {
    public val name: String
    public val category: AisleCategory
    public val isChecked: Boolean

    /**
     * Shown dimmed and struck through, never counted (iOS `ShoppingModeItem.isCrossedOut`,
     * ViewsShoppingModeView.swift:457-458). A combined row never is: crossed-out items aren't merged in (decision D4).
     */
    public val isCrossedOut: Boolean get() = false

    /** An emoji someone chose for it, if any. */
    public fun shownEmoji(remembered: Map<String, String>): String?

    /** The line under the name, if any. */
    public val shoppingSubtitle: String?

    /** Estimated prices this row adds to the basket. */
    public val basketPrices: List<Double>

    /** The list item and list a live-update tap toggles. */
    public val liveTarget: Pair<UUID, UUID>

    /** False when this person's tap on the row would be refused (iOS `liveActivityCanTick`): the notice then draws it as text. */
    public val liveCanTick: Boolean get() = true
}

/** Whether a live-update tap would be accepted (iOS `ListItem.liveActivityCanTick`, docs/widgets/DESIGN.md §6.1). */
public object ShoppingTick {
    /** A list that isn't shared is always tickable; else the widgets' rule: anything but "refused" (a pending tick is accepted). */
    public fun canTick(
        item: ListItem,
        list: ClearList,
        actor: ItemActor,
    ): Boolean = !list.isSharedRemotely || ItemRules.widgetTick(item, actor, list.rules) != ItemRules.TICK_REFUSED
}

/** A solo shopping row: one item on [listId]. */
public data class SoloRow(
    val item: ListItem,
    val listId: UUID,
    /** False when the List Rules would refuse this person's tap (see [ShoppingTick.canTick]); a solo shop sets it from the actor. */
    val canTick: Boolean = true,
) : ShoppingRow {
    override val name: String get() = item.name
    override val category: AisleCategory get() = item.category
    override val isChecked: Boolean get() = item.isChecked
    override val isCrossedOut: Boolean get() = item.isCrossedOut

    override fun shownEmoji(remembered: Map<String, String>): String? = ItemEmoji.shown(item.emoji, item.name, remembered)

    override val shoppingSubtitle: String? get() = item.notes
    override val basketPrices: List<Double> get() = listOfNotNull(item.estimatedPrice)
    override val liveTarget: Pair<UUID, UUID> get() = item.id to listId
    override val liveCanTick: Boolean get() = canTick
}

/** The lists and items as they are now (from Room), for a combined session to read. */
public data class ShoppingSnapshot(
    val lists: List<ClearList>,
    val items: Map<UUID, List<ListItem>>,
) {
    public fun list(id: UUID): ClearList? = lists.firstOrNull { it.id == id }
}

/** One row of a combined shop: the same name and unit merged across lists (iOS `CombinedItem`). */
public data class CombinedItem(
    /** Stable while the session lasts: the length-prefixed lowercased name and the unit. */
    val id: String,
    override val name: String,
    val emoji: String,
    val quantity: Double,
    val unit: String,
    override val category: AisleCategory,
    /** The items merged here, with the list each is on now. */
    val sources: List<Pair<ListItem, ClearList>>,
    val sourceListNames: Set<String>,
) : ShoppingRow {
    /** Checked once every source is, whoever ticked them. */
    override val isChecked: Boolean get() = sources.isNotEmpty() && sources.all { it.first.isChecked }

    /** Editable while every source's list still lets the user edit. */
    val canEdit: Boolean get() = sources.isNotEmpty() && sources.none { it.second.isSharedViewer }

    public fun quantityText(locale: Locale = Locale.getDefault()): String = QuantityFormat.text(quantity, unit, locale)

    val sourceLabel: String get() = sourceListNames.sorted().joinToString(", ")

    override fun shownEmoji(remembered: Map<String, String>): String? =
        sources.firstNotNullOfOrNull { (item, _) -> ItemEmoji.shown(item.emoji, item.name, remembered) }

    override val shoppingSubtitle: String? get() = if (sourceListNames.size > 1) sourceLabel else null
    override val basketPrices: List<Double> get() = sources.mapNotNull { it.first.estimatedPrice }

    /**
     * A live-update tap toggles one source to the opposite of the row's state:
     * the first source still in the row's state, so a merged row completes
     * after one tap per list (and unticks the same way).
     */
    override val liveTarget: Pair<UUID, UUID>
        get() {
            val (item, list) = sources.firstOrNull { it.first.isChecked == isChecked } ?: sources.first()
            return item.id to list.id
        }

    /** What the rules say about the source a tap would toggle; set by [CombinedShoppingContent.liveState]. */
    public fun liveCanTickFor(actor: (ClearList) -> ItemActor): Boolean {
        val (item, list) = sources.firstOrNull { it.first.isChecked == isChecked } ?: sources.firstOrNull() ?: return true
        return ShoppingTick.canTick(item, list, actor(list))
    }
}

/**
 * Several lists shopped as one (iOS `CombinedShoppingSession`). It holds only
 * which lists and items take part; every read is against a fresh
 * [ShoppingSnapshot], so collaborators' ticks, deletions and lost access show
 * at once. A view-only list never joins.
 */
public class CombinedShoppingSession(
    lists: List<ClearList>,
    items: Map<UUID, List<ListItem>>,
) {
    public val id: UUID = UUID.randomUUID()
    private val selectedListIds: List<UUID> = lists.filter { !it.isSharedViewer }.map { it.id }
    private val originallyShared: Set<UUID> = lists.filter { !it.isSharedViewer && it.isSharedRemotely }.map { it.id }.toSet()
    private val participating: MutableSet<UUID> =
        selectedListIds
            .flatMap { items[it].orEmpty() }
            .filter { it.isOpen }
            .map { it.id }
            .toMutableSet()

    /** The lists still taking part: present, not archived, editable, and still shared if they were. */
    public fun sourceLists(snapshot: ShoppingSnapshot): List<ClearList> =
        selectedListIds.mapNotNull(snapshot::list).filter { list ->
            !list.isArchived && !list.isSharedViewer && (list.id !in originallyShared || list.isSharedRemotely)
        }

    /**
     * Merged rows: items open at the start or added since, by aisle then name. Crossed-out items are left out (decision
     * D4): a merged row can't show a partial cross-out (ModelsCombinedSession.swift:113-119).
     */
    public fun allItems(
        snapshot: ShoppingSnapshot,
        locale: Locale = Locale.getDefault(),
    ): List<CombinedItem> {
        val seen = LinkedHashMap<String, CombinedItem>()
        // One item in several of these lists is one thing to get (ClearList V2 A12).
        val once =
            SameItem
                .across(
                    snapshot.items.mapKeys { ListKey(it.key, null) },
                    sourceLists(snapshot).map { it.copy(sharedAccountScope = null) },
                ) {
                    !it.isCrossedOut && (!it.isChecked || it.id in participating)
                }.shown
                .toSet()
        for (list in sourceLists(snapshot)) {
            // Each id once: a shared row can briefly arrive twice.
            for (item in snapshot.items[list.id].orEmpty().distinctBy { it.id }) {
                if (item.isCrossedOut || (item.isChecked && item.id !in participating) || item.id.toString() !in once) continue
                val name = item.name.lowercase().trim()
                // Length-prefixing keeps names and units containing separators distinct.
                val key = "${name.toByteArray(Charsets.UTF_8).size}:$name${item.unit}"
                val existing = seen[key]
                seen[key] =
                    existing?.copy(
                        quantity = existing.quantity + item.quantity,
                        sources = existing.sources + (item to list),
                        sourceListNames = existing.sourceListNames + list.name,
                    )
                        ?: CombinedItem(
                            key,
                            item.name,
                            item.emoji,
                            item.quantity,
                            item.unit,
                            item.category,
                            listOf(item to list),
                            setOf(list.name),
                        )
            }
        }
        val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
        return seen.values.sortedWith(
            compareBy<CombinedItem> { it.category.raw }.thenComparator {
                a,
                b,
                ->
                collator.compare(a.name, b.name)
            },
        )
    }

    public fun totalCount(snapshot: ShoppingSnapshot): Int = allItems(snapshot).size

    public fun checkedCount(snapshot: ShoppingSnapshot): Int = allItems(snapshot).count { it.isChecked }

    public fun progress(snapshot: ShoppingSnapshot): Double {
        val items = allItems(snapshot)
        return if (items.isEmpty()) 0.0 else items.count { it.isChecked }.toDouble() / items.size
    }

    public fun isComplete(snapshot: ShoppingSnapshot): Boolean = allItems(snapshot).all { it.isChecked }

    public fun displayName(snapshot: ShoppingSnapshot): String {
        val lists = sourceLists(snapshot)
        return if (lists.size == 1) lists[0].name else "${lists.size} lists combined"
    }

    public fun displayEmoji(snapshot: ShoppingSnapshot): String = sourceLists(snapshot).firstOrNull()?.emoji ?: "🛒"

    public fun accentColorHex(snapshot: ShoppingSnapshot): String = sourceLists(snapshot).firstOrNull()?.accentColorHex ?: "#007AFF"

    /** Drops items that have gone and lets items added (or unticked) since join, keeping what was collected. */
    public fun refreshMembership(snapshot: ShoppingSnapshot) {
        val live = sourceLists(snapshot).flatMap { snapshot.items[it.id].orEmpty() }
        participating.retainAll(live.map { it.id }.toSet())
        participating += live.filter { it.isOpen }.map { it.id }
    }

    /** Ticks every source of [item] that isn't yet; the changed items to save (their lists are marked updated). */
    public fun check(
        item: CombinedItem,
        snapshot: ShoppingSnapshot,
        userName: String? = null,
        now: Instant = Instant.now(),
    ): List<ListItem> = toggle(item, snapshot, checked = true, userName, now)

    /** Unticks every source of [item] that is ticked. */
    public fun uncheck(
        item: CombinedItem,
        snapshot: ShoppingSnapshot,
        now: Instant = Instant.now(),
    ): List<ListItem> = toggle(item, snapshot, checked = false, null, now)

    private fun toggle(
        item: CombinedItem,
        snapshot: ShoppingSnapshot,
        checked: Boolean,
        userName: String?,
        now: Instant,
    ): List<ListItem> {
        refreshMembership(snapshot)
        val current = allItems(snapshot).firstOrNull { it.id == item.id }?.takeIf { it.canEdit } ?: return emptyList()
        return current.sources
            .map { it.first }
            .filter { it.isChecked != checked }
            .map { it.withChecked(checked, userName, now) }
    }
}

/** A widget, watch or live-update tap (iOS `ToggleQueueItem`). [sourceId] and [sourceSequence] order one watch's taps. */
public data class ToggleRequest(
    val listId: String,
    val itemId: String,
    val targetChecked: Boolean,
    val requestedAt: Instant,
    val sourceId: String? = null,
    val sourceSequence: Long? = null,
)

/** Applies a companion tap to the working copy (iOS `ExtensionItemMutation`). */
public object CompanionToggle {
    private fun parse(text: String): UUID? = Ids.parse(text)

    /** What the tick [toggle] asks for would do on [list] for [actor]; null for an untick, or on a list that isn't shared. */
    public fun tickOutcome(
        toggle: ToggleRequest,
        item: ListItem,
        list: ClearList,
        actor: ItemActor,
    ): TickOutcome? =
        if (list.isSharedRemotely && toggle.targetChecked && !item.isChecked) ItemRules.tick(item, actor, list.rules) else null

    private fun refusedByRules(
        toggle: ToggleRequest,
        item: ListItem,
        list: ClearList,
        actor: ItemActor,
    ): Boolean {
        if (!list.isSharedRemotely) return false
        if (toggle.targetChecked && !item.isChecked) {
            return when (ItemRules.tick(item, actor, list.rules)) {
                TickOutcome.REFUSED -> true
                // Already waiting: another tap changes nothing.
                TickOutcome.PENDING -> item.isTickPending
                TickOutcome.ALLOWED -> false
            }
        }
        return !toggle.targetChecked && item.isChecked && !ItemRules.canUntick(item, actor, list.rules)
    }

    /**
     * The item and list after [toggle], or null when it doesn't apply: another
     * item or list, a view-only list, or a watch tap older than one already
     * taken from that watch (taps from different sources keep arrival order).
     * On a shared list a tick is signed with the user's display name once it's
     * loaded, never a placeholder; a personal list never shows who.
     *
     * A companion tick obeys the List Rules like an in-app tick (docs/widgets/DESIGN.md W11; iOS bug 1.54): a snapshot can be older
     * than a rules change, and an old widget or the watch may send a tick that is now refused or held. Given the person's [actor]
     * on a shared list, a refused tick (or an untick the rules don't allow) is null, nothing changed; a tick that waits for approval
     * and one that is allowed both tick the item, as an in-app tick does until the server's reply settles it ([tickOutcome] says
     * which, for the caller that sends it); a second tap on an item already waiting changes nothing. Without an [actor] the tap is
     * applied as it always was.
     */
    public fun apply(
        toggle: ToggleRequest,
        item: ListItem,
        list: ClearList,
        myDisplayName: String?,
        now: Instant = Instant.now(),
        actor: ItemActor? = null,
    ): Pair<ListItem, ClearList>? {
        if (parse(toggle.itemId) != item.id || parse(toggle.listId) != list.id || list.isSharedViewer) return null
        if (actor != null && refusedByRules(toggle, item, list, actor)) return null
        var sequences = item.extensionToggleSequences
        val source = toggle.sourceId
        val sequence = toggle.sourceSequence
        if (source != null && sequence != null) {
            if (source.isEmpty() || sequence <= 0 || sequence <= (sequences[source] ?: 0)) return null
            sequences = sequences + (source to sequence)
        }
        // A tick or an untick clears any cross-out, as `withChecked` does (ServicesExtensionItemMutation.swift:26-27).
        val updated =
            item.withCrossOutCleared().copy(
                isChecked = toggle.targetChecked,
                checkedAt = if (toggle.targetChecked) toggle.requestedAt else null,
                checkedBy = if (toggle.targetChecked && list.isSharedRemotely) myDisplayName else null,
                extensionToggleSequences = sequences,
            )
        return updated to list.copy(updatedAt = now)
    }
}

/** The live shopping notification's kind (iOS `ShoppingActivityAttributes.ShoppingMode`). */
public enum class ShoppingMode { SOLO, COMBINED, RECEIPT_SCAN }

/** A row the expanded notification can tick (iOS `LiveActivityItem`). */
public data class LiveItem(
    val id: String,
    val listId: String,
    val name: String,
    val emoji: String,
    val isChecked: Boolean,
    /**
     * False when this person's tap on the row would be refused (iOS `LiveActivityItem.canTick`, docs/widgets/DESIGN.md §6.1): the
     * notice then draws it as text, not an action. Null, as in an older state, reads as true.
     */
    val canTick: Boolean? = null,
) {
    val isTickable: Boolean get() = canTick != false
}

/** What's fixed when shopping starts (iOS `ShoppingActivityAttributes`). */
public data class ShoppingLiveStart(
    val listId: String,
    val listName: String,
    val listEmoji: String,
    val totalItems: Int,
    val accentColorHex: String,
    val mode: ShoppingMode,
    /**
     * The shared lists (lowercase ids) the trip shows that the person can edit: the device registers them for remote counts
     * (docs/widgets/DESIGN.md W28, W30). Empty for a solo or combined trip with none, and for a receipt scan.
     */
    val sharedListIds: List<String> = emptyList(),
) {
    /** The starts iOS's `ShoppingActivityService` makes: `solo`, `combined` and `receiptScan` (ShoppingNotice.kt). */
    public companion object
}

/** What changes as items are ticked (iOS `ShoppingActivityAttributes.ContentState`). */
public data class ShoppingLiveState(
    val checkedCount: Int,
    val currentAisle: String? = null,
    val estimatedTotal: Double? = null,
    val aisleProgress: Int? = null,
    val totalAisles: Int? = null,
    val scanItemsFound: Int? = null,
    val scanStoreName: String? = null,
    val currentAisleItems: List<LiveItem>? = null,
    val totalItems: Int? = null,
) {
    /**
     * This state after a tap with no shopping screen to recompute it: a shown
     * row flips and the count follows, clamped to 0…[total]. A row not shown
     * only moves the count when [countsUnshownItem] (it's on the single list
     * being shopped). Null when nothing changes.
     */
    public fun reflectingTap(
        itemId: String,
        listId: String,
        checked: Boolean,
        total: Int,
        countsUnshownItem: Boolean,
    ): ShoppingLiveState? {
        var items = currentAisleItems
        val index = items?.indexOfFirst { it.id == itemId && it.listId == listId } ?: -1
        if (index >= 0) {
            if (items!![index].isChecked == checked) return null
            items = items.toMutableList().also { it[index] = it[index].copy(isChecked = checked) }
        } else if (!countsUnshownItem) {
            return null
        }
        val clampedTotal = maxOf(total, 0)
        val current = checkedCount.coerceIn(0, clampedTotal)
        val count = if (checked) (if (current < clampedTotal) current + 1 else clampedTotal) else maxOf(current - 1, 0)
        return copy(checkedCount = count, currentAisleItems = items)
    }

    /** The first unticked shown row (the screen sends the aisle in route order). */
    val nextItemIndex: Int? get() = currentAisleItems?.indexOfFirst { !it.isChecked }?.takeIf { it >= 0 }

    val nextItem: LiveItem? get() = nextItemIndex?.let { currentAisleItems!![it] }

    /** Up to [limit] shown rows with their positions, moved along so the next item stays tappable. */
    public fun islandRows(limit: Int): List<Pair<Int, LiveItem>> {
        val items = currentAisleItems.orEmpty()
        val room = maxOf(limit, 0)
        val end = maxOf(minOf(items.size, room), (nextItemIndex ?: -1) + 1)
        return (maxOf(end - room, 0) until end).map { it to items[it] }
    }

    public companion object {
        /** Rows the expanded notification shows at most. */
        public const val SHOWN_ROWS: Int = 5

        /**
         * The state shopping mode pushes: progress, the basket estimate and the current aisle's first rows (iOS
         * `ShoppingLiveActivity.update`). Crossed-out rows are left out of every count and row (ViewsShoppingModeView.swift:476-480).
         */
        public fun <R : ShoppingRow> of(
            allRows: List<R>,
            currentAisle: Pair<AisleCategory, List<R>>?,
            remembered: Map<String, String> = emptyMap(),
            canTick: (R) -> Boolean = { it.liveCanTick },
        ): ShoppingLiveState {
            val rows = allRows.filter { !it.isCrossedOut }
            val currentSection = currentAisle?.let { (category, items) -> category to items.filter { !it.isCrossedOut } }
            val checked = rows.filter { it.isChecked }
            val estimate = CurrencyFormat.sum(checked.flatMap { it.basketPrices })
            return ShoppingLiveState(
                checkedCount = checked.size,
                currentAisle = currentSection?.let { (category, _) -> "${category.emoji} ${category.displayName}" },
                estimatedTotal = estimate.takeIf { it > 0 },
                aisleProgress = completedAisles(rows),
                totalAisles = rows.map { it.category }.toSet().size,
                currentAisleItems =
                    currentSection?.second?.take(SHOWN_ROWS)?.map { row ->
                        LiveItem(
                            row.liveTarget.first
                                .toString()
                                .uppercase(),
                            row.liveTarget.second
                                .toString()
                                .uppercase(),
                            row.name,
                            row.shownEmoji(remembered).orEmpty(),
                            row.isChecked,
                            canTick = if (canTick(row)) null else false,
                        )
                    },
                totalItems = rows.size,
            )
        }

        /**
         * Aisles whose every row is ticked. Crossed-out rows are left out, so they neither hold an aisle open nor make one
         * (ViewsShoppingModeView.swift:511-515).
         */
        public fun completedAisles(rows: List<ShoppingRow>): Int =
            rows
                .filter { !it.isCrossedOut }
                .groupBy { it.category }
                .values
                .count { group -> group.all { it.isChecked } }
    }
}

/** What the live shopping notification shows (iOS `ShoppingActivityPresentation`). */
public class ShoppingPresentation(
    start: ShoppingLiveStart,
    state: ShoppingLiveState,
) {
    /** A combined session can change size, so the live total wins over the count at start. */
    public val total: Int = maxOf(state.totalItems ?: start.totalItems, 0)
    public val collected: Int = state.checkedCount.coerceIn(0, total)
    public val nextItem: LiveItem? = state.nextItem
    private val listName = start.listName
    private val listEmoji = start.listEmoji

    public val isComplete: Boolean get() = total > 0 && collected == total
    public val fraction: Double get() = if (total > 0) collected.toDouble() / total else 0.0
    public val countText: String get() = "$collected/$total"

    /** The next item's emoji, ✅ once everything is collected, else the list's. */
    public val emoji: String get() = nextItem?.emoji?.trim()?.ifEmpty { null } ?: if (isComplete) "✅" else listEmoji

    public val title: String get() = nextItem?.name ?: if (isComplete) "All collected" else listName

    public val headline: String get() = if (nextItem == null) title else "Next: $title"

    public val accessibilityLabel: String
        get() {
            val progress = "$collected of $total collected"
            nextItem?.let { return "Next item: ${it.name}, $progress" }
            return if (isComplete) (if (total == 1) "All 1 item collected" else "All $total items collected") else "$listName, $progress"
        }
}
