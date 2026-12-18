package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.inbox.InboxNotifyDisplay
import com.mwbm.clearlist.core.data.inbox.InboxNotifyRoute
import com.mwbm.clearlist.core.sync.PushE2E

/**
 * What to post for an end-to-end sealed FCM message (docs/gdpr/PUSH_E2E.md section 5.2; iOS's extension, `PushE2E.opened`).
 * Opened, it is exactly today's alert, routed by today's routers; if it won't open it is "ClearList" / "New activity" on the
 * category's channel, and a tap opens the inbox for an inbox alert or just the app for a list alert.
 */
public sealed interface SealedPushAlert {
    /** A shared-list, bill or settlement alert for the `shared_lists` channel. */
    public data class List(
        val push: SharedListPush,
    ) : SealedPushAlert

    /** A Smart Inbox alert for the `smart_inbox` channel: its count, and whether only the generic text may show. */
    public data class Inbox(
        val route: InboxNotifyRoute,
        val count: Int?,
        val generic: Boolean,
    ) : SealedPushAlert

    public companion object {
        /** A data message is sealed when it carries a version (`v`). Without one, today's path stays. */
        public fun isSealed(data: Map<String, String>): Boolean = data.containsKey("v")

        /** Opens [data]'s envelope with the keys [keyFor] finds; never throws. */
        public fun resolve(
            data: Map<String, String>,
            keyFor: (String) -> ByteArray?,
        ): SealedPushAlert {
            val opened = PushE2E.open(data, keyFor)
            val inbox = data["cat"] == "inbox"
            if (inbox) {
                val route = opened?.let { InboxNotifyRoute.of(it.data) }
                return if (route != null) {
                    Inbox(route, InboxNotifyDisplay.count(opened.body), generic = false)
                } else {
                    Inbox(InboxNotifyRoute("digest", null), null, generic = true)
                }
            }
            val push = opened?.let { SharedListPush.of(it.data, it.title, it.body) }
            return List(push ?: SharedListPush(PushE2E.GENERIC_TITLE, PushE2E.GENERIC_BODY, listId = null))
        }
    }
}
