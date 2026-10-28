package com.mwbm.clearlist.core.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf

/**
 * The AI & Automation switches (iOS `AISettings`, `UtilitiesAISettings.swift`):
 * a master switch plus one per kind of action, stored as [AppSettings].
 * Shortcuts, App Actions and AI exports check these before acting.
 * [settings] is null when settings can't be read; everything is then off.
 */
public class AiSettings(
    private val settings: AppSettings?,
) {
    public companion object {
        public val MASTER: AppSetting<Boolean> = AppSetting.AI_ENABLED

        /** One switch per kind of action, in Settings' order. */
        public val PERMISSIONS: List<AppSetting<Boolean>> =
            listOf(
                AppSetting.AI_ADDING_ITEMS,
                AppSetting.AI_READING_LISTS,
                AppSetting.AI_READING_SPENDING,
                AppSetting.AI_CREATING_LISTS,
                AppSetting.AI_CHECKING_OFF,
            )

        public val MASTER_KEY: String = MASTER.key
        public val ADDING_ITEMS_KEY: String = AppSetting.AI_ADDING_ITEMS.key
        public val READING_LISTS_KEY: String = AppSetting.AI_READING_LISTS.key
        public val READING_SPENDING_KEY: String = AppSetting.AI_READING_SPENDING.key
        public val CREATING_LISTS_KEY: String = AppSetting.AI_CREATING_LISTS.key
        public val CHECKING_OFF_KEY: String = AppSetting.AI_CHECKING_OFF.key

        public val PERMISSION_KEYS: List<String> = PERMISSIONS.map { it.key }
    }

    /** Off until the user turns it on. */
    public val isEnabled: Boolean get() = settings?.get(MASTER) ?: false

    public val canAddItems: Boolean get() = allows(AppSetting.AI_ADDING_ITEMS)
    public val canReadLists: Boolean get() = allows(AppSetting.AI_READING_LISTS)
    public val canReadSpending: Boolean get() = allows(AppSetting.AI_READING_SPENDING)
    public val canCreateLists: Boolean get() = allows(AppSetting.AI_CREATING_LISTS)
    public val canCheckOff: Boolean get() = allows(AppSetting.AI_CHECKING_OFF)

    /**
     * Sub-permissions are on (as Settings shows them) until the user turns one
     * off, so an unset switch allows the action; the master switch still gates them all.
     */
    public fun allows(permission: AppSetting<Boolean>): Boolean = isEnabled && settings?.get(permission) != false

    /** [allows], as it changes. */
    public fun allowsFlow(permission: AppSetting<Boolean>): Flow<Boolean> {
        val settings = settings ?: return flowOf(false)
        return combine(settings.flow(MASTER), settings.flow(permission)) { master, allowed -> master && allowed }
    }

    public suspend fun set(
        switch: AppSetting<Boolean>,
        on: Boolean,
    ) {
        settings?.set(switch, on)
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
