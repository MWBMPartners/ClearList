package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import kotlinx.coroutines.flow.Flow

/**
 * "Smart filing" on or off (iOS `InboxSmartFiling`, ServicesInboxUploader.swift; key `clearlist.inbox.smartFiling`). The Smart
 * Inbox settings write it; the share target and the app read it. Off (the default) leaves today's share flows exactly as they are.
 */
public object InboxSmartFiling {
    public const val KEY: String = "clearlist.inbox.smartFiling"

    public fun isEnabled(settings: AppSettings): Boolean = settings[AppSetting.INBOX_SMART_FILING]

    /** The switch now, then each change. */
    public fun flow(settings: AppSettings): Flow<Boolean> = settings.flow(AppSetting.INBOX_SMART_FILING)

    /** Throws `IOException` when it can't be written. */
    public suspend fun setEnabled(
        settings: AppSettings,
        enabled: Boolean,
    ) {
        settings.set(AppSetting.INBOX_SMART_FILING, enabled)
    }
}
