package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.sync.fitServerBounds
import java.util.UUID

/*
 * iOS runs `fitServerBounds` on its own models whenever it sends or backs them up (`outgoingFields` and
 * `outgoingMetadata`, ServicesSharedListSyncEngine.swift:1486-1494; `shareList` :385-386; the backup's `Snapshot`,
 * ServicesSupabaseService.swift:30-32), so the device keeps exactly what the server got (SYNC_SPEC §7.2). These cut
 * stored rows the same way: each as stored now, in one transaction with the read, so an edit written meanwhile is cut
 * rather than overwritten, and a row already within the bounds isn't written at all.
 */

/** [list] cut to the server bounds where it's stored ([ClearList.fitServerBounds]; items separately). Null when it has gone. */
internal suspend fun SharedListStore.fitListToServerBounds(
    list: ClearList,
    scope: String,
): ClearList? = if (list.fitServerBounds() == list) list else updateList(list.id, scope) { it.fitServerBounds() }

/** [item] of list [listId] cut to the server bounds where it's stored ([ListItem.fitServerBounds]). Null when it has gone. */
internal suspend fun SharedListStore.fitItemToServerBounds(
    listId: UUID,
    item: ListItem,
    scope: String,
): ListItem? = if (item.fitServerBounds() == item) item else updateItem(listId, item.id, scope) { it.fitServerBounds() }

/** The copy of [listId] that [scope] reaches and all its items, cut where they're stored, as stored afterwards. Null when it has gone. */
internal suspend fun SharedListStore.fitToServerBounds(
    listId: UUID,
    scope: String,
): Pair<ClearList, List<ListItem>>? {
    val list = list(listId, scope)?.let { fitListToServerBounds(it, scope) } ?: return null
    return list to items(listId, scope).mapNotNull { fitItemToServerBounds(listId, it, scope) }
}
