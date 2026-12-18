package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.network.ListActivityRow
import com.mwbm.clearlist.core.network.MembershipText
import com.mwbm.clearlist.core.network.TripAiText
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

        /** A trip admin was added or removed (AI trips); [target] is the member. */
        public data class AdminAdded(
            val target: String,
        ) : Kind

        public data class AdminRemoved(
            val target: String,
        ) : Kind

        /** The owner handed the list to [target] (`owner_changed`; iOS `.ownerChanged(target:)`). */
        public data class OwnerChanged(
            val target: String,
        ) : Kind

        /** The successor took over when the owner left (`became_owner`; iOS `.becameOwner`). */
        public data object BecameOwner : Kind

        /** One bulk clear (`cleared`, D28): "Sam cleared 6 ticked items". */
        public data class ClearedItems(
            val count: Int,
        ) : Kind

        public data class RestoredItems(
            val emoji: String,
            val name: String,
            val count: Int,
        ) : Kind

        /** The owner changed the List Rules; [preset] is `everyday`, `chores`, `custom` or `group`. */
        public data class RulesChanged(
            val preset: String,
        ) : Kind

        public data class TicksConfirmed(
            val count: Int,
        ) : Kind

        public data class TicksRejected(
            val count: Int,
        ) : Kind

        public data object HistoryEmptied : Kind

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
            is Kind.AdminAdded -> TripAiText.madeAdminPhrase(kind.target)
            is Kind.AdminRemoved -> TripAiText.removedAdminPhrase(kind.target)
            is Kind.OwnerChanged -> MembershipText.madeOwnerPhrase(kind.target)
            Kind.BecameOwner -> MembershipText.BECAME_OWNER_PHRASE
            is Kind.ClearedItems -> "cleared ${kind.count} ticked ${if (kind.count == 1) "item" else "items"}"
            // OWNER REVIEW: the feed's new lines (docs/groups/DESIGN.md §5.6).
            is Kind.RestoredItems -> if (kind.count > 1) "restored ${kind.count} items" else "restored ${kind.emoji} ${kind.name}"
            is Kind.RulesChanged -> "changed the list rules"
            is Kind.TicksConfirmed -> "approved ${kind.count} ${if (kind.count == 1) "tick" else "ticks"}"
            is Kind.TicksRejected -> "declined ${kind.count} ${if (kind.count == 1) "tick" else "ticks"}"
            Kind.HistoryEmptied -> "emptied the history"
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
                    ActivityAction.ADMIN_ADDED -> Kind.AdminAdded(row.targetName ?: "someone")
                    ActivityAction.ADMIN_REMOVED -> Kind.AdminRemoved(row.targetName ?: "someone")
                    ActivityAction.OWNER_CHANGED -> Kind.OwnerChanged(row.targetName ?: "someone")
                    ActivityAction.BECAME_OWNER -> Kind.BecameOwner
                    ActivityAction.CLEARED -> Kind.ClearedItems(row.itemCount ?: 1)
                    ActivityAction.RESTORED -> Kind.RestoredItems(emoji, name, row.itemCount ?: 1)
                    ActivityAction.RULES_CHANGED -> Kind.RulesChanged(row.itemName ?: "custom")
                    ActivityAction.TICK_CONFIRMED -> Kind.TicksConfirmed(row.itemCount ?: 1)
                    ActivityAction.TICK_REJECTED -> Kind.TicksRejected(row.itemCount ?: 1)
                    ActivityAction.HISTORY_EMPTIED -> Kind.HistoryEmptied
                    ActivityAction.JOINED -> Kind.Joined
                    ActivityAction.LEFT -> Kind.Left
                }
            return ActivityEntry(row.userName, kind, SupabaseTimestamp.parse(row.createdAt) ?: now)
        }
    }
}
