package com.mwbm.clearlist.core.wear

/** A list's rules as the server stores them (`grocery_lists.rule_*`); a missing column reads as Everyday's value. */
public data class WatchRuleSet(
    val membersAdd: Boolean = true,
    val membersTick: Boolean = true,
    val tickApproval: Boolean = false,
    val membersClear: Boolean = true,
    val membersDeleteOwn: Boolean = true,
)

/** Who the person is on one list: `owner`, `editor` or `viewer`, whether they review ticks, and their id. */
public data class WatchActor(
    val userId: String?,
    val role: String,
    val isAdmin: Boolean,
) {
    /** Viewers never write. */
    val canEdit: Boolean get() = role != "viewer"
}

/**
 * The item rules the standalone watch applies to the rows it reads, so a row says what a tap does exactly as the phone's snapshot
 * would (docs/widgets/DESIGN.md W10; a port of `ItemRules.canAdd`, `tick`, `canUntick`, `widgetTick`, `canReview`). `WatchRulesParityTest`
 * (in `:core:data`, which sees both) runs the whole truth table through both.
 */
public object WatchRules {
    private fun mine(
        addedBy: String?,
        actor: WatchActor,
    ): Boolean = actor.userId != null && addedBy?.lowercase() == actor.userId.lowercase()

    public fun canAdd(
        actor: WatchActor,
        rules: WatchRuleSet,
    ): Boolean = actor.canEdit && (actor.isAdmin || rules.membersAdd)

    public fun canUntick(
        addedBy: String?,
        actor: WatchActor,
        rules: WatchRuleSet,
    ): Boolean = actor.canEdit && (actor.isAdmin || rules.membersTick || mine(addedBy, actor))

    /** `allowed`, `pending` or `refused`: what a tap does on an item added by [addedBy] (an account id). */
    public fun widgetTick(
        isChecked: Boolean,
        addedBy: String?,
        actor: WatchActor,
        rules: WatchRuleSet,
    ): String {
        if (!actor.canEdit) return WatchItemSnapshot.TICK_REFUSED
        if (isChecked) return if (canUntick(addedBy, actor, rules)) WatchItemSnapshot.TICK_ALLOWED else WatchItemSnapshot.TICK_REFUSED
        return when {
            actor.isAdmin -> WatchItemSnapshot.TICK_ALLOWED
            !mine(addedBy, actor) && !rules.membersTick -> WatchItemSnapshot.TICK_REFUSED
            rules.tickApproval -> WatchItemSnapshot.TICK_PENDING
            else -> WatchItemSnapshot.TICK_ALLOWED
        }
    }

    public fun canReview(actor: WatchActor): Boolean = actor.canEdit && actor.isAdmin
}

/** Splitting what was said or typed into item names, as the phone does (`ItemNameSplitting`): "milk and eggs, bread; also butter". */
public object WatchItemNames {
    private val joiners = Regex("""\s+(?:and|also)\s+""", RegexOption.IGNORE_CASE)
    private val separators = Regex("[,;\n\r]")

    public fun names(text: String): List<String> =
        joiners
            .replace(text, ",")
            .split(separators)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
}
