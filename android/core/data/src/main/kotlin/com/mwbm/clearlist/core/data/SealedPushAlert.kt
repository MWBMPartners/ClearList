package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.inbox.InboxNotifyDisplay
import com.mwbm.clearlist.core.data.inbox.InboxNotifyRoute
import com.mwbm.clearlist.core.sync.PushE2E
import java.util.UUID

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

    /**
     * A shopping notice's counts (category `live`, PUSH_E2E.md section 3.9): never an alert. The notice shows [checked] of [total] and
     * the app pulls [listIds]. Names are the device's own.
     */
    public data class Live(
        val checked: Int,
        val total: Int,
        val listIds: kotlin.collections.List<UUID>,
    ) : SealedPushAlert

    /** A `live` envelope that would not open or didn't make sense: dropped silently, never a generic alert (section 5, step 2). */
    public data object Dropped : SealedPushAlert

    public companion object {
        /** A data message is sealed when it carries a version (`v`). Without one, today's path stays. */
        public fun isSealed(data: Map<String, String>): Boolean = data.containsKey("v")

        /** Opens [data]'s envelope with the keys [keyFor] finds; never throws. */
        public fun resolve(
            data: Map<String, String>,
            keyFor: (String) -> ByteArray?,
        ): SealedPushAlert {
            val opened = PushE2E.open(data, keyFor)
            if (data["cat"] == "live") return opened?.let(::live) ?: Dropped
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

        /** `data` = `{live:"shopping", listIDs:"<id>,<id>", checked:"7", total:"12"}`, every value text; anything else is dropped. */
        private fun live(opened: PushE2E.Opened): SealedPushAlert {
            val data = opened.data
            if (data["live"] != "shopping") return Dropped
            val checked = data["checked"]?.toIntOrNull()?.takeIf { it >= 0 } ?: return Dropped
            val total = data["total"]?.toIntOrNull()?.takeIf { it >= checked } ?: return Dropped
            val ids =
                data["listIDs"].orEmpty().split(',').mapNotNull { id ->
                    id.trim().takeIf { it.isNotEmpty() }?.let { runCatching { UUID.fromString(it) }.getOrNull() }
                }
            return Live(checked, total, ids)
        }
    }
}
