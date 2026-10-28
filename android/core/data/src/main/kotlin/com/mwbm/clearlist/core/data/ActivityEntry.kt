package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.network.ListActivityRow
import java.time.Instant

/** One line of a shared list's activity feed (iOS `ActivityEntry`, `ViewsComponentsCollaborationUI.swift`). */
public data class ActivityEntry(
    val collaboratorName: String,
    val kind: Kind,
    val timestamp: Instant,
) {
    public sealed interface Kind {
        public data class AddedItem(
            val emoji: String,
            val name: String,
        ) : Kind

        public data class CheckedItem(
            val emoji: String,
            val name: String,
        ) : Kind

        public data class UncheckedItem(
            val emoji: String,
            val name: String,
        ) : Kind

        public data class DeletedItem(
            val emoji: String,
            val name: String,
        ) : Kind

        public data class ClaimedItem(
            val emoji: String,
            val name: String,
        ) : Kind

        public data class AssignedItem(
            val emoji: String,
            val name: String,
            val to: String,
        ) : Kind

        public data class UnassignedItem(
            val emoji: String,
            val name: String,
        ) : Kind

        public data object Joined : Kind

        public data object Left : Kind
    }

    /** What follows the collaborator's name, exactly as iOS words it. */
    val description: String get() =
        when (kind) {
            is Kind.AddedItem -> "added ${kind.emoji} ${kind.name}"
            is Kind.CheckedItem -> "checked off ${kind.emoji} ${kind.name}"
            is Kind.UncheckedItem -> "unchecked ${kind.emoji} ${kind.name}"
            is Kind.DeletedItem -> "removed ${kind.emoji} ${kind.name}"
            is Kind.ClaimedItem -> "is getting ${kind.emoji} ${kind.name}"
            is Kind.AssignedItem -> "gave ${kind.emoji} ${kind.name} to ${kind.to}"
            is Kind.UnassignedItem -> "unassigned ${kind.emoji} ${kind.name}"
            Kind.Joined -> "joined the list"
            Kind.Left -> "left the list"
        }

    public companion object {
        public const val FEED_LIMIT: Int = 50

        /** A feed row, or null for an action this version doesn't know (a newer client's). */
        public fun from(
            row: ListActivityRow,
            now: Instant = Instant.now(),
        ): ActivityEntry? {
            val emoji = row.itemEmoji ?: "📦"
            val name = row.itemName ?: ""
            val kind =
                when (ActivityAction.fromRaw(row.action) ?: return null) {
                    ActivityAction.ADDED -> Kind.AddedItem(emoji, name)
                    ActivityAction.CHECKED -> Kind.CheckedItem(emoji, name)
                    ActivityAction.UNCHECKED -> Kind.UncheckedItem(emoji, name)
                    ActivityAction.DELETED -> Kind.DeletedItem(emoji, name)
                    ActivityAction.CLAIMED -> Kind.ClaimedItem(emoji, name)
                    ActivityAction.ASSIGNED -> Kind.AssignedItem(emoji, name, row.targetName ?: "someone")
                    ActivityAction.UNASSIGNED -> Kind.UnassignedItem(emoji, name)
                    ActivityAction.JOINED -> Kind.Joined
                    ActivityAction.LEFT -> Kind.Left
                }
            return ActivityEntry(row.userName, kind, SupabaseTimestamp.parse(row.createdAt) ?: now)
        }
    }
}
