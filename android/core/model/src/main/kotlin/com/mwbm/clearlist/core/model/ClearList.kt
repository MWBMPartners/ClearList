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
    /** Viewer and revoked copies never write (iOS `isSharedViewer`). */
    val isSharedViewer: Boolean get() = shareRole?.isReadOnly == true

    /** Personal lists are always visible; a shared copy only to its account (iOS `isVisible(in:)`). */
    public fun isVisible(scope: String): Boolean = !isSharedRemotely || (scope != GUEST_SCOPE && sharedAccountScope == scope)

    public fun isEligibleForBackup(scope: String): Boolean = scope != GUEST_SCOPE && !isSharedRemotely && backupAccountScope == scope

    public companion object {
        public const val GUEST_SCOPE: String = "guest"
        public const val UNASSIGNED_SCOPE: String = "unassigned"

        /** The archive sheet's preset reasons (iOS `ClearList.archiveReasons`). */
        public val archiveReasons: List<String> = listOf("Completed", "Seasonal", "On Hold", "Replaced")
    }
}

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
