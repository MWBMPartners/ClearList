package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID

/** A store's aisle order set by hand (iOS `StoreLayout`). */
public data class StoreLayout(
    val storeName: String,
    val aisleOrder: List<AisleCategory> = AisleCategory.defaultAisleOrder,
)

/** One trip's aisle check-off sequence at a store (iOS `ShoppingPathRecord`). */
public data class ShoppingPath(
    val storeName: String,
    val categorySequence: List<String>,
    val itemCount: Int,
    val recordedAt: Instant,
)

/** A store's route learned from trips (iOS `LearnedStoreLayout`); [confidence] is how consistent the trips were. */
public data class LearnedStoreLayout(
    val storeName: String,
    val learnedOrder: List<String>,
    val confidence: Double,
    val tripCount: Int,
    val lastUpdatedAt: Instant,
) {
    val aisleOrder: List<AisleCategory> get() = learnedOrder.mapNotNull { AisleCategory.fromRaw(it) }
}

/**
 * Learns the user's route through a store from the order aisles are ticked
 * off across trips (iOS `AisleMemoryService`): pairwise majority voting, then
 * a topological sort that breaks ties by the default aisle order.
 */
public object AisleMemory {
    /** Trips needed before a route is learned. */
    public const val MINIMUM_TRIPS: Int = 3

    /** How consistent a route must be before lists sort by it. */
    public const val CONFIDENCE_THRESHOLD: Double = 0.6

    /** Only the most recent trips count, so the route follows a changed store. */
    public const val TRIPS_KEPT: Int = 20

    public fun normalize(storeName: String): String = storeName.trim().lowercase()

    /** The record a finished trip leaves, or null without a store name or with fewer than two aisles. Repeats in a row collapse. */
    public fun path(
        storeName: String,
        categorySequence: List<String>,
        itemCount: Int,
        recordedAt: Instant = Instant.now(),
    ): ShoppingPath? {
        val normalized = normalize(storeName)
        if (normalized.isEmpty() || categorySequence.size < 2) return null
        val deduped =
            categorySequence.fold(mutableListOf<String>()) { acc, category ->
                acc.apply {
                    if (lastOrNull() !=
                        category
                    ) {
                        add(category)
                    }
                }
            }
        return ShoppingPath(normalized, deduped, itemCount, recordedAt)
    }

    /** The records a store keeps after a new one: the newest [TRIPS_KEPT]. */
    public fun prune(records: List<ShoppingPath>): List<ShoppingPath> = records.sortedByDescending { it.recordedAt }.take(TRIPS_KEPT)

    /**
     * The route the store's most recent trips agree on, or null before
     * [MINIMUM_TRIPS]. Aisles never visited follow in the default order.
     */
    public fun learn(
        storeName: String,
        records: List<ShoppingPath>,
        now: Instant = Instant.now(),
    ): LearnedStoreLayout? {
        val normalized = normalize(storeName)
        val recent = prune(records.filter { it.storeName == normalized })
        if (recent.size < MINIMUM_TRIPS) return null
        val allCategories = recent.flatMap { it.categorySequence }.distinct()

        // How often A came before B within a trip.
        val pairCount = HashMap<Pair<String, String>, Int>()
        for (record in recent) {
            val seq = record.categorySequence
            for (i in seq.indices) {
                for (j in i + 1 until seq.size) {
                    if (seq[i] != seq[j]) pairCount.merge(seq[i] to seq[j], 1, Int::plus)
                }
            }
        }

        // A → B where A usually comes first; an even split counts at half strength.
        data class Edge(
            val from: String,
            val to: String,
            val strength: Double,
        )
        val edges = mutableListOf<Edge>()
        for (a in allCategories) {
            for (b in allCategories) {
                if (a >= b) continue
                val ab = pairCount[a to b] ?: 0
                val ba = pairCount[b to a] ?: 0
                val total = ab + ba
                if (total == 0) continue
                val abStrength = ab.toDouble() / total
                val baStrength = ba.toDouble() / total
                edges +=
                    when {
                        abStrength > 0.5 -> Edge(a, b, abStrength)
                        baStrength > 0.5 -> Edge(b, a, baStrength)
                        else -> Edge(a, b, 0.5)
                    }
            }
        }
        val confidence = if (edges.isEmpty()) 0.0 else edges.sumOf { it.strength } / edges.size

        // Kahn's algorithm; ties break by the default aisle order so the result is stable.
        val defaultRank = AisleCategory.defaultAisleOrder.withIndex().associate { it.value.raw to it.index }
        val byDefault = compareBy<String> { defaultRank[it] ?: Int.MAX_VALUE }
        val inDegree = allCategories.associateWith { 0 }.toMutableMap()
        val adjacency = allCategories.associateWith { mutableListOf<String>() }
        for (edge in edges) {
            adjacency.getValue(edge.from) += edge.to
            inDegree[edge.to] = inDegree.getValue(edge.to) + 1
        }
        val queue = allCategories.filter { inDegree[it] == 0 }.sortedWith(byDefault).toMutableList()
        val order = mutableListOf<String>()
        while (queue.isNotEmpty()) {
            val node = queue.removeAt(0)
            order += node
            for (next in adjacency.getValue(node)) {
                inDegree[next] = inDegree.getValue(next) - 1
                if (inDegree[next] == 0) {
                    queue += next
                    queue.sortWith(byDefault)
                }
            }
        }
        // A cycle (rare) leaves nodes behind: they follow in default order.
        order += allCategories.filter { it !in order }.sortedWith(byDefault)
        AisleCategory.defaultAisleOrder
            .map { it.raw }
            .filter { it !in order }
            .forEach { order += it }
        return LearnedStoreLayout(normalized, order, confidence, recent.size, now)
    }
}

/** How shopping mode orders aisles and rows (iOS `ShoppingItemOrdering`). */
public object ShoppingItemOrdering {
    /** A manual store layout first, then a confident learned route, then the default aisle order. */
    public fun preferredOrder(
        storeLayout: StoreLayout?,
        learned: LearnedStoreLayout?,
    ): List<AisleCategory> {
        if (storeLayout != null && storeLayout.aisleOrder.isNotEmpty()) return storeLayout.aisleOrder
        confidentRoute(learned)?.let { return it.aisleOrder }
        return AisleCategory.defaultAisleOrder
    }

    /** The learned route when it's confident enough to sort by. */
    public fun confidentRoute(learned: LearnedStoreLayout?): LearnedStoreLayout? =
        learned?.takeIf { it.confidence >= AisleMemory.CONFIDENCE_THRESHOLD && it.aisleOrder.isNotEmpty() }

    /** Unchecked rows, plus rows still flashing after a check-off. Crossed-out rows stay (dimmed, still swipeable to collect). */
    public fun visibleItems(
        items: List<ListItem>,
        recentlyChecked: Set<UUID>,
    ): List<ListItem> = items.filter { !it.isChecked || it.id in recentlyChecked }

    /**
     * Visible rows grouped by aisle in route order. Rows in [recentlyChecked]
     * stay on screen while they flash; the ongoing notification passes none, so
     * it moves on to the next aisle at once.
     */
    public fun sections(
        items: List<ListItem>,
        recentlyChecked: Set<UUID>,
        preferred: List<AisleCategory>,
        comparator: Comparator<ListItem>? = null,
    ): List<ItemSection> {
        val grouped = visibleItems(items, recentlyChecked).groupBy { it.category }
        return ListDetail.categories(preferred, grouped.keys).mapNotNull { category ->
            val rows = grouped[category]?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            ItemSection(category, comparator?.let { rows.sortedWith(it) } ?: rows)
        }
    }

    /**
     * Aisles with every row collected (the ongoing notification's progress). Crossed-out rows are left out, so they
     * neither hold an aisle open nor make one (ViewsShoppingModeView.swift:511-515).
     */
    public fun completedAisles(items: List<ListItem>): Int =
        items
            .filter { !it.isCrossedOut }
            .groupBy { it.category }
            .values
            .count { rows -> rows.all { it.isChecked } }

    /**
     * The shopper's own swipe collected the last row still to get (F3 §17; iOS `ShoppingItemOrdering.collectedTheLast`): the
     * row was still to get before it ([wasToGet]: not crossed out), and none of [rows] (what shopping mode shows, as they are
     * after the swipe) is now. Shopping mode then opens its summary at once, as Done Shopping does. A collaborator's tick
     * never comes through a swipe, so it never opens it.
     */
    public fun collectedTheLast(
        wasToGet: Boolean,
        rows: List<ShoppingRow>,
    ): Boolean = wasToGet && rows.none { !it.isChecked && !it.isCrossedOut }
}

/** What finishing a shop does to one permanent list: a dated archive of what was bought, and the live list cleared. */
public data class TripArchive(
    val archive: ClearList,
    val archivedItems: List<ListItem>,
    /** Collected items to delete from the live list (shared lists send each delete first). */
    val clearedItemIds: List<UUID>,
    /** The live list after clearing: no completion date, freshly updated. */
    val updatedList: ClearList,
)

/**
 * A permanent list's shop-and-refill cycle (iOS `PermanentListCycle`): keep a
 * dated copy of what was bought in the archive, then clear those items.
 */
public object PermanentListCycle {
    /** No trip is still in progress once the last check-off is this old. */
    public const val TRIP_ENDED_AFTER_SECONDS: Long = 12 * 60 * 60

    /** The archive and clearing for a finished trip, or null when nothing was collected. */
    public fun archiveTripAndClear(
        list: ClearList,
        items: List<ListItem>,
        date: Instant,
        backupScope: String,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        now: Instant = Instant.now(),
    ): TripArchive? {
        val checked = items.filter { it.isChecked }
        if (checked.isEmpty()) return null
        val day =
            DateTimeFormatter
                .ofLocalizedDate(FormatStyle.MEDIUM)
                .withLocale(locale)
                .withZone(zone)
                .format(date)
        val archive =
            ClearList(
                name = "${list.name} · $day",
                listType = list.listType,
                emoji = list.emoji,
                accentColorHex = list.accentColorHex,
                isArchived = true,
                archiveReason = "Completed",
                backupAccountScope = backupScope,
                createdAt = now,
                updatedAt = now,
            )
        return TripArchive(
            archive = archive,
            archivedItems = checked.map { copyOf(it, keepChecked = true, now = now) },
            clearedItemIds = checked.map { it.id },
            updatedList = list.copy(completedAt = null, updatedAt = now),
        )
    }

    /**
     * The automatic tidy-up of a permanent list shopped without pressing Finish:
     * once the last check-off is over 12 hours old, archive and clear as Finish
     * would. Shared lists are left alone (clearing them clears them for every
     * member). Check-offs without a time count as long over.
     */
    public fun archiveEndedTrip(
        list: ClearList,
        items: List<ListItem>,
        now: Instant,
        backupScope: String,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): TripArchive? {
        // A project's ticked tasks are its progress: never cleared by itself.
        if (!list.isPermanent || list.isArchived || list.isTemplate || list.isSharedRemotely || list.isProject) return null
        val checkOffs = items.filter { it.isChecked }.map { it.checkedAt }
        if (checkOffs.isEmpty()) return null
        val last = checkOffs.maxOfOrNull { it ?: Instant.MIN } ?: return null
        if (last != Instant.MIN && Duration.between(last, now) <= Duration.ofSeconds(TRIP_ENDED_AFTER_SECONDS)) return null
        return archiveTripAndClear(list, items, if (last == Instant.MIN) now else last, backupScope, zone, locale, now)
    }

    /** A copy for an archive or template (iOS `ListTemplates.copy`): a new id; checked state only when kept; who does what kept. */
    public fun copyOf(
        item: ListItem,
        keepChecked: Boolean = false,
        now: Instant = Instant.now(),
    ): ListItem {
        val checked = keepChecked && item.isChecked
        return ListItem(
            name = item.name,
            emoji = item.emoji,
            quantity = item.quantity,
            unit = item.unit,
            category = item.category,
            isChecked = checked,
            checkedAt = if (checked) item.checkedAt else null,
            checkedBy = if (checked) item.checkedBy else null,
            notes = item.notes,
            estimatedPrice = item.estimatedPrice,
            isRecurring = item.isRecurring,
            recurringInterval = item.recurringInterval,
            recipeSource = item.recipeSource,
            sortOrder = item.sortOrder,
            assignedTo = item.assignedTo,
            assignedToUserId = item.assignedToUserId,
            // Templates, archives and account copies keep the item's web page (ModelsList.swift:622-623).
            link = item.link,
            // With its starting price: the same link, so the same key (M9e §2.3; iOS `ListTemplates.copy(of:)`, ModelsList.swift).
            linkPrice = item.linkPrice,
            // And a plan's fields (M5: `TripTreeEdits.movePlan`; null on every plain list's items; ModelsList.swift:629-638).
            startAt = item.startAt,
            endAt = item.endAt,
            durationMinutes = item.durationMinutes,
            dayDate = item.dayDate,
            place = item.place,
            bookingRef = item.bookingRef,
            costMinor = item.costMinor,
            currency = item.currency,
            travelModeToNext = item.travelModeToNext,
            // And its meal, or what a meal plan put there (V2).
            mealJson = item.mealJson,
            mealShoppingJson = item.mealShoppingJson,
            // And what a booking needs besides its reference (V2).
            cancelByText = item.cancelByText,
            // And its details (V2), a newer version's included.
            factsJson = item.factsJson,
            bookingSaidJson = item.bookingSaidJson,
            createdAt = now,
        )
    }
}

/** What Finish does after a shop (iOS `ShoppingTrip.finish`), so the app can apply it. */
public object ShoppingTrip {
    /** The store a list's aisle memory is recorded under: its layout's store, else the list's name. */
    public fun storeName(
        list: ClearList,
        storeLayout: StoreLayout?,
    ): String = storeLayout?.storeName ?: list.name

    /** The trip's path for the primary list's store: only for a grocery list with at least two aisles ticked. */
    public fun pathToRecord(
        primary: ClearList?,
        storeLayout: StoreLayout?,
        checkOffSequence: List<AisleCategory>,
        itemCount: Int,
        now: Instant = Instant.now(),
    ): ShoppingPath? {
        if (primary == null || primary.listType != ListType.GROCERY || checkOffSequence.size < 2) return null
        return AisleMemory.path(storeName(primary, storeLayout), checkOffSequence.map { it.raw }, itemCount, now)
    }

    /** Which of the trip's lists are archived and cleared: permanent ones this user can edit. */
    public fun listsToArchive(lists: List<ClearList>): List<ClearList> = lists.filter { it.isPermanent && !it.isSharedViewer }
}
