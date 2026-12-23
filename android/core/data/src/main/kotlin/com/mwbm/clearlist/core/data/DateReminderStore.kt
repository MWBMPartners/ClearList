package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.ItemDates
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.ItemReminder
import com.mwbm.clearlist.core.featureslogic.ListNotifications
import com.mwbm.clearlist.core.featureslogic.ReminderAct
import com.mwbm.clearlist.core.featureslogic.ReminderHold
import com.mwbm.clearlist.core.featureslogic.ReminderOverride
import com.mwbm.clearlist.core.featureslogic.ReminderPlan
import com.mwbm.clearlist.core.featureslogic.ReminderSettings
import com.mwbm.clearlist.core.featureslogic.SnoozeChoice
import com.mwbm.clearlist.core.featureslogic.assigneeKey
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.core.sync.json
import com.mwbm.clearlist.core.sync.putJson
import kotlinx.coroutines.flow.first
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

    public fun settings(list: UUID): ReminderSettings = prefs.json(LIST + list, ReminderSettings.serializer(), JSON) ?: ReminderSettings()

    public fun set(
        settings: ReminderSettings,
        list: UUID,
    ): Unit = prefs.putJson(LIST + list, ReminderSettings.serializer(), settings.takeUnless { it == ReminderSettings() }, JSON)

    public fun override(item: UUID): ReminderOverride? = prefs.json(ITEM + item, ReminderOverride.serializer(), JSON)

    public fun set(
        override: ReminderOverride?,
        item: UUID,
    ): Unit = prefs.putJson(ITEM + item, ReminderOverride.serializer(), override?.takeUnless { it == ReminderOverride() }, JSON)

    /** Nothing when the item's dates have changed since. */
    public fun hold(
        item: UUID,
        mark: String,
    ): ReminderHold = prefs.json(HOLD + item, ReminderHold.serializer(), JSON)?.takeIf { it.mark == mark } ?: ReminderHold(mark)

    public fun set(
        hold: ReminderHold,
        item: UUID,
    ): Unit = prefs.putJson(HOLD + item, ReminderHold.serializer(), hold.takeUnless { it.isEmpty }, JSON)

    /** Another row has taken over from a deleted item: its choice and what has been delivered go with it. */
    public fun move(
        old: UUID,
        new: UUID,
    ) {
        override(old)?.let {
            set(it, new)
            set(null as ReminderOverride?, old)
        }
        since[old.toString()]?.let { since = since - old.toString() + (new.toString() to it) }

        fun renamed(key: String): String = if (key.startsWith("$old.")) "$new." + key.removePrefix("$old.") else key
        ledger = ledger.mapKeys { renamed(it.key) }
        prefs.json(HOLD + old, ReminderHold.serializer(), JSON)?.let { hold ->
            val moved =
                hold.copy(
                    snooze = hold.snooze?.let { it.copy(id = renamed(it.id)) },
                    dismissed = hold.dismissed.mapKeys { renamed(it.key) },
                )
            set(moved, new)
            set(ReminderHold(), old)
        }
    }

    /** When each item's dates were last seen to change, or its reminder was accepted. */
    public var since: Map<String, Since>
        get() = prefs.json(SINCE, SINCES, JSON).orEmpty()
        set(value) = prefs.putJson(SINCE, SINCES, value.ifEmpty { null }, JSON)

    /** Reminder id to the second it was set for. */
    public var ledger: Map<String, Long>
        get() = prefs.json(LEDGER, TIMES, JSON).orEmpty()
        set(value) = prefs.putJson(LEDGER, TIMES, value.ifEmpty { null }, JSON)

    private companion object {
        const val LIST = "clearlist.dateReminders.list."
        const val ITEM = "clearlist.dateReminders.item."
        const val HOLD = "clearlist.dateReminders.hold."
        const val SINCE = "clearlist.dateReminders.since"
        const val LEDGER = "clearlist.dateReminders.ledger"
        val JSON = Json { ignoreUnknownKeys = true }
        val SINCES = MapSerializer(String.serializer(), Since.serializer())
        val TIMES = MapSerializer(String.serializer(), Long.serializer())
    }
}

/** One item shown in several lists is one thing to be reminded of, under this id. */
public val ListItem.reminderId: UUID get() = sameItemId ?: id

/** The reminders for items' dates that this phone should hold (iOS `ItemReminders`). */
public class ItemDateReminders(
    prefs: PreferenceStore,
    /** A date's role word and day, in the person's words: "Expires 3 Mar 2027". */
    private val words: (role: String, day: String) -> String,
) {
    private val store = DateReminderStore(prefs)

    /** What is coming for one thing, however many lists show it. */
    public data class Pending(
        val item: ListItem,
        val list: ClearList,
        val reminders: List<ItemReminder>,
        val since: DateReminderStore.Since,
    )

    /**
     * The row that speaks for [thing]: while the item itself is among [rows], its own dates and settings decide; once it
     * has gone, the oldest row that reminds speaks for the others.
     */
    public fun speaker(
        thing: UUID,
        rows: List<Pair<ListItem, ClearList>>,
    ): Pair<ListItem, ClearList>? {
        val main = rows.firstOrNull { it.first.id == thing }
        val candidates =
            main?.let { listOf(it) }
                ?: rows.sortedWith(compareBy<Pair<ListItem, ClearList>> { it.first.createdAt }.thenBy { it.first.id.toString() })
        val override = store.override(thing)
        return candidates.firstOrNull { (item, list) ->
            !item.factsJson.isNullOrEmpty() && (override?.on ?: store.settings(list.treeRootId).on)
        }
    }

    /** The due and cancel-by reminders the phone gives this row anyway. */
    public fun others(
        item: ListItem,
        list: ClearList,
        myUserId: String?,
        now: Instant,
    ): List<Long> {
        val due = item.dueDate?.takeIf { it > now && ListNotifications.remindsHere(item, list, myUserId) }
        val cancelBy = ListNotifications.cancelByReminders(listOf(item to list), myUserId, now) { _, _ -> "" }
        return listOfNotNull(due?.epochSecond) + cancelBy.map { it.at.epochSecond }
    }

    public fun pending(
        thing: UUID,
        rows: List<Pair<ListItem, ClearList>>,
        myUserId: String?,
        now: Instant,
        zone: ZoneId,
        /** The stored logs; [plan] reads each once for all its items. */
        stored: Map<String, DateReminderStore.Since> = store.since,
        ledger: Map<String, Long> = store.ledger,
    ): Pending? {
        val (item, list) = speaker(thing, rows) ?: return null
        val facts = factsOf(item) ?: return null
        val seconds = now.epochSecond
        val mark = ReminderPlan.mark(facts, true)
        val since = stored[thing.toString()]?.takeIf { it.mark == mark } ?: DateReminderStore.Since(mark, seconds)
        val wanted =
            if (!sees(item, list, myUserId)) {
                emptyList()
            } else {
                ItemDates.reminders(
                    thing.toString(),
                    facts,
                    store.settings(list.treeRootId),
                    since = since.at,
                    now = seconds,
                    zone = zone,
                    override = store.override(thing),
                    closed = item.isChecked || item.isCrossedOut,
                )
            }
        val kept = ReminderPlan.without(wanted, others(item, list, myUserId, now), item.cancelByText != null, zone)
        val hold = store.hold(thing, mark)
        // A snoozed one waits only while the item could still be reminded of at all.
        val end = hold.snooze?.let { open(item, list, it, myUserId, now, zone) }
        val held = ReminderPlan.held(kept, hold, end, seconds)
        return Pending(item, list, ReminderPlan.undelivered(held, ledger, seconds), since)
    }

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
        val seen = HashMap<String, DateReminderStore.Since>()
        val out = mutableListOf<ListNotifications.DueReminder>()
        val stored = store.since
        val ledger = store.ledger
        for ((thing, rows) in items.distinctBy { it.first.id }.groupBy { it.first.reminderId }) {
            val found = pending(thing, rows, myUserId, now, zone, stored, ledger) ?: continue
            seen[thing.toString()] = found.since
            found.reminders.forEach { out += notice(it, found, myUserId, zone) }
        }
        if (seen != stored) store.since = seen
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

    /** When the date a reminder is for is over; null once it is, or the item is finished or not this person's to see. */
    public fun open(
        item: ListItem,
        list: ClearList,
        reminder: ItemReminder,
        myUserId: String?,
        now: Instant,
        zone: ZoneId,
    ): Long? {
        if (item.isChecked || item.isCrossedOut || !sees(item, list, myUserId)) return null
        val facts = factsOf(item) ?: return null
        return ItemDates.end(reminder.dateID, reminder.day, facts, now.epochSecond, zone)
    }

    public fun choices(
        item: ListItem,
        list: ClearList,
        now: Long,
        end: Long,
        zone: ZoneId,
    ): List<Pair<SnoozeChoice, Long>> {
        val settings = store.settings(list.treeRootId)
        val time = store.override(item.reminderId)?.time ?: settings.time
        return ReminderPlan.snoozeChoices(now, end, time, settings.quietFrom, settings.quietTo, zone)
    }

    /** The last reminder of [thing]'s that has been delivered, from the ledger. */
    public fun delivered(
        thing: UUID,
        item: ListItem,
        now: Long,
    ): ItemReminder? {
        val prefix = "$thing."
        val last =
            store.ledger.entries
                .filter { it.key.startsWith(prefix) && it.value <= now }
                .maxWithOrNull(compareBy<Map.Entry<String, Long>> { it.value }.thenBy { it.key }) ?: return null
        val parts = last.key.removePrefix(prefix).split('.')
        if (parts.size < 3 || parts[parts.size - 2].length != 8) return null
        val dateID = parts.dropLast(2).joinToString(".")
        val digits = parts[parts.size - 2]
        val role = factsOf(item)?.dates?.firstOrNull { it.id == dateID }?.role ?: return null
        val day = "${digits.substring(0, 4)}-${digits.substring(4, 6)}-${digits.substring(6)}"
        return ItemReminder(last.key, last.value, dateID, role.raw, day, "before")
    }

    /**
     * Dismisses a reminder ([choice] null), or puts it off. The item isn't touched. Nothing happens once the date is over or
     * the item finished: its reminders have gone anyway.
     */
    public fun answer(
        thing: UUID,
        reminder: ItemReminder,
        choice: SnoozeChoice?,
        rows: List<Pair<ListItem, ClearList>>,
        myUserId: String?,
        now: Instant,
        zone: ZoneId,
    ) {
        val (item, list) = speaker(thing, rows) ?: return
        val facts = factsOf(item) ?: return
        val hold = store.hold(thing, ReminderPlan.mark(facts, true))
        if (choice == null) {
            store.set(ReminderPlan.dismissing(reminder, hold), thing)
            return
        }
        val end = open(item, list, reminder, myUserId, now, zone) ?: return
        val at = ReminderPlan.snoozeTime(choice, choices(item, list, now.epochSecond, end, zone)) ?: return
        store.set(ReminderPlan.snoozing(reminder, thing.toString(), at, hold), thing)
    }

    private fun factsOf(item: ListItem): ItemFacts? = (ItemFacts.read(item.factsJson) as? ItemFacts.Reading.Facts)?.facts

    private fun sees(
        item: ListItem,
        list: ClearList,
        myUserId: String?,
    ): Boolean {
        val mine = item.assigneeKey == null || (myUserId != null && item.assignedToUserId.equals(myUserId, ignoreCase = true))
        return !list.isTemplate && !list.isArchived && (!list.isSharedRemotely || mine)
    }

    private fun notice(
        reminder: ItemReminder,
        found: Pending,
        myUserId: String?,
        zone: ZoneId,
    ): ListNotifications.DueReminder {
        val (item, list) = found
        // The buttons offered are the ones that still fit when it arrives.
        val at = Instant.ofEpochSecond(reminder.at)
        val offered =
            open(item, list, reminder, myUserId, at, zone)
                ?.let { end -> choices(item, list, reminder.at, end, zone).map { it.first } }
                .orEmpty()
        return ListNotifications.DueReminder(
            PREFIX + reminder.id,
            ListNotifications.Notice("⏰ ${item.name}", "${words(reminder.role, reminder.day)} · ${list.name}", list.treeRootId),
            at,
            ReminderAct(item.reminderId.toString(), reminder, ReminderAct.ON_NOTIFICATION.filter { it in offered }),
        )
    }

    private companion object {
        /** Under the due prefix, as on the iPhone. */
        const val PREFIX = "clearlist.due.date."
    }
}

/** Every row of the thing reminded under [thing], with its list, on the lists [scope] sees. */
public suspend fun ListStore.rowsOf(
    thing: UUID,
    scope: String,
): List<Pair<ListItem, ClearList>> =
    visibleItems(scope).first().entries.flatMap { (key, held) ->
        val rows = held.filter { it.reminderId == thing }
        val list = if (rows.isEmpty()) null else list(key)
        if (list == null) emptyList() else rows.map { it to list }
    }

/**
 * An item shown in several lists reminds once (ARCHITECTURE A12, UNI-04): a plain row stays quiet while the item it shows is
 * still here ([here]: every item's id). Once it has gone, [ItemDateReminders.plan] picks one of the rows that are left.
 */
public fun List<Pair<ListItem, ClearList>>.remindingOnce(here: Set<UUID>): List<Pair<ListItem, ClearList>> =
    filterNot { (item, _) -> item.sameItemId?.let { it in here } == true }
