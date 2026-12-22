package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.ItemDates
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.ItemReminder
import com.mwbm.clearlist.core.featureslogic.ListNotifications
import com.mwbm.clearlist.core.featureslogic.ReminderOverride
import com.mwbm.clearlist.core.featureslogic.ReminderPlan
import com.mwbm.clearlist.core.featureslogic.ReminderSettings
import com.mwbm.clearlist.core.featureslogic.assigneeKey
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** One person's reminder choices, on this phone only: never on the list, so never on a shared one (iOS `DateReminderStore`). */
public class DateReminderStore(
    private val prefs: PreferenceStore,
) {
    @Serializable
    public data class Since(
        val mark: String,
        val at: Long,
    )

    public fun settings(list: UUID): ReminderSettings = read(LIST + list, ReminderSettings.serializer()) ?: ReminderSettings()

    public fun set(
        settings: ReminderSettings,
        list: UUID,
    ): Unit = write(LIST + list, ReminderSettings.serializer(), settings.takeUnless { it == ReminderSettings() })

    public fun override(item: UUID): ReminderOverride? = read(ITEM + item, ReminderOverride.serializer())

    public fun set(
        override: ReminderOverride?,
        item: UUID,
    ): Unit = write(ITEM + item, ReminderOverride.serializer(), override?.takeUnless { it == ReminderOverride() })

    /** When each item's dates were last seen to change, or its reminder was accepted. */
    public var since: Map<String, Since>
        get() = read(SINCE, SINCES).orEmpty()
        set(value) = write(SINCE, SINCES, value.ifEmpty { null })

    /** Reminder id to the second it was set for. */
    public var ledger: Map<String, Long>
        get() = read(LEDGER, TIMES).orEmpty()
        set(value) = write(LEDGER, TIMES, value.ifEmpty { null })

    private fun <T> read(
        key: String,
        serializer: KSerializer<T>,
    ): T? = prefs.getString(key)?.let { runCatching { JSON.decodeFromString(serializer, it) }.getOrNull() }

    private fun <T> write(
        key: String,
        serializer: KSerializer<T>,
        value: T?,
    ) {
        if (value == null) prefs.remove(key) else prefs.putString(key, JSON.encodeToString(serializer, value))
    }

    private companion object {
        const val LIST = "clearlist.dateReminders.list."
        const val ITEM = "clearlist.dateReminders.item."
        const val SINCE = "clearlist.dateReminders.since"
        const val LEDGER = "clearlist.dateReminders.ledger"
        val JSON = Json { ignoreUnknownKeys = true }
        val SINCES = MapSerializer(String.serializer(), Since.serializer())
        val TIMES = MapSerializer(String.serializer(), Long.serializer())
    }
}

/** The reminders for items' dates that this phone should hold (iOS `ItemReminders`). */
public class ItemDateReminders(
    prefs: PreferenceStore,
    /** A date's role word and day, in the person's words: "Expires 3 Mar 2027". */
    private val words: (role: String, day: String) -> String,
) {
    private val store = DateReminderStore(prefs)

    /**
     * Every reminder wanted for [items] from [now] on, leaving out what the phone already says (`ReminderPlan`). [items] are
     * on lists this account sees; on a shared list only the person's own items and nobody's remind.
     */
    public fun plan(
        items: List<Pair<ListItem, ClearList>>,
        myUserId: String?,
        now: Instant,
        zone: ZoneId,
    ): List<ListNotifications.DueReminder> {
        val seconds = now.epochSecond
        val ledger = store.ledger
        val before = store.since
        val seen = HashMap<String, DateReminderStore.Since>()
        val out = mutableListOf<ListNotifications.DueReminder>()
        for ((item, list) in items.distinctBy { it.first.id }) {
            if (list.isTemplate || list.isArchived) continue
            val facts = (ItemFacts.read(item.factsJson) as? ItemFacts.Reading.Facts)?.facts ?: continue
            val settings = store.settings(list.treeRootId)
            val override = store.override(item.id)
            val on = override?.on ?: settings.on
            val mine = item.assigneeKey == null || (myUserId != null && item.assignedToUserId.equals(myUserId, ignoreCase = true))
            if (!on || (list.isSharedRemotely && !mine)) continue
            val key = item.id.toString()
            val mark = ReminderPlan.mark(facts, on)
            val held = before[key]?.takeIf { it.mark == mark } ?: DateReminderStore.Since(mark, seconds)
            seen[key] = held
            val reminders =
                ItemDates.reminders(
                    key,
                    facts,
                    settings,
                    since = held.at,
                    now = seconds,
                    zone = zone,
                    override = override,
                    closed = item.isChecked || item.isCrossedOut,
                )
            val others = mutableListOf<Long>()
            item.dueDate?.takeIf { ListNotifications.remindsHere(item, list, myUserId) }?.let { others += it.epochSecond }
            ListNotifications.cancelByReminders(listOf(item to list), myUserId, now) { _, _ -> "" }.forEach { others += it.at.epochSecond }
            val kept = ReminderPlan.without(reminders, others, item.cancelByText != null, zone)
            ReminderPlan.undelivered(kept, ledger, seconds).forEach { out += notice(it, item, list) }
        }
        if (seen != before) store.since = seen
        return out.sortedWith(compareBy<ListNotifications.DueReminder> { it.at }.thenBy { it.id })
    }

    /** What is now pending, out of the ids [plan] last answered. */
    public fun scheduled(
        kept: List<ListNotifications.DueReminder>,
        now: Instant,
    ) {
        val times = kept.filter { it.id.startsWith(PREFIX) }.associate { it.id.removePrefix(PREFIX) to it.at.epochSecond }
        val next = ReminderPlan.ledger(store.ledger, times, now.epochSecond)
        if (next != store.ledger) store.ledger = next
    }

    private fun notice(
        reminder: ItemReminder,
        item: ListItem,
        list: ClearList,
    ) = ListNotifications.DueReminder(
        PREFIX + reminder.id,
        ListNotifications.Notice("⏰ ${item.name}", "${words(reminder.role, reminder.day)} · ${list.name}", list.treeRootId),
        Instant.ofEpochSecond(reminder.at),
    )

    private companion object {
        /** Under the due prefix, as on the iPhone. */
        const val PREFIX = "clearlist.due.date."
    }
}

/**
 * An item shown in several lists reminds once (ARCHITECTURE A12, UNI-04): a plain row stays quiet while the item it shows is
 * still here ([here]: every item's id).
 */
public fun List<Pair<ListItem, ClearList>>.remindingOnce(here: Set<UUID>): List<Pair<ListItem, ClearList>> =
    filterNot { (item, _) -> item.sameItemId?.let { it in here } == true }
