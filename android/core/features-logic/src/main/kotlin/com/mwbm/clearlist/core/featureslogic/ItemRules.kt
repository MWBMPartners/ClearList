package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.ShareRole

/**
 * Who the person is on one list, for the item rules: their effective role (the higher of the group and list roles, D6),
 * whether they are an admin (the owner, or a delegated admin of the list's trip or group, D9, P2) and their id.
 * A plain, unshared list is the owner's alone: every rule is open to them.
 */
public data class ItemActor(
    val userId: String?,
    val role: ShareRole,
    val isAdmin: Boolean,
) {
    /** Viewers and revoked copies never write. */
    val canEdit: Boolean get() = !role.isReadOnly

    public companion object {
        /** The owner of an unshared list. */
        public fun owner(userId: String? = null): ItemActor = ItemActor(userId, ShareRole.OWNER, true)
    }
}

/** What a tick does on this list (D32): done at once, held for an admin, or not done. */
public enum class TickOutcome { ALLOWED, PENDING, REFUSED }

/**
 * The item rules the server enforces, mirrored on the device so the app hides what a person can't do and shows the right
 * state at once (docs/groups/DESIGN.md D20, D32, §5.2). The server decides; a wrong guess here is corrected by its reply
 * (`RemovalReply`, `TickReply`). Truth tables are in `ItemRulesTest`, ported from iOS.
 */
public object ItemRules {
    private fun mine(
        item: ListItem,
        actor: ItemActor,
    ): Boolean = actor.userId != null && item.addedByUserId?.lowercase() == actor.userId.lowercase()

    /** An item whose author this device hasn't read yet is treated as not mine; the delete is offered and the server decides (§5.1). */
    private fun authorUnknown(item: ListItem): Boolean = item.addedByUserId == null

    /** Adding: an admin always; an editor when "Members can add items" is on. */
    public fun canAdd(
        actor: ItemActor,
        rules: ListRules,
    ): Boolean = actor.canEdit && (actor.isAdmin || rules.membersAdd)

    /**
     * Removing one item, in any way: long-press Delete, swipe, multi-select, moving it out (D20). Ticked means confirmed
     * (`isChecked`); a pending or crossed-out item is not ticked.
     */
    public fun canRemove(
        item: ListItem,
        actor: ItemActor,
        rules: ListRules,
    ): Boolean =
        when {
            !actor.canEdit -> false
            actor.isAdmin -> true
            item.isChecked -> rules.membersClear
            else -> rules.membersDeleteOwn && (mine(item, actor) || authorUnknown(item))
        }

    /** Clearing a ticked item, one or in bulk: any editor when "Members can clear ticked items" is on; admins always (D20). */
    public fun canClear(
        item: ListItem,
        actor: ItemActor,
        rules: ListRules,
    ): Boolean = item.isChecked && canRemove(item, actor, rules)

    /** Whether the person may clear any ticked item at all (decides whether the Clear action is shown). */
    public fun canClearAny(
        actor: ItemActor,
        rules: ListRules,
    ): Boolean = actor.canEdit && (actor.isAdmin || rules.membersClear)

    /**
     * What ticking [item] does. Admins tick at once. An editor ticks their own item always, and someone else's when "Members
     * can tick items off" is on; with approval on, either waits for an admin (D32, D33).
     */
    public fun tick(
        item: ListItem,
        actor: ItemActor,
        rules: ListRules,
    ): TickOutcome =
        when {
            !actor.canEdit -> TickOutcome.REFUSED
            actor.isAdmin -> TickOutcome.ALLOWED
            !mine(item, actor) && !rules.membersTick -> TickOutcome.REFUSED
            rules.tickApproval -> TickOutcome.PENDING
            else -> TickOutcome.ALLOWED
        }

    /** Unticking: an admin always; an editor when "Members can tick items off" is on, or the item is theirs. */
    public fun canUntick(
        item: ListItem,
        actor: ItemActor,
        rules: ListRules,
    ): Boolean = actor.canEdit && (actor.isAdmin || rules.membersTick || mine(item, actor))

    /**
     * Crossing out ("not needed"), P1: an admin always; an editor only with approval off, and then when "Members can tick items
     * off" is on or the item is theirs. Restoring a crossed-out item follows the tick toggle without the approval condition.
     */
    public fun canCrossOut(
        item: ListItem,
        actor: ItemActor,
        rules: ListRules,
    ): Boolean = actor.canEdit && (actor.isAdmin || (!rules.tickApproval && (rules.membersTick || mine(item, actor))))

    public fun canRestoreCrossOut(
        item: ListItem,
        actor: ItemActor,
        rules: ListRules,
    ): Boolean = actor.canEdit && (actor.isAdmin || rules.membersTick || mine(item, actor))

    /**
     * What a tap on [item] does now, as a widget's snapshot says it (docs/widgets/DESIGN.md W10; iOS `ItemRules.widgetTick`): on an
     * unticked item the tick outcome, on a ticked one `allowed` if the person may untick it and else `refused`, and `refused`
     * for a viewer.
     */
    public fun widgetTick(
        item: ListItem,
        actor: ItemActor,
        rules: ListRules,
    ): String {
        if (!actor.canEdit) return TICK_REFUSED
        if (item.isChecked) return if (canUntick(item, actor, rules)) TICK_ALLOWED else TICK_REFUSED
        return when (tick(item, actor, rules)) {
            TickOutcome.ALLOWED -> TICK_ALLOWED
            TickOutcome.PENDING -> TICK_PENDING
            TickOutcome.REFUSED -> TICK_REFUSED
        }
    }

    public const val TICK_ALLOWED: String = "allowed"
    public const val TICK_PENDING: String = "pending"
    public const val TICK_REFUSED: String = "refused"

    /** Withdrawing a pending tick: the ticker, or an admin who reviews it. */
    public fun canWithdraw(
        item: ListItem,
        actor: ItemActor,
    ): Boolean = item.isTickPending && actor.userId != null && item.tickPendingBy == actor.userId.lowercase()

    /** Approving or rejecting pending ticks: admins only. */
    public fun canReview(actor: ItemActor): Boolean = actor.canEdit && actor.isAdmin

    /** "Move to…" becomes "Copy to…" when the person may not remove the item (D27). */
    public fun moveBecomesCopy(
        item: ListItem,
        actor: ItemActor,
        rules: ListRules,
    ): Boolean = !canRemove(item, actor, rules)

    /**
     * The line that explains a hidden or disabled removal (§5.3 11), or null when removing is open. OWNER REVIEW copy.
     */
    public fun removalFootnote(
        actor: ItemActor,
        rules: ListRules,
    ): String? =
        when {
            !actor.canEdit || actor.isAdmin -> null
            !rules.membersDeleteOwn -> ItemRuleText.ONLY_ADMINS_DELETE
            else -> null
        }

    /** The pending ticks in [items], oldest first, for the admin banner and review sheet. */
    public fun pendingTicks(items: List<ListItem>): List<ListItem> =
        items.filter { it.isTickPending }.sortedWith(compareBy({ it.tickPendingAt }, { it.id.toString() }))

    /** How the server answered a tick PATCH asked back with `select=id,is_checked,tick_pending_by,crossed_out_at` (§5.3). */
    public fun tickReply(
        sentChecked: Boolean,
        storedChecked: Boolean,
        pendingBy: String?,
        me: String?,
    ): TickReply =
        when {
            !sentChecked -> if (storedChecked) TickReply.REFUSED else TickReply.ACCEPTED
            storedChecked -> TickReply.ACCEPTED
            pendingBy != null && me != null && pendingBy.lowercase() == me.lowercase() -> TickReply.PENDING
            else -> TickReply.REFUSED
        }

    /** A removal PATCH asked back with `select=id,deleted_at`: a row whose `deleted_at` is null means refused (§5.7). */
    public fun removalRefused(deletedAtInReply: String?): Boolean = deletedAtInReply == null
}

/** What a tick reply meant (§5.3). */
public enum class TickReply { ACCEPTED, PENDING, REFUSED }

/** New copy for the item rules; every line is OWNER REVIEW and promises no outcome the server can't guarantee (scope 35). */
public object ItemRuleText {
    // OWNER REVIEW
    public const val ONLY_ADMINS_DELETE: String = "Only admins can delete items others added."
    public const val ONLY_ADMINS_ADD: String = "Only admins can add items to this list."
    public const val ONLY_ADMINS_CLEAR: String = "Only admins can clear items on this list."
    public const val NOT_ADDED_NOTICE: String = "Not added: only admins add items to this list."
    public const val TICK_NOT_ALLOWED: String = "Only admins can tick items on this list."
    public const val WAITING_FOR_APPROVAL: String = "Waiting for approval"
}
