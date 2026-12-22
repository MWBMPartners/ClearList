package com.mwbm.clearlist.core.model

/**
 * Where a capture was started (API_CONTRACT §19.8; iOS `InboxOrigin`): evidence for where to suggest it, never access to
 * anything.
 */
public data class CaptureOrigin(
    /** `list`, `group`, `project`, `trip` or `item`. */
    val kind: String,
    val id: String,
) {
    public companion object {
        /** Started on [list]. A stop is its trip (iOS `InboxOrigin(_ list:)`, ViewsSmartCapture.swift). */
        public fun of(list: ClearList): CaptureOrigin {
            val kind =
                when {
                    list.isItinerary || list.isStop -> "trip"
                    list.isGroup -> "group"
                    list.isProject -> "project"
                    else -> "list"
                }
            val root = if (list.isStop) list.rootListId ?: list.parentListId ?: list.id else list.id
            return CaptureOrigin(kind, root.toString().lowercase())
        }

        /** "Add from Photo or File" on an item: what is read is details for it (§19.6). */
        public fun of(item: ListItem): CaptureOrigin = CaptureOrigin("item", item.id.toString().lowercase())
    }
}
