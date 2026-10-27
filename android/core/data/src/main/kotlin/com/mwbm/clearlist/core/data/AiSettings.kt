package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.sync.PreferenceStore

/**
 * The AI & Automation switches (iOS `AISettings`): a master switch plus one per
 * kind of action. Shortcuts, App Actions and AI exports check these before
 * acting. [store] is null when settings can't be read; everything is then off.
 */
public class AiSettings(
    private val store: PreferenceStore?,
) {
    public companion object {
        public const val MASTER_KEY: String = "clearlist.ai.enabled"
        public const val ADDING_ITEMS_KEY: String = "clearlist.ai.addingItems"
        public const val READING_LISTS_KEY: String = "clearlist.ai.readingLists"
        public const val READING_SPENDING_KEY: String = "clearlist.ai.readingSpending"
        public const val CREATING_LISTS_KEY: String = "clearlist.ai.creatingLists"
        public const val CHECKING_OFF_KEY: String = "clearlist.ai.checkingOff"

        public val PERMISSION_KEYS: List<String> =
            listOf(ADDING_ITEMS_KEY, READING_LISTS_KEY, READING_SPENDING_KEY, CREATING_LISTS_KEY, CHECKING_OFF_KEY)
    }

    /** Off until the user turns it on. */
    public val isEnabled: Boolean get() = store?.getString(MASTER_KEY) == "true"

    public val canAddItems: Boolean get() = allows(ADDING_ITEMS_KEY)
    public val canReadLists: Boolean get() = allows(READING_LISTS_KEY)
    public val canReadSpending: Boolean get() = allows(READING_SPENDING_KEY)
    public val canCreateLists: Boolean get() = allows(CREATING_LISTS_KEY)
    public val canCheckOff: Boolean get() = allows(CHECKING_OFF_KEY)

    /**
     * Sub-permissions are on (as Settings shows them) until the user turns one
     * off, so an unset key allows the action; the master switch still gates them all.
     */
    public fun allows(key: String): Boolean = isEnabled && store?.getString(key) != "false"

    public fun set(
        key: String,
        on: Boolean,
    ) {
        store?.putString(key, on.toString())
    }

    /** Called first by every AI action: throws why [action] isn't allowed (AI off, or that permission off). */
    public fun require(
        allowed: Boolean,
        action: String,
    ) {
        if (allowed) return
        throw if (isEnabled) AiPermissionException.FeatureDisabled(action) else AiPermissionException.AiDisabled()
    }
}

/** Why an AI action was refused (iOS `AIPermissionError`), with the wording shown. */
public sealed class AiPermissionException(
    message: String,
) : Exception(message) {
    public class AiDisabled : AiPermissionException("AI & Automation is turned off. Enable it in Clearlist Settings → AI & Automation.")

    public class FeatureDisabled(
        public val action: String,
    ) : AiPermissionException("$action is turned off. Enable it in Clearlist Settings → AI & Automation.")
}
