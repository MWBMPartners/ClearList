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
     * The item's web page: an https link (`LinkUrl`), null for none (iOS `ListItem.link`, ModelsListItem.swift:36-39).
     * Synced on shared lists (`list_items.link`).
     */
    val link: String? = null,
    val sortOrder: Int = 0,
    val createdAt: Instant = Instant.now(),
    /** The newest widget/watch toggle accepted from each source, by sequence (iOS `extensionToggleSequencesJSON`). Device-only. */
    val extensionToggleSequences: Map<String, Long> = emptyMap(),
) {
    /** Unchecking clears who and when (iOS `ListItem.isChecked` didSet). */
    public fun withChecked(
        checked: Boolean,
        by: String?,
        at: Instant,
    ): ListItem =
        if (checked) copy(isChecked = true, checkedBy = by, checkedAt = at) else copy(isChecked = false, checkedBy = null, checkedAt = null)
}
