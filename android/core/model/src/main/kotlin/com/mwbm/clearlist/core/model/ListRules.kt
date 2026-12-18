package com.mwbm.clearlist.core.model

/**
 * The owner's List Rules: five toggles that apply to members who can edit (viewers stay read-only, admins always do
 * everything). Server-enforced; the app mirrors them to hide what a person can't do (docs/groups/DESIGN.md D29, D32).
 * Read-only on the client: writes go through `clearlist_set_list_rules` only.
 */
public data class ListRules(
    val membersAdd: Boolean = true,
    val membersTick: Boolean = true,
    val tickApproval: Boolean = false,
    val membersClear: Boolean = true,
    val membersDeleteOwn: Boolean = true,
) {
    /** The preset these toggles match: computed, never stored (D32). */
    val preset: RulesPreset
        get() =
            when (this) {
                EVERYDAY -> RulesPreset.EVERYDAY
                CHORES -> RulesPreset.CHORES
                else -> RulesPreset.CUSTOM
            }

    public companion object {
        /** Everyday: all toggles on, approval off. */
        public val EVERYDAY: ListRules = ListRules()

        /** Chores: approval on, clearing and deleting off; adding and ticking stay on. */
        public val CHORES: ListRules = ListRules(tickApproval = true, membersClear = false, membersDeleteOwn = false)
    }
}

/** The presets of List Rules; [CUSTOM] shows when the toggles match neither (scope 20). */
public enum class RulesPreset(
    public val key: String,
) {
    EVERYDAY("everyday"),
    CHORES("chores"),
    CUSTOM("custom"),
    ;

    /** The rules this preset sets; null for [CUSTOM]. */
    public val rules: ListRules?
        get() =
            when (this) {
                EVERYDAY -> ListRules.EVERYDAY
                CHORES -> ListRules.CHORES
                CUSTOM -> null
            }

    public companion object {
        public fun fromKey(key: String?): RulesPreset = entries.firstOrNull { it.key == key } ?: CUSTOM
    }
}
