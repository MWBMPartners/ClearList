package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.catalog.ItemEmoji
import com.mwbm.clearlist.core.common.QuantityFormat
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

/**
 * One item as the home-screen widget shows it (iOS `WidgetItemSnapshot`, UtilitiesAppGroup.swift:541-563): the emoji
 * a person chose ("" for none), the amount within the server's bounds, and whether it's collected.
 */
public data class WidgetItemSnapshot(
    val id: String,
    val name: String,
    val emoji: String,
    val quantity: Double,
    val unit: String,
    val isChecked: Boolean,
    val category: String? = null,
    /** A tick waiting for an admin's approval (docs/groups/DESIGN.md D40): the item shows unticked, with a clock where the row has room. */
    val isPending: Boolean = false,
    /**
     * What a tap does now (docs/widgets/DESIGN.md W10, snapshot v2): "allowed", "pending" or "refused", worked out by the app with the
     * List Rules ([ItemRules.widgetTick]). Null is "not offered" (iOS `tick`).
     */
    val tick: String? = null,
    /** The waiting tick is the person's own (encoded only when true). */
    val pendingMine: Boolean? = null,
    /** Who ticked, only for an admin or the ticker (W12). */
    val pendingBy: String? = null,
    val pendingAt: Instant? = null,
    /** Who added it, on a shared list, when it wasn't the person (a display name). */
    val addedBy: String? = null,
    /** Who it's for (a display name). */
    val assignee: String? = null,
    /** Given to the person (encoded only when true). */
    val assignedToMe: Boolean? = null,
    /** The item this row shows, when it is one shown in several lists ([SameItem]). */
    val sameItem: String? = null,
    val dueAt: Instant? = null,
    /** The item's drawing where it has no emoji ([ItemIconLibrary.drawing]). */
    val drawing: String? = null,
) {
    /** "" for one of something, else "2 kg" (iOS `quantityText`). */
    public fun quantityText(locale: Locale = Locale.getDefault()): String = QuantityFormat.text(quantity, unit, locale)
}

/**
 * A list as the home-screen widget shows it (iOS `WidgetListSnapshot`, UtilitiesAppGroup.swift:473-539, which the app
 * writes to its App Group for the widget extension). Android's widget runs in the app's process and reads the lists
 * straight from Room ([WidgetSnapshots.of]); this is what it draws from. [eventDate] is ClearList PR #3's
 * (`git diff main origin/claude/trusting-carson-0rj9kp -- ios/Clearlist/UtilitiesAppGroup.swift`): the widget counts
 * down to the list's event.
 */
public data class WidgetListSnapshot(
    val id: String,
    val name: String,
    val emoji: String,
    val accentColorHex: String,
    val isPinned: Boolean,
    val budget: Double? = null,
    val estimatedSpend: Double? = null,
    val eventDate: Instant? = null,
    val items: List<WidgetItemSnapshot>,
    val accountScope: String? = null,
    val isReadOnly: Boolean? = null,
    /** The group the list is in ("in {group}" under its name in the list picker, D40); null outside one, and in older snapshots. */
    val groupName: String? = null,
    /** The group's id, lowercase; only with [groupName] (docs/widgets/DESIGN.md W13). */
    val groupId: String? = null,
    /** [ListType.raw]. */
    val listType: String? = null,
    /** `isSharedRemotely`. */
    val isShared: Boolean? = null,
    /** The person may add here (W10); null is "not offered", so no "+". */
    val canAdd: Boolean? = null,
    /** The person reviews ticks here (`ItemRules.canReview`); personal lists: true. */
    val isAdmin: Boolean? = null,
    /** Shared, with "Members' ticks need approval" on. */
    val needsApproval: Boolean? = null,
    /** A project; set only when true. Widgets, shortcuts and the watch never choose one by themselves. */
    val isProject: Boolean? = null,
) {
    /** A list whose items can be ticked from the widget; a snapshot that doesn't say can't (iOS `allowsChanges`). */
    val allowsChanges: Boolean get() = isReadOnly == false

    val checkedCount: Int get() = items.count { it.isChecked }
    val totalCount: Int get() = items.size

    /** 0…1, 0 for an empty list. */
    val progress: Double get() = if (totalCount > 0) checkedCount.toDouble() / totalCount else 0.0

    /** Estimated spend over the budget; null without a positive finite budget and a finite spend (iOS `budgetUsageRatio`). */
    val budgetUsageRatio: Double? get() {
        val budget = budget?.takeIf { it > 0 && it.isFinite() } ?: return null
        val spend = estimatedSpend?.takeIf { it.isFinite() } ?: return null
        return (spend / budget).takeIf { it.isFinite() }
    }

    public companion object {
        /**
         * The list the widget shows when none is chosen (iOS `primary(in:groceryID:writable:)`): the app's grocery
         * list, else the first pinned list, else the first. [writable] skips lists the user can't change.
         */
        public fun primary(
            snapshots: List<WidgetListSnapshot>,
            groceryId: String?,
            writable: Boolean = false,
        ): WidgetListSnapshot? {
            val candidates = if (writable) snapshots.filter { it.allowsChanges } else snapshots
            val others = candidates.filter { it.isProject != true }
            return candidates.firstOrNull { groceryId != null && it.id.equals(groceryId, ignoreCase = true) }
                ?: others.firstOrNull { it.isPinned }
                ?: others.firstOrNull()
        }

        /**
         * The widget's own sample (iOS `sampleData`, UtilitiesAppGroup.swift:702-722): its preview in the widget picker, once the
         * widget has given its items their pictures. It offers everything (`canAdd`, and `tick` "allowed" on every row), as a
         * personal list does.
         */
        public val SAMPLE: WidgetListSnapshot =
            WidgetListSnapshot(
                id = "preview",
                name = "Groceries",
                emoji = "🛒",
                accentColorHex = "#34C759",
                isPinned = true,
                items =
                    listOf(
                        WidgetItemSnapshot("1", "Milk", "", 2.0, "L", isChecked = false, category = "dairy"),
                        WidgetItemSnapshot("2", "Eggs", "", 12.0, "each", isChecked = true, category = "dairy"),
                        WidgetItemSnapshot("3", "Broccoli", "", 1.0, "each", isChecked = false, category = "produce"),
                        WidgetItemSnapshot("4", "Cheddar", "", 200.0, "g", isChecked = false, category = "dairy"),
                        WidgetItemSnapshot("5", "Sourdough", "", 1.0, "each", isChecked = true, category = "bakery"),
                        WidgetItemSnapshot("6", "Orange Juice", "", 1.0, "L", isChecked = false, category = "beverages"),
                        WidgetItemSnapshot("7", "Pasta", "", 500.0, "g", isChecked = false, category = "cannedPantry"),
                        WidgetItemSnapshot("8", "Tomatoes", "", 4.0, "each", isChecked = false, category = "produce"),
                    ),
            ).let { sample ->
                sample.copy(
                    items = sample.items.map { it.copy(tick = ItemRules.TICK_ALLOWED) },
                    canAdd = true,
                    isAdmin = true,
                    isShared = false,
                    needsApproval = false,
                    listType = ListType.GROCERY.raw,
                )
            }
    }
}

/** What the widget reads: every list it can show and the app's grocery list (iOS `readWidgetData`, `readGroceryListID`). */
public data class WidgetData(
    val lists: List<WidgetListSnapshot>,
    /** The primary grocery list's id, "" when the primary writable list isn't a grocery list. */
    val groceryId: String,
) {
    /** The chosen list; when none is chosen, or it was deleted or archived, the primary list (iOS `resolveList`). */
    public fun resolve(configuredId: String?): WidgetListSnapshot? =
        lists.firstOrNull { configuredId != null && it.id.equals(configuredId, ignoreCase = true) }
            ?: WidgetListSnapshot.primary(lists, groceryId)

    public companion object {
        public val EMPTY: WidgetData = WidgetData(emptyList(), "")
    }
}

/** The app's lists as the widget sees them (iOS `ContentView.syncListsToAppGroup`, ContentView.swift). */
public object WidgetSnapshots {
    /**
     * [lists] are the account's open lists in Home's order (neither archived nor templates, iOS `activeLists`), with
     * [items] by list. Amounts are kept within the server's bounds and an item shows only an emoji someone chose
     * ([remembered], iOS `ItemEmoji.shown`). [nativeGroceryListId] is `clearlist.nativeGroceryListID`. Crossed-out items
     * are left out (decision D3), so the widget, the watch and the intents ignore them with no change to the snapshot
     * format (iOS `ContentView.widgetSnapshots`, ServicesCompanionInbox.swift).
     *
     * Snapshot v2 (docs/widgets/DESIGN.md §4.2, W10, W13): the app works out what the person may do with the List Rules, and the
     * widget only reads it. [actor] is who the person is on a list ([ItemActor], as the list screen gets it); [me] is their account
     * id. A group's name and id go only to a list whose group root this account can read (W13).
     */
    public fun of(
        lists: List<ClearList>,
        items: Map<ListKey, List<ListItem>>,
        remembered: Map<String, String>,
        accountScope: String,
        nativeGroceryListId: String,
        actor: ((ClearList) -> ItemActor)? = null,
        me: String? = null,
        drawing: (String, AisleCategory, ListType) -> String? = { _, _, _ -> null },
        pictures: Boolean = true,
    ): WidgetData =
        build(
            lists.filter { !it.isGroup },
            items,
            remembered,
            accountScope,
            nativeGroceryListId,
            GroupLogic.folders(visibleGroups(lists, accountScope)),
            actor ?: { list -> listActor(list, me?.lowercase()) },
            me?.lowercase(),
            drawing,
            pictures,
        )

    /**
     * Who the person is on [list] when the members state isn't known (iOS `ClearList.itemActor(isAdmin: false, userID:)`): the owner of
     * a list that isn't shared, else their share role, and an admin only as the owner.
     */
    public fun listActor(
        list: ClearList,
        me: String?,
    ): ItemActor {
        if (!list.isSharedRemotely) return ItemActor.owner(me)
        val role = list.shareRole ?: ShareRole.EDITOR
        return ItemActor(me, role, isAdmin = role == ShareRole.OWNER)
    }

    /** The group roots the account can read, live and not archived (W13; iOS `ContentView.visibleGroups`). */
    public fun visibleGroups(
        lists: List<ClearList>,
        accountScope: String,
    ): List<ClearList> = lists.filter { it.isGroup && !it.isArchived && it.isVisible(accountScope) }

    /**
     * The Group widget's groups with their lists, in Home order (W9, W13; iOS `ContentView.widgetGroups`): each group's
     * visible lists that the widget reads, in the order [data] holds them.
     */
    public fun groups(
        roots: List<ClearList>,
        data: WidgetData,
    ): List<WidgetGroupSnapshot> {
        val known = data.lists.map { it.id }.toSet()
        return roots.map { root ->
            val id = root.id.toString()
            WidgetGroupSnapshot(
                id = id,
                name = root.name,
                emoji = root.emoji,
                accentColorHex = root.accentColorHex,
                listIDs =
                    data.lists
                        .filter { it.groupId == id }
                        .map { it.id }
                        .filter { it in known },
            )
        }
    }

    // A group root holds no items (D4): the pickers, the widget and the watch leave it out (docs/groups/DESIGN.md D40).
    private fun build(
        lists: List<ClearList>,
        items: Map<ListKey, List<ListItem>>,
        remembered: Map<String, String>,
        accountScope: String,
        nativeGroceryListId: String,
        folders: Map<UUID, ClearList>,
        actorOf: (ClearList) -> ItemActor,
        me: String?,
        drawingOf: (String, AisleCategory, ListType) -> String?,
        pictures: Boolean,
    ): WidgetData {
        val priced = SameItem.withItemAmounts(items)
        val snapshots =
            lists.map { list ->
                val listItems = items[list.key].orEmpty()
                val who = actorOf(list)
                val rules = list.rules
                val isAdmin = ItemRules.canReview(who)
                val folder = folders[GroupLogic.folderOf(list, folders)]
                WidgetListSnapshot(
                    id = list.id.toString(),
                    name = list.name,
                    emoji = list.emoji,
                    accentColorHex = list.accentColorHex,
                    isPinned = list.isPinned,
                    budget = ServerBounds.amount(list.budget),
                    estimatedSpend = ServerBounds.amount(ListStats(priced[list.key].orEmpty(), list.budget).estimatedTotal),
                    eventDate = list.eventDate,
                    items =
                        ListDetail.orderedItems(listItems).filter { !it.isCrossedOut }.map { item ->
                            val pending = item.isTickPending
                            val mine = pending && me != null && item.tickPendingBy?.lowercase() == me
                            val emoji = if (pictures) ItemEmoji.shown(item.emoji, item.name, remembered) else null
                            WidgetItemSnapshot(
                                id = item.id.toString(),
                                sameItem = item.sameItemId?.toString(),
                                name = item.name,
                                emoji = emoji.orEmpty(),
                                drawing = if (pictures && emoji == null) drawingOf(item.name, item.category, list.listType) else null,
                                quantity = ServerBounds.quantity(item.quantity),
                                unit = item.unit,
                                isChecked = item.isChecked,
                                category = item.category.raw,
                                isPending = pending,
                                // What a tap does now (W10): the tick outcome on an unticked item, canUntick on a ticked one.
                                tick = ItemRules.widgetTick(item, who, rules),
                                pendingMine = if (mine) true else null,
                                // The ticker's name goes only to an admin or to the ticker (W12).
                                pendingBy =
                                    item.tickPendingName
                                        ?.takeIf { pending && (isAdmin || mine) }
                                        ?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) },
                                pendingAt = if (pending) item.tickPendingAt else null,
                                // The adder, on a shared list, when known to be someone else: an unknown author stays unnamed.
                                addedBy =
                                    item.addedBy
                                        ?.takeIf { list.isSharedRemotely && it.isNotEmpty() }
                                        ?.takeIf { item.addedByUserId.let { author -> author != null && author.lowercase() != me } }
                                        ?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) },
                                assignee =
                                    item.assignedTo
                                        ?.takeIf { it.isNotEmpty() }
                                        ?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) },
                                assignedToMe = if (me != null && item.assignedToUserId?.lowercase() == me) true else null,
                                dueAt = item.dueDate,
                            )
                        },
                    accountScope = accountScope,
                    isReadOnly = list.isSharedViewer,
                    groupName = folder?.name,
                    groupId = folder?.id?.toString(),
                    listType = list.listType.raw,
                    isShared = list.isSharedRemotely,
                    canAdd = ItemRules.canAdd(who, rules),
                    isAdmin = isAdmin,
                    needsApproval = list.isSharedRemotely && rules.tickApproval,
                    isProject = if (list.isProject) true else null,
                )
            }
        // The grocery list Siri, the widget and the Watch use: the primary writable list when it's a grocery list.
        val primary = RecipeImport.primaryWritableList(lists, nativeGroceryListId)
        val groceryId =
            primary
                ?.takeIf { it.listType == ListType.GROCERY }
                ?.id
                ?.toString()
                .orEmpty()
        return WidgetData(snapshots, groceryId)
    }
}

/**
 * The list's event in the medium and large widgets (ClearList PR #3's `WidgetEventCountdown`, ClearlistWidgetViews.swift
 * on `origin/claude/trusting-carson-0rj9kp`): `timer` and the time to go, a ticking timer in the final day, then
 * `party.popper.fill` "It's time!" for the hour after ([EventPhase]); nothing once that's over.
 */
public sealed interface WidgetCountdown {
    /** More than a day to go: iOS's relative date text ([relative]), redrawn as it changes ([WidgetContent.nextRedraw]). */
    public data class Relative(
        val text: String,
    ) : WidgetCountdown

    /** The final day: a timer counting down to [until] (iOS `Text(timerInterval:countsDown:)`; Android's Chronometer). */
    public data class Timer(
        val until: Instant,
    ) : WidgetCountdown

    /** The event is here: "It's time!". */
    public data object ItsTime : WidgetCountdown

    public companion object {
        /** The final day, when the timer ticks. */
        public val FINAL_DAY: Duration = Duration.ofDays(1)

        /** The countdown for [eventDate] at [now], or null without an event or once its hour of "It's time!" is over. */
        public fun of(
            eventDate: Instant?,
            now: Instant,
            zone: ZoneId = ZoneId.systemDefault(),
        ): WidgetCountdown? {
            eventDate ?: return null
            return when (EventPhase.of(eventDate, now)) {
                EventPhase.UPCOMING ->
                    if (Duration.between(now, eventDate) <= FINAL_DAY) Timer(eventDate) else Relative(RelativeText.of(eventDate, now, zone))
                EventPhase.CELEBRATING -> ItsTime
                EventPhase.OVER -> null
            }
        }

        /**
         * When the countdown changes shape (iOS `ClearlistProvider.eventBoundaries`): into its final day, at the event
         * and when the celebration ends; only those after [now].
         */
        public fun boundaries(
            eventDate: Instant?,
            now: Instant,
        ): List<Instant> {
            eventDate ?: return emptyList()
            return listOf(eventDate - FINAL_DAY, eventDate, eventDate + EventPhase.celebrationWindow).filter { it > now }
        }
    }
}

/**
 * iOS `Text(date, style: .relative)` for a date ahead, as the countdown row shows it a day or more out (measured on the
 * iOS 26.5 simulator, docs/ios-reference/widget/widget-texts-*): the two largest units from the first that isn't zero,
 * a zero second one left out, each whole ("1 day, 23 hrs" until the 23rd hour has gone), in the short English units
 * ("1 day", "2 days", "1 hr", "14 hrs", "1 mth", "1 yr"; minutes and seconds the same either way, "30 min", "45 sec",
 * as Settings ▸ Store Locations' last visits show them, docs/ios-reference/stores/stores-*); weeks are never used
 * ("13 days, 5 hrs"). Years, months and days are calendar ones, counted back from the date: 45 days after 30 October is
 * "1 mth, 15 days" (14 December back a month is 14 November). The app's words are English, as iOS's are.
 */
public object RelativeText {
    private val units =
        listOf("yr" to "yrs", "mth" to "mths", "day" to "days", "hr" to "hrs", "min" to "min", "sec" to "sec")

    public fun of(
        date: Instant,
        now: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val counts = components(date, now, zone).counts
        val first = counts.indexOfFirst { it > 0 }
        if (first < 0) return "0 sec"
        return (first..minOf(first + 1, counts.lastIndex))
            .filter { counts[it] > 0 }
            .joinToString(", ") { index ->
                val (one, many) = units[index]
                "${counts[index]} ${if (counts[index] == 1L) one else many}"
            }
    }

    /**
     * A moment after [now] by which the text for [date] has read differently, at most an hour on: the next whole hour
     * of the time left within its day (the smallest unit the text shows a day or more out).
     */
    public fun nextChange(
        date: Instant,
        now: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Instant? {
        if (date <= now) return null
        val parts = components(date, now, zone)
        val hours = Duration.between(now, parts.dayStart).toHours()
        return parts.dayStart
            .minus(Duration.ofHours(hours))
            .plusSeconds(1)
            .takeIf { it > now }
    }

    private class Components(
        val counts: List<Long>,
        /** [date] less the whole years, months and days counted. */
        val dayStart: Instant,
    )

    private fun components(
        date: Instant,
        now: Instant,
        zone: ZoneId,
    ): Components {
        val target = now.atZone(zone)
        var cursor = date.atZone(zone)
        val years = largest { cursor.minusYears(it) >= target }
        cursor = cursor.minusYears(years)
        val months = largest { cursor.minusMonths(it) >= target }
        cursor = cursor.minusMonths(months)
        val days = largest { cursor.minusDays(it) >= target }
        cursor = cursor.minusDays(days)
        val rest = Duration.between(target, cursor).seconds.coerceAtLeast(0)
        return Components(listOf(years, months, days, rest / 3_600, rest % 3_600 / 60, rest % 60), cursor.toInstant())
    }

    /** The largest count for which [fits] holds (it holds for 0). */
    private inline fun largest(fits: (Long) -> Boolean): Long {
        var count = 0L
        while (fits(count + 1)) count++
        return count
    }
}

/** How the widget's ring, the small widget's, is coloured (iOS `ringColor`). */
public enum class WidgetRingColor {
    /** The list's own colour. */
    ACCENT,

    /** From 80% of the budget. */
    ORANGE,

    /** Over the budget. */
    RED,
}

/** One item's row in the medium and large widgets. */
public data class WidgetRow(
    val listId: String,
    val accountScope: String,
    val item: WidgetItemSnapshot,
    val quantityText: String,
) {
    /** Whether a tap on the row's checkbox is offered: its `tick` says a tap does something (docs/widgets/DESIGN.md W10, W16). */
    val tapIsOffered: Boolean get() = ListWidgetModel.tapIsOffered(item)

    /** What the row's leading glyph shows (iOS `rowState`): waiting, ticked, a tap that does something, or a row the person can't change. */
    val state: WidgetRowState
        get() =
            when {
                item.isPending -> WidgetRowState.PENDING
                item.isChecked -> WidgetRowState.TICKED
                tapIsOffered -> WidgetRowState.UNTICKED
                else -> WidgetRowState.REFUSED
            }

    /** The assignee chip, then the adder chip. */
    val chips: List<String> get() = ListWidgetModel.chips(item)
}

/** A row's leading glyph (iOS `WidgetCheckbox.State`). */
public enum class WidgetRowState { UNTICKED, TICKED, PENDING, REFUSED }

/**
 * What each size of the widget shows for a list (iOS `SmallWidgetView`, `MediumWidgetView`, `LargeWidgetView`, as docs/widgets/DESIGN.md
 * §5.1 has them): the rows are [ListWidgetModel.rows], unticked first (pending included) then ticked ones, and the count is
 * [ListWidgetModel.leftText].
 */
public sealed interface WidgetContent {
    public val snapshot: WidgetListSnapshot

    /** The list's link, which a tap anywhere but a large widget's row opens (iOS `listURL`). */
    public val link: String get() = "clearlist://list?id=${snapshot.id}"

    /** Items still to get; a pending tick counts as left (W12). */
    public val left: Int get() = ListWidgetModel.left(snapshot)

    /** "5 left", or "Done" with nothing left. */
    public val leftText: String get() = ListWidgetModel.leftText(left)

    /** `clearlist://add?list=`, the "+" button's link (W20, W21). */
    public val addLink: String get() = "clearlist://add?list=${snapshot.id.lowercase()}"

    /** "+" shows only where the person can add (W20). */
    public val offersAdd: Boolean get() = snapshot.canAdd == true

    /**
     * Small: the ring (the budget when the list has one, else check-off progress) with the count left or the budget percentage, then
     * the emoji and name.
     */
    public data class Small(
        override val snapshot: WidgetListSnapshot,
        /** 0…1. */
        val ring: Double,
        val ringColor: WidgetRingColor,
        /** "85%" of the budget, or null for the count. */
        val budgetPercent: String?,
    ) : WidgetContent {
        /** A list with no items says where to add them. */
        val isEmpty: Boolean get() = snapshot.items.isEmpty()

        /** Everything is ticked: a check and "Done". */
        val isDone: Boolean get() = !isEmpty && left == 0
    }

    /** Medium: the name, the ring with "5 left" and "+", the countdown, up to four rows (three with a countdown), an accent line. */
    public data class Medium(
        override val snapshot: WidgetListSnapshot,
        val countdown: WidgetCountdown?,
        val rows: List<WidgetRow>,
    ) : WidgetContent

    /**
     * Large: the name, the ring with "5 left" and "+", the countdown, up to eight rows (seven with a countdown), each ticked from the
     * widget where its `tick` says a tap does something, and the progress bar.
     */
    public data class Large(
        override val snapshot: WidgetListSnapshot,
        val countdown: WidgetCountdown?,
        val rows: List<WidgetRow>,
    ) : WidgetContent {
        val progress: Double get() = snapshot.progress
    }

    public companion object {
        /** The budget ring's highest reading: 999%. */
        public const val MAX_RATIO: Double = 9.99

        /** The rows a medium and a large widget show, before a countdown takes one. */
        public const val MEDIUM_ROWS: Int = 4
        public const val LARGE_ROWS: Int = 8

        public fun small(snapshot: WidgetListSnapshot): Small {
            // Finite, and kept in range for the ring and the percentage.
            val ratio = snapshot.budgetUsageRatio?.coerceIn(0.0, MAX_RATIO)
            val color =
                when {
                    snapshot.budgetUsageRatio == null -> WidgetRingColor.ACCENT
                    snapshot.budgetUsageRatio!! >= 1 -> WidgetRingColor.RED
                    snapshot.budgetUsageRatio!! >= 0.8 -> WidgetRingColor.ORANGE
                    else -> WidgetRingColor.ACCENT
                }
            // Swift's `rounded()`: half away from zero.
            val percent = ratio?.let { "${Math.round(it * 100)}%" }
            return Small(snapshot, ring = ratio?.coerceAtMost(1.0) ?: snapshot.progress, ringColor = color, budgetPercent = percent)
        }

        public fun medium(
            snapshot: WidgetListSnapshot,
            now: Instant,
            locale: Locale = Locale.getDefault(),
            zone: ZoneId = ZoneId.systemDefault(),
            // Compact fits one more row (DESIGN §3.3).
            rowLimit: Int = MEDIUM_ROWS,
        ): Medium {
            val countdown = WidgetCountdown.of(snapshot.eventDate, now, zone)
            // The countdown row takes one item row's place.
            return Medium(snapshot, countdown, rows(snapshot, if (countdown == null) rowLimit else rowLimit - 1, locale))
        }

        public fun large(
            snapshot: WidgetListSnapshot,
            now: Instant,
            locale: Locale = Locale.getDefault(),
            zone: ZoneId = ZoneId.systemDefault(),
            // Compact fits 12 (DESIGN §3.3).
            rowLimit: Int = LARGE_ROWS,
        ): Large {
            val countdown = WidgetCountdown.of(snapshot.eventDate, now, zone)
            return Large(snapshot, countdown, rows(snapshot, if (countdown == null) rowLimit else rowLimit - 1, locale))
        }

        private fun rows(
            snapshot: WidgetListSnapshot,
            limit: Int,
            locale: Locale,
        ): List<WidgetRow> =
            ListWidgetModel
                .rows(snapshot, limit)
                .map { WidgetRow(snapshot.id, snapshot.accountScope.orEmpty(), it, it.quantityText(locale)) }

        /**
         * When a widget showing [snapshot] needs drawing again for time alone (iOS adds timeline entries at the
         * event's boundaries, [WidgetCountdown.boundaries]): the next boundary, or sooner while the relative text
         * still has to move on (iOS's system text redraws itself; Android's is drawn once). Null with no event left.
         */
        public fun nextRedraw(
            snapshot: WidgetListSnapshot?,
            now: Instant,
            zone: ZoneId = ZoneId.systemDefault(),
        ): Instant? {
            val event = snapshot?.eventDate ?: return null
            val relative =
                (WidgetCountdown.of(event, now, zone) as? WidgetCountdown.Relative)?.let { RelativeText.nextChange(event, now, zone) }
            return (WidgetCountdown.boundaries(event, now) + listOfNotNull(relative)).minOrNull()
        }
    }
}
