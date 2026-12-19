package com.mwbm.clearlist.core.sync

import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListRules

/**
 * The server-written columns of list groups and item rules (docs/groups/DESIGN.md §4): read on every pull, never sent.
 * Servers before 20261219100000 send none of them, and then the defaults stand (Everyday, no group).
 */
public object ServerRules {
    /** The List Rules on [remote]'s row: a missing column reads as its default (D29). */
    public fun rules(remote: RemoteList): ListRules =
        ListRules(
            membersAdd = remote.ruleMembersAdd ?: true,
            membersTick = remote.ruleMembersTick ?: true,
            tickApproval = remote.ruleTickApproval ?: false,
            membersClear = remote.ruleMembersClear ?: true,
            membersDeleteOwn = remote.ruleMembersDeleteOwn ?: true,
        )

    /** [list] with the rules and the follow flag the server stored. */
    public fun apply(
        remote: RemoteList,
        list: ClearList,
    ): ClearList =
        list.copy(
            rules = rules(remote),
            rulesFollowGroup = remote.rulesFollowGroup ?: true,
            rulesRev = remote.rulesRev ?: 0,
        )

    /**
     * [item] with who added it, who ticked it and any pending tick, as the server stored them (D20, D25, D33). An unknown
     * author stays null until a pull fills it.
     */
    public fun apply(
        remote: RemoteListItem,
        item: ListItem,
    ): ListItem {
        val pendingBy = remote.tickPendingBy?.lowercase()?.takeIf { !remote.isChecked }
        return item.copy(
            addedByUserId = remote.userId?.lowercase() ?: item.addedByUserId,
            checkedByUserId = if (remote.isChecked) remote.checkedById?.lowercase() else null,
            tickPendingBy = pendingBy,
            tickPendingAt = if (pendingBy != null) SupabaseTimestamp.parse(remote.tickPendingAt) else null,
            tickPendingName = if (pendingBy != null) remote.tickPendingName else null,
        )
    }

    /** A pulled tombstone the server stored for an add it refused (`not_added`, D34): the adder is told once. */
    public fun isNotAdded(remote: RemoteListItem): Boolean = remote.deletedAt != null && remote.removedKind == NOT_ADDED

    public const val NOT_ADDED: String = "not_added"
    public const val REMOVED: String = "removed"
    public const val CLEARED: String = "cleared"
}
