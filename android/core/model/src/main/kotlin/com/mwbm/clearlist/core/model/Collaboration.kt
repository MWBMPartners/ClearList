package com.mwbm.clearlist.core.model

/**
 * A member's role on a shared list (`list_shares.role`). [REVOKED] is local
 * only: a copy whose access ended, kept read-only in the archive. It is never
 * sent (API_CONTRACT §7.4).
 */
public enum class ShareRole(
    public val raw: String,
) {
    OWNER("owner"),
    EDITOR("editor"),
    VIEWER("viewer"),
    REVOKED("revoked"),
    ;

    /** Viewer and revoked copies never write (iOS `ClearList.isSharedViewer`). */
    public val isReadOnly: Boolean get() = this == VIEWER || this == REVOKED

    /** The members list's wording; anything but owner or viewer reads "Editor" (iOS `ViewsShareListSheet.roleLabel`). */
    public val memberLabel: String get() =
        when (this) {
            OWNER -> "Owner"
            VIEWER -> "Viewer"
            else -> "Editor"
        }

    public companion object {
        public fun fromRaw(raw: String?): ShareRole? = entries.firstOrNull { it.raw == raw }
    }
}

/** The role an invite grants (`share_invites.role`): never owner. */
public enum class InviteRole(
    public val raw: String,
    /** The share sheet's wording for what new members can do (iOS `ViewsShareListSheet.swift`). */
    public val permissionLabel: String,
) {
    EDITOR("editor", "Can add & check items"),
    VIEWER("viewer", "View only"),
}

/** "Who's coming" reply (`list_rsvps.status`; iOS `ViewsListEventSheet.swift` RSVPStatus). */
public enum class RsvpStatus(
    public val raw: String,
    public val label: String,
) {
    GOING("going", "Going"),
    MAYBE("maybe", "Maybe"),
    NOT_GOING("not_going", "Can't Go"),
    ;

    public companion object {
        public fun fromRaw(raw: String?): RsvpStatus? = entries.firstOrNull { it.raw == raw }

        /** "4 going · 1 maybe", or null before anyone replies (iOS `RSVPStatus.summary`). */
        public fun summary(replies: Collection<String>): String? {
            val going = replies.count { it == GOING.raw }
            val maybe = replies.count { it == MAYBE.raw }
            val parts = listOfNotNull(if (going > 0) "$going going" else null, if (maybe > 0) "$maybe maybe" else null)
            return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
        }
    }
}

/** What `list-notify` is asked to report (API_CONTRACT §3.12). */
public enum class ListAlertKind(
    public val raw: String,
) {
    COLLECTED("collected"),
    GIVEN("given"),
    NOTED("noted"),
    SHOPPING("shopping"),

    /** An admin reviewed ticks: the ticker is told (lead decision P6, docs/groups/DESIGN.md §3.3). */
    REVIEWED("reviewed"),

    /** Counts for other members' shopping notices (docs/widgets/DESIGN.md W28; API_CONTRACT §3.12): never batched, counts only. */
    PROGRESS("progress"),
}

/** `list_activity.action`, as the server's CHECK allows (API_CONTRACT §7.6). */
public enum class ActivityAction(
    public val raw: String,
) {
    ADDED("added"),
    CHECKED("checked"),
    UNCHECKED("unchecked"),
    DELETED("deleted"),
    JOINED("joined"),
    LEFT("left"),
    CLAIMED("claimed"),
    ASSIGNED("assigned"),
    UNASSIGNED("unassigned"),

    /** A trip admin was added or removed (AI trips; written by the server, `target_name` is the member). */
    ADMIN_ADDED("admin_added"),
    ADMIN_REMOVED("admin_removed"),

    /** The owner handed the list to [target] (written by the server's transfer; `target_name` is the new owner). */
    OWNER_CHANGED("owner_changed"),

    /** The successor took over when the owner left (written by the server just after `left`). */
    BECAME_OWNER("became_owner"),

    /** One bulk clear of ticked items; `item_count` says how many (docs/groups/DESIGN.md D28). Client-posted. */
    CLEARED("cleared"),

    /** Written by the server: an item came back from the history. */
    RESTORED("restored"),

    /** Written by the server: the owner changed the List Rules; `item_name` is the preset key. */
    RULES_CHANGED("rules_changed"),

    /** Written by the server: an admin approved pending ticks (`item_count`). */
    TICK_CONFIRMED("tick_confirmed"),

    /** Written by the server: an admin declined pending ticks (`item_count`). */
    TICK_REJECTED("tick_rejected"),

    /** Written by the server: an admin emptied the history. */
    HISTORY_EMPTIED("history_emptied"),
    ;

    public companion object {
        /** Unknown actions from newer clients are dropped from the feed (SYNC_SPEC §2.11). */
        public fun fromRaw(raw: String?): ActivityAction? = entries.firstOrNull { it.raw == raw }
    }
}

/** Push service a device registers with (`clearlist_push_devices.platform`). Android is always [FCM]. */
public enum class PushPlatform(
    public val raw: String,
) {
    APNS("apns"),
    FCM("fcm"),
}
