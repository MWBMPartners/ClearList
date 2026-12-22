package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.ItemDates
import com.mwbm.clearlist.core.featureslogic.ReminderSettings
import com.mwbm.clearlist.core.sync.PreferenceStore
import java.util.UUID

/**
 * What this phone keeps under a list's id or its items' ids outside the database: the detail rows it shows and their order, the purpose that
 * was suggested for it, and date reminders. It stays with the list, at sign-out too, and goes when the list goes or its
 * account is deleted (iOS `ListLocalData`). [items] are the ids no row answers to any more.
 */
public fun forgetListData(
    prefs: PreferenceStore,
    list: UUID,
    items: Collection<UUID>,
) {
    prefs.remove("clearlist.listDetails.$list")
    prefs.remove("clearlist.listDetails.$list.sort")
    prefs.remove("clearlist.purpose.suggested.$list")
    val reminders = DateReminderStore(prefs)
    reminders.set(ReminderSettings(), list)
    for (item in items) {
        reminders.set(null, item)
        prefs.remove("clearlist.dateReminders.hold.$item")
    }
    val gone = items.map { it.toString() }.toSet()
    reminders.since = reminders.since.filterKeys { it !in gone }
    val prefixes = gone.map(ItemDates::prefix)
    reminders.ledger = reminders.ledger.filterKeys { id -> prefixes.none(id::startsWith) }
}
