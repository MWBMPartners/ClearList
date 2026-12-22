package com.mwbm.clearlist.core.model

import java.time.Instant
import java.util.UUID

/**
 * An item on a list: the app's domain model, mirroring iOS `ListItem`
 * (`ModelsListItem.swift`). Immutable: edits and merges return a copy. The
 * Room entity maps to and from this.
 */
public data class ListItem(
    val id: UUID = UUID.randomUUID(),
    val name: String = "",
    /** Only an emoji the person chose; "" for none. */
    val emoji: String = "",
    val quantity: Double = 1.0,
    /** Free text: [ItemUnit] raw values, or anything a receipt or the web stored. */
    val unit: String = ItemUnit.EACH.raw,
    val category: AisleCategory = AisleCategory.OTHER,
    val isChecked: Boolean = false,
    /** The checker's display name, on shared lists. */
    val checkedBy: String? = null,
    val checkedAt: Instant? = null,
    /**
     * When it was crossed out: still on the list, struck through, not collected (see [isCrossedOut]; iOS
     * `ListItem.crossedOutAt`, ModelsListItem.swift:23-27). Synced on shared lists (`list_items.crossed_out_at`).
     */
    val crossedOutAt: Instant? = null,
    /** Who crossed it out (a display name, like [checkedBy]), on shared lists; null on personal lists (ModelsListItem.swift:28-29). */
    val crossedOutBy: String? = null,
    val notes: String? = null,
    val estimatedPrice: Double? = null,
    val isRecurring: Boolean = false,
    val recurringInterval: RecurringInterval? = null,
    val recipeSource: String? = null,
    /** Who added it (display name), set once on a shared list. */
    val addedBy: String? = null,
    /** Who's getting it: a name, and the member's account when they have one (lowercased). */
    val assignedTo: String? = null,
    val assignedToUserId: String? = null,
    val dueDate: Instant? = null,
    /**
     * The item's web page: an https link (`LinkUrl`), null for none (iOS `ListItem.link`, ModelsListItem.swift:43-46).
     * Synced on shared lists (`list_items.link`).
     */
    val link: String? = null,
    /**
     * The price [link]'s page had when the link was added or first checked (M9e §2.3; iOS `ListItem.linkPriceBaseline` over
     * four flat fields): null for none. It counts only while it [LinkPriceBaseline.appliesTo] [link]; a link changed or
     * cleared by this release clears it in the same write. Synced on shared lists (`list_items.link_price_*`).
     */
    val linkPrice: LinkPriceBaseline? = null,
    /**
     * ClearList V2 (`list_items.meal` and `meal_shopping`, 20261226100000): on a meal plan, what is planned (`PlannedMeal`);
     * on a shopping list, what a plan put there (`MealShoppingRecord`). Read and written through `ListItem.meal` and
     * `mealShopping`. Null: never had one; "": had one that was taken away, which a personal list's next backup clears on
     * the server (iOS `ListItem.mealJSON`, `mealShoppingJSON`).
     */
    val mealJson: String? = null,
    val mealShoppingJson: String? = null,
    /**
     * ClearList V2 (`list_items.cancel_by`, 20261228100000): a booked plan's last moment to cancel, as `StoredCancelBy.text`.
     * Read through `cancelBy`; null and "" as [mealJson] (iOS `ListItem.cancelByText`).
     */
    val cancelByText: String? = null,
    /**
     * ClearList V2 (`list_items.facts`, 20270101100000): the details of an item of any kind, one versioned JSON value
     * (API_CONTRACT §19). Stored as it is: a newer version's value is never written over. Null and "" as [mealJson]; what
     * is sent is `ItemFactsWire.shared` (iOS `ListItem.factsJSON`).
     */
    val factsJson: String? = null,
    /**
     * What the booking's last confirmation said (`BookingSaid.text`), when it wasn't filed from the inbox, which keeps its
     * own. On this device only: never sent to the server, so nobody else on the trip has it (iOS `bookingSaidJSON`).
     */
    val bookingSaidJson: String? = null,
    /**
     * A plain row that shows another item in one more list (ClearList V2 A12, UNI-04; iOS `ListItem.sameItemID`): that
     * item's id. On this device only, in its database (so Android's backup carries it): never sent to the server.
     */
    val sameItemId: UUID? = null,
    /**
     * When the plan starts: an instant, shown in its stop's zone (`list_items.start_at`). This and the fields below are a
     * plan's (holiday plan M5; iOS ModelsListItem.swift:61-89; design §1.2): null on every plain list's items.
     */
    val startAt: Instant? = null,
    /** When it ends: null without a start, before it, or more than 7 days after it (`ServerBounds.planTimes`). */
    val endAt: Instant? = null,
    /** How long it takes, 1…10 080 minutes; null whenever [endAt] is set. */
    val durationMinutes: Int? = null,
    /** The plan's local day, "yyyy-MM-dd" in its stop's zone (the wire string, so both platforms compare one value); null puts it in Ideas. */
    val dayDate: String? = null,
    /** The plan's place, raw (iOS `ListItem.place` over six flat fields, ModelsTrip.swift `ListItem`). */
    val place: Place? = null,
    /** A booking reference: one line, at most 200 characters (`ServerBounds.bookingRef`). */
    val bookingRef: String? = null,
    /** The cost in minor units (pence, cents), with [currency]; both or neither (`ServerBounds.cost`). */
    val costMinor: Long? = null,
    /** ISO 4217 code ("GBP") of [costMinor]. */
    val currency: String? = null,
    /** How to get to the next plan ("walk", "drive", "transit"; M6). No UI in M5. */
    val travelModeToNext: String? = null,
    /** Who added it, as an account id (`list_items.user_id`, lowercased); null until a pull fills it (D20). */
    val addedByUserId: String? = null,
    /** Who ticked it, as an account id the server stamped (`checked_by_id`, D25). */
    val checkedByUserId: String? = null,
    /**
     * A tick waiting for an admin (D33): stored unticked, with who, when and their display name. All three or none, and
     * never with [isChecked]. Server-written.
     */
    val tickPendingBy: String? = null,
    val tickPendingAt: Instant? = null,
    val tickPendingName: String? = null,
    val sortOrder: Int = 0,
    val createdAt: Instant = Instant.now(),
    /** The newest widget/watch toggle accepted from each source, by sequence (iOS `extensionToggleSequencesJSON`). Device-only. */
    val extensionToggleSequences: Map<String, Long> = emptyMap(),
) {
    /**
     * Crossed out: kept on the list, struck through, never collected and left out of every count. A tick wins: a checked
     * item is never crossed out, even with a leftover [crossedOutAt] (an older build ticked it; ModelsListItem.swift:149-152).
     */
    val isCrossedOut: Boolean get() = crossedOutAt != null && !isChecked

    /** Waiting for an admin to confirm a tick (D33): shown unticked, with a clock. */
    val isTickPending: Boolean get() = tickPendingBy != null && !isChecked

    /**
     * Still to get: neither collected nor crossed out; every "remaining" count uses this. It reads the raw [crossedOutAt]:
     * unchecked with a leftover one is crossed out, so not open (ModelsListItem.swift:154-156).
     */
    val isOpen: Boolean get() = !isChecked && crossedOutAt == null

    /** The plan's end: [endAt], else start + duration, else the start (iOS `planEnd`, ModelsTrip.swift:70-76; M6 uses the same rule). */
    val planEnd: Instant?
        get() {
            endAt?.let { return it }
            val start = startAt ?: return null
            val minutes = durationMinutes ?: return start
            return start.plusSeconds(minutes * 60L)
        }

    /**
     * Either way the cross-out is cleared, as the server's `list_items_cross_out` trigger does: a collected item is never
     * crossed out, and an untick never brings a cross-out back (iOS `toggleChecked(by:)`, ModelsListItem.swift:194-198).
     * Unchecking clears who and when (iOS `ListItem.isChecked` didSet).
     */
    public fun withChecked(
        checked: Boolean,
        by: String?,
        at: Instant,
    ): ListItem {
        val cleared = withCrossOutCleared()
        return if (checked) {
            cleared.copy(isChecked = true, checkedBy = by, checkedAt = at)
        } else {
            cleared.copy(isChecked = false, checkedBy = null, checkedAt = null)
        }
    }

    /**
     * Crossed out by [by] at [at], or restored (iOS `setCrossedOut(_:by:at:)`, ModelsListItem.swift:173-179). A collected
     * item can't be crossed out (this item comes back unchanged); restoring clears who and when.
     */
    public fun withCrossedOut(
        crossedOut: Boolean,
        by: String?,
        at: Instant,
    ): ListItem =
        when {
            !crossedOut -> withCrossOutCleared()
            isChecked -> this
            else -> copy(crossedOutAt = at, crossedOutBy = by)
        }

    /** Neither who nor when; this item itself when there's nothing to clear (iOS `clearCrossOut()`, ModelsListItem.swift:181-185). */
    public fun withCrossOutCleared(): ListItem {
        if (crossedOutAt == null && crossedOutBy == null) return this
        return copy(crossedOutAt = null, crossedOutBy = null)
    }

    /**
     * The list screen's action (iOS `toggleCrossedOut(in:myName:at:)`, ModelsListItem.swift:187-192): crosses out an
     * unchecked item, or restores a crossed-out one. Signed with [myName] on a shared [list] (as [checkedBy] is), unsigned on
     * a personal one. A checked item comes back unchanged.
     */
    public fun toggledCrossedOut(
        list: ClearList,
        myName: String,
        at: Instant,
    ): ListItem = withCrossedOut(!isCrossedOut, if (list.isSharedRemotely) myName else null, at)
}
