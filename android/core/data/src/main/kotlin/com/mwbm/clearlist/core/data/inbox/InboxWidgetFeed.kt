package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.featureslogic.WidgetInboxSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

/**
 * What the Smart Inbox widget knows (iOS `writeWidgetInbox`, called wherever the inbox store publishes the count `InboxBadge` shows;
 * docs/widgets/DESIGN.md §5.5, W26): the toolbar badge's count, and whether the account has the inbox, which is when the toolbar
 * icon shows (smart filing is on, or the inbox holds anything). Nothing else: no sender, subject, merchant or item.
 */
public object InboxWidgetFeed {
    public fun snapshot(
        smartFiling: Boolean,
        state: InboxStoreState,
    ): WidgetInboxSnapshot =
        WidgetInboxSnapshot(
            count = maxOf(state.unresolvedCount, 0),
            enabled = smartFiling || state.rows.isNotEmpty(),
        )

    /** The snapshot now, then after each change of the switch or the store. */
    public fun flow(
        settings: AppSettings,
        state: Flow<InboxStoreState>,
    ): Flow<WidgetInboxSnapshot> = combine(InboxSmartFiling.flow(settings), state) { on, store -> snapshot(on, store) }
}
