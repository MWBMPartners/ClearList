package com.mwbm.clearlist.core.database

import java.util.UUID

/** A list's id, and the item ids that no row answers to any more. */
public typealias ListRemoved = (list: UUID, items: List<UUID>) -> Unit

/**
 * Deletes a list and tells [removed] once no copy of it is left, so what is kept beside the database can go with it. Every
 * way a list is removed comes through here. An item another row still shows keeps what is held under its id.
 */
internal suspend fun ClearlistDatabase.deleteList(
    accountScope: String,
    id: UUID,
    removed: ListRemoved,
) {
    val items = listItemDao().items(accountScope, id)
    clearListDao().delete(accountScope, id)
    if (clearListDao().allLists().any { it.id == id }) return
    val ids = items.flatMap { listOfNotNull(it.id, it.sameItemID) }.distinct()
    val held = if (ids.isEmpty()) emptySet() else listItemDao().holding(ids).flatMap { listOfNotNull(it.id, it.sameItemID) }.toSet()
    removed(id, ids.filterNot { it in held })
}
