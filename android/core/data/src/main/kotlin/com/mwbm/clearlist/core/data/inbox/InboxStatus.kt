package com.mwbm.clearlist.core.data.inbox

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Smart Inbox item states as the device shows them (iOS `InboxStatus`, ModelsInboxStatus.swift). "Saved on Device"
 * ([LOCAL_PENDING]), "Received" ([RECEIVED]) and "Organised" ([FILED]) are distinct; nothing claims an upload before the
 * server confirmed it.
 */
@Serializable
public enum class InboxStatus(
    public val raw: String,
    /** Short label that never overclaims (iOS `label`). */
    public val label: String,
) {
    @SerialName("local_pending")
    LOCAL_PENDING("local_pending", "Saved on Device"),

    @SerialName("received")
    RECEIVED("received", "Received"),

    @SerialName("queued")
    QUEUED("queued", "Queued"),

    @SerialName("processing")
    PROCESSING("processing", "Reading"),

    @SerialName("needs_review")
    NEEDS_REVIEW("needs_review", "Needs Review"),

    @SerialName("filed")
    FILED("filed", "Organised"),

    @SerialName("failed")
    FAILED("failed", "Couldn't Send"),

    @SerialName("quota_held")
    QUOTA_HELD("quota_held", "On Hold"),

    /** The account hasn't agreed to model processing yet (the server's `consent_held`). */
    @SerialName("consent_held")
    CONSENT_HELD("consent_held", "Needs Your Consent"),
    ;

    /** The server has the item (or it has been applied). */
    public val isConfirmedByServer: Boolean get() = this != LOCAL_PENDING && this != FAILED

    /** Nothing more will happen without the user. */
    public val isTerminal: Boolean get() = this == FILED

    /**
     * Counts toward "something needs you" (not a transient or finished state). The same four statuses the server's `unresolved`
     * counts: `needs_review`, `failed`, `quota_held` and `consent_held`.
     */
    public val isUnresolved: Boolean get() = this == NEEDS_REVIEW || this == FAILED || this == QUOTA_HELD || this == CONSENT_HELD

    /** Allowed moves. Progress only goes forward; `filed` is final; a failed or held item can be retried. */
    public fun canMove(next: InboxStatus): Boolean {
        if (this == next) return true
        return when (this) {
            LOCAL_PENDING -> next in setOf(RECEIVED, QUEUED, FAILED)
            RECEIVED -> next in setOf(QUEUED, PROCESSING, NEEDS_REVIEW, FILED, FAILED, QUOTA_HELD, CONSENT_HELD)
            QUEUED -> next in setOf(PROCESSING, NEEDS_REVIEW, FILED, FAILED, QUOTA_HELD, CONSENT_HELD)
            PROCESSING -> next in setOf(NEEDS_REVIEW, FILED, FAILED, QUOTA_HELD, CONSENT_HELD, QUEUED)
            NEEDS_REVIEW -> next in setOf(FILED, PROCESSING, FAILED)
            QUOTA_HELD -> next in setOf(QUEUED, PROCESSING, NEEDS_REVIEW, FILED, FAILED, LOCAL_PENDING, CONSENT_HELD)
            CONSENT_HELD -> next in setOf(QUEUED, PROCESSING, NEEDS_REVIEW, FILED, FAILED, QUOTA_HELD)
            FAILED -> next in setOf(LOCAL_PENDING, RECEIVED, QUEUED)
            FILED -> false
        }
    }

    public companion object {
        /** The status stored as [raw], or null. */
        public fun fromRaw(raw: String): InboxStatus? = entries.firstOrNull { it.raw == raw }

        /**
         * Maps a server `inbox_imports.status`. Statuses the device has no row for (`ready`, `duplicate`, `dismissed`, `undone`)
         * return null; the store decides what they mean.
         */
        public fun fromServerStatus(status: String): InboxStatus? =
            when (status) {
                "received", "queued", "processing", "needs_review", "filed", "failed", "quota_held", "consent_held" -> fromRaw(status)
                else -> null
            }
    }
}
