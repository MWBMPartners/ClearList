package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings

/**
 * Whether a capture's text is read in blocks (iOS `InboxOCR.inBlocks`): only while the server reads any kind of capture for this
 * account (API_CONTRACT §19.4 `universal`). [InboxStore] writes it, and the share target and the app read it. Off (the default), the
 * text is V1's to the byte.
 */
public object InboxReadsBlocks {
    public fun isOn(settings: AppSettings): Boolean = settings[AppSetting.INBOX_UNIVERSAL]

    /** Throws `IOException` when it can't be written. */
    public suspend fun set(
        settings: AppSettings,
        on: Boolean,
    ) {
        if (isOn(settings) != on) settings.set(AppSetting.INBOX_UNIVERSAL, on)
    }
}
