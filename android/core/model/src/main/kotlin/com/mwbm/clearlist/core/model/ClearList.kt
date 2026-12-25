package com.mwbm.clearlist.core.model

import java.time.Instant
import java.util.UUID

/**
 * A list: the app's domain model, mirroring iOS `ClearList` (`ModelsList.swift`)
 * without its CloudKit-only fields. Items are stored separately. Immutable.
 */
public data class ClearList(
    val id: UUID = UUID.randomUUID(),
    val name: String = "",
    val listType: ListType = ListType.GENERAL,
    val emoji: String = listType.defaultEmoji,
    val accentColorHex: String = AccentColors.LIST_DEFAULT,
    val isPinned: Boolean = false,
    val isArchived: Boolean = false,
    /** A list that is never deleted or archived; finishing a shop archives a dated copy. */
    val isPermanent: Boolean = false,
    /** A reusable starting point, hidden from everyday lists. */
    val isTemplate: Boolean = false,
    val eventDate: Instant? = null,
    val eventPlace: String? = null,
    /**
     * When the event ends (a trip's last day; iOS `eventEndDate`, ModelsList.swift:30-31). Counts only when it isn't
     * before [eventDate] nor more than 366 days after it (`ServerBounds.eventEnd`).
     */
    val eventEndDate: Instant? = null,
    /**
     * The event's structured place, raw (iOS `ClearList.place`, ModelsPlace.swift:87-102, over the flat `place*`
     * fields). Counts only while [eventPlace] is its name (`EventPlace.effective`).
     */
    val place: Place? = null,
    /**
     * How the list is shown: null for a plain list, "itinerary" for a trip or a stop ([TripLayout]); any other value reads
     * as a plain list (iOS `ClearList.layout`, ModelsList.swift:158-160; holiday plan M5 design §1.1).
     */
    val layout: String? = null,
    /** The trip or stop this list sits in; null at the top level. A plain id, not a relation (ModelsList.swift:161-163). */
    val parentListId: UUID? = null,
    /** The trip at the top of this list's tree; null at the top level (ModelsList.swift:164-165). */
    val rootListId: UUID? = null,
    /** Order among the parent's stops; null reads as 0 (ModelsList.swift:166-167). */
    val sortOrderInParent: Int? = null,
    /**
     * The group this list is in; null for none (iOS `ClearList.groupID`; docs/groups/DESIGN.md D1). A plain id: a list-only
     * member can't read the group, and then this list shows as a normal one.
     */
    val groupId: UUID? = null,
    /**
     * The private folder this person keeps the list in (iOS `ClearList.folderID`; docs/groups/DESIGN.md D46), where the
     * server can't hold it by [groupId]. Like a pin: on this device only, never sent, shown to anyone else or backed up.
     */
    val folderId: UUID? = null,
    /** The effective List Rules, read from the list row (D29). Server-written; the app never sends them. */
    val rules: ListRules = ListRules.EVERYDAY,
    /** In a group: the list follows the group's rules (D31). Meaningful on a grouped list. */
    val rulesFollowGroup: Boolean = true,
    /** Counts every change to the rules. */
    val rulesRev: Int = 0,
    /** [ProjectType] raw value. Set on anything that is or was a project. */
    val projectType: String? = null,
    /** The budget of a project or a trip in minor units, with its ISO 4217 currency: both or neither (0: see [travellers]). */
    val projectBudgetMinor: Long? = null,
    val projectBudgetCurrency: String? = null,
    /** A project's links while they can't be on the server (ids only, no names). */
    val projectLinks: List<LocalProjectLink> = emptyList(),
    /**
     * The trip hub (ClearList V2, docs/clearlist-v2/ARCHITECTURE.md A11), on a trip (its top list) only: how many people go,
     * not the members. For this, the draft and the budget, 0 and "" read as null: there was one and it was taken away, which
     * a personal list's next backup clears on the server.
     */
    val travellers: Int? = null,
    /** The choice of where to stay while it is worked out (`StayDraft.text`, `grocery_lists.stay_draft`). */
    val stayDraftJson: String? = null,
    /**
     * ClearList V2 (`grocery_lists.purpose`, 20270101100000): what the list is for, in the person's own words, at most 280
     * characters. "" is one that was taken away (iOS `ClearList.purpose`).
     */
    val purpose: String? = null,
    val createdAt: Instant = Instant.now(),
    val updatedAt: Instant = Instant.now(),
    /** Lives in Supabase as a shared list; this is the local working copy. */
    val isSharedRemotely: Boolean = false,
    /** The account a shared copy belongs to (lowercased user id). */
    val sharedAccountScope: String? = null,
    /** The account that backs up this personal list; "unassigned" until one does. */
    val backupAccountScope: String? = UNASSIGNED_SCOPE,
    val shareRole: ShareRole? = null,
    val shareOwnerId: String? = null,
    val budget: Double? = null,
    val archiveReason: String? = null,
    /** When every item was last ticked (drives the archive nudge). */
    val completedAt: Instant? = null,
    val recurrence: RecurrenceFrequency = RecurrenceFrequency.OFF,
    /** 1–7, Sunday = 1, for a weekly reset. */
    val recurrenceWeekday: Int? = null,
    /** 1–28 for a monthly reset. */
    val recurrenceDay: Int? = null,
    val recurrenceHour: Int = 20,
    val recurrenceMinute: Int = 0,
    val lastResetAt: Instant? = null,
    val reminderEnabled: Boolean = false,
    val reminderHour: Int = 17,
    val reminderMinute: Int = 0,
    val reminderWeekday: Int? = null,
    val reminderDate: Instant? = null,
) {
    /** Viewer and revoked shared copies never write (iOS `isSharedViewer`: shared, and a viewer or revoked role). */
    val isSharedViewer: Boolean get() = isSharedRemotely && shareRole?.isReadOnly == true

    /** Which stored copy this is: its id and its account (ModelsList.swift `sharedAccountScope`). */
    val key: ListKey get() = ListKey(id, sharedAccountScope)

    /** Personal lists are always visible; a shared copy only to its account (iOS `isVisible(in:)`). */
    public fun isVisible(scope: String): Boolean = !isSharedRemotely || (scope != GUEST_SCOPE && sharedAccountScope == scope)

    public fun isEligibleForBackup(scope: String): Boolean = scope != GUEST_SCOPE && !isSharedRemotely && backupAccountScope == scope

    // Projects (ClearList V2 A5; iOS ModelsProject.swift)

    val isProject: Boolean get() = layout == ProjectLayout.PROJECT && parentListId == null

    /** It has a project type and another layout: an older app turned it into something else. */
    val wasProject: Boolean get() = layout != ProjectLayout.PROJECT && projectType != null

    val projectKind: ProjectType get() = ProjectType.fromRaw(projectType)

    /** What a project can point to: a list or a trip, not a group, a project or a template. */
    val canBeProjectTarget: Boolean get() = !isProject && !isGroup && !isTemplate && !isArchived && parentListId == null

    // Trips (holiday plan M5; iOS ModelsTrip.swift:32-64)

    /** A group: a top-level row whose layout is "group" (D1). It holds no items in new apps (D4). */
    val isGroup: Boolean get() = layout == GroupLayout.GROUP && parentListId == null

    /** In a group (D1): a top-level list with a `group_id`. */
    val isGrouped: Boolean get() = groupId != null && parentListId == null && !isGroup

    /** A trip or a stop. Any other [layout] reads as a plain list (ModelsTrip.swift:33-34). */
    val isItinerary: Boolean get() = layout == TripLayout.ITINERARY

    /** Shown as part of a trip: an itinerary, or a list in one (a child with an unknown layout is still a stop; :35-36). */
    val isTripNode: Boolean get() = isItinerary || parentListId != null

    /** Below the top of a trip (:37-38). */
    val isStop: Boolean get() = parentListId != null

    /** The trip at the top of this list's tree: itself at the top level (:39-40). */
    val treeRootId: UUID get() = rootListId ?: id

    /**
     * Whether this device may shape the list's tree (create, move, reorder, delete stops, change the layout): a personal
     * list, or the owner's copy of a shared one (ModelsTrip.swift:42-45). The server keeps the old shape for anyone else.
     */
    val canShapeTree: Boolean get() = !isSharedRemotely || shareRole == ShareRole.OWNER

    /** Whether "Make This a Trip" can turn it into one: the server refuses a trip in a folder it shares (D46). */
    val canBecomeTrip: Boolean get() = canShapeTree && !isTemplate && !(isSharedRemotely && groupId != null)

    /**
     * An everyday list: not archived, and not below a trip (ModelsTrip.swift:47-51). Every surface that lists lists outside
     * the trip screens (Home, widgets, the watch, App Actions, reminders, pickers) uses this, not [isArchived] alone: a
     * stop an older iPhone restored from its Archive is un-archived but still a stop (M5 design §3.3).
     */
    val isEverydayList: Boolean get() = !isArchived && parentListId == null

    /** Filed under its trip (invariant 7): archived with "In a trip" (iOS `fileUnderTrip`, ModelsTrip.swift:53-57). */
    public fun filedUnderTrip(): ClearList =
        if (isArchived &&
            archiveReason == TripLayout.FILED_REASON
        ) {
            this
        } else {
            copy(isArchived = true, archiveReason = TripLayout.FILED_REASON)
        }

    /** Out of its trip: an everyday list again (iOS `unfileFromTrip`, ModelsTrip.swift:59-63). */
    public fun unfiledFromTrip(): ClearList =
        if (!isArchived &&
            archiveReason == null
        ) {
            this
        } else {
            copy(isArchived = false, archiveReason = null)
        }

    public companion object {
        public const val GUEST_SCOPE: String = "guest"
        public const val UNASSIGNED_SCOPE: String = "unassigned"

        /** The archive sheet's preset reasons (iOS `ClearList.archiveReasons`). */
        public val archiveReasons: List<String> = listOf("Completed", "Seasonal", "On Hold", "Replaced")
    }
}

/**
 * One stored copy of a list: its id and the account whose shared copy it is, or null for a personal list. A device
 * can hold two accounts' copies of one shared list (SYNC_SPEC §1.2), so an id alone doesn't say which rows to write.
 */
public data class ListKey(
    val id: UUID,
    val accountScope: String?,
)

/** How often a list resets itself (iOS `RecurrenceFrequency`, stored as Int). */
public enum class RecurrenceFrequency(
    public val value: Int,
) {
    OFF(0),
    DAILY(1),
    WEEKLY(2),
    MONTHLY(3),
    ;

    public companion object {
        public fun fromValue(value: Int): RecurrenceFrequency = entries.firstOrNull { it.value == value } ?: OFF
    }
}
