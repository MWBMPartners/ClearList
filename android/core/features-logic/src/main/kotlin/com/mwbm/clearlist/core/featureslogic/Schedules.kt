package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.RecurrenceFrequency
import com.mwbm.clearlist.core.model.ShareRole
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID

/**
 * A time of day that repeats: daily, on a weekday, or on a day of the month
 * (iOS `DateComponents` for `Calendar.nextDate`). [weekday] counts like iOS:
 * Sunday = 1 … Saturday = 7.
 */
public data class RepeatingTime(
    val hour: Int,
    val minute: Int,
    val weekday: Int? = null,
    val dayOfMonth: Int? = null,
) {
    /**
     * The first matching instant strictly after [after] (iOS `nextDate(after:matching:matchingPolicy: .nextTime)`).
     * A time the clocks skip becomes the first moment after the gap; a time
     * that happens twice gives whichever comes first after [after]. Null when
     * nothing matches within ten years (an impossible day of the month).
     */
    public fun nextAfter(
        after: Instant,
        zone: ZoneId,
    ): Instant? {
        val time = LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59))
        var day = after.atZone(zone).toLocalDate().minusDays(1)
        repeat(3_700) {
            if (matches(day)) {
                candidates(LocalDateTime.of(day, time), zone).firstOrNull { it > after }?.let { return it }
            }
            day = day.plusDays(1)
        }
        return null
    }

    private fun matches(day: LocalDate): Boolean =
        (weekday == null || iosWeekday(day.dayOfWeek) == weekday) && (dayOfMonth == null || day.dayOfMonth == dayOfMonth)

    private fun candidates(
        local: LocalDateTime,
        zone: ZoneId,
    ): List<Instant> {
        val offsets = zone.rules.getValidOffsets(local)
        if (offsets.isEmpty()) return listOf(zone.rules.getTransition(local).instant)
        return offsets.map { local.toInstant(it) }.sorted()
    }

    public companion object {
        /** Sunday = 1 … Saturday = 7, as iOS stores weekdays. */
        public fun iosWeekday(day: DayOfWeek): Int = day.value % 7 + 1
    }
}

/** Recurring resets and reminders on a list (iOS `ClearList` recurrence extension and `NotificationService`). */
public object ListSchedule {
    public fun label(frequency: RecurrenceFrequency): String =
        when (frequency) {
            RecurrenceFrequency.OFF -> "Off"
            RecurrenceFrequency.DAILY -> "Daily"
            RecurrenceFrequency.WEEKLY -> "Weekly"
            RecurrenceFrequency.MONTHLY -> "Monthly"
        }

    public fun isRecurring(list: ClearList): Boolean = list.recurrence != RecurrenceFrequency.OFF

    /** Whether the card shows a schedule badge. */
    public fun hasSchedule(list: ClearList): Boolean = isRecurring(list) || list.reminderEnabled

    /** When the list resets (weekly defaults to Sunday, monthly to the 1st); null when it doesn't. */
    public fun resetTime(list: ClearList): RepeatingTime? =
        when (list.recurrence) {
            RecurrenceFrequency.OFF -> null
            RecurrenceFrequency.DAILY -> RepeatingTime(list.recurrenceHour, list.recurrenceMinute)
            RecurrenceFrequency.WEEKLY -> RepeatingTime(list.recurrenceHour, list.recurrenceMinute, weekday = list.recurrenceWeekday ?: 1)
            RecurrenceFrequency.MONTHLY -> RepeatingTime(list.recurrenceHour, list.recurrenceMinute, dayOfMonth = list.recurrenceDay ?: 1)
        }

    /** The repeating reminder on a recurring list (its own weekday, else the reset's). */
    public fun repeatingReminderTime(list: ClearList): RepeatingTime? =
        when (list.recurrence) {
            RecurrenceFrequency.OFF -> null
            RecurrenceFrequency.DAILY -> RepeatingTime(list.reminderHour, list.reminderMinute)
            RecurrenceFrequency.WEEKLY ->
                RepeatingTime(
                    list.reminderHour,
                    list.reminderMinute,
                    weekday =
                        list.reminderWeekday ?: list.recurrenceWeekday ?: 1,
                )
            RecurrenceFrequency.MONTHLY -> RepeatingTime(list.reminderHour, list.reminderMinute, dayOfMonth = list.recurrenceDay ?: 1)
        }

    public fun nextResetDate(
        list: ClearList,
        after: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Instant? = resetTime(list)?.nextAfter(after, zone)

    /** The next reminder: each cycle on a recurring list, else the one-time date while it's ahead. */
    public fun nextReminderDate(
        list: ClearList,
        after: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
    ): Instant? {
        if (!list.reminderEnabled) return null
        if (isRecurring(list)) return repeatingReminderTime(list)?.nextAfter(after, zone)
        return list.reminderDate?.takeIf { it > after }
    }

    /** The most recent reset at or before [now] after [after]; null when none is due. Bounded, so a daily list left for years still ends. */
    public fun latestResetDate(
        list: ClearList,
        after: Instant,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): Instant? {
        var latest: Instant? = null
        var cursor = after
        repeat(5_000) {
            val next = nextResetDate(list, cursor, zone)?.takeIf { it <= now } ?: return latest
            latest = next
            cursor = next
        }
        return latest
    }

    /**
     * Un-ticks what was ticked before the reset at [due] (keeping the items and
     * who's doing them), and restores what was crossed out before it. Ticks and
     * cross-outs since belong to the new cycle and stay, so the same reset on two
     * of the owner's devices changes nothing more (ModelsList.swift:250-268).
     */
    public fun resetForNewCycle(
        list: ClearList,
        items: List<ListItem>,
        due: Instant,
        now: Instant = Instant.now(),
    ): Pair<ClearList, List<ListItem>> {
        val reset =
            items.map { item ->
                val crossedOutAt = item.crossedOutAt
                when {
                    // An untick never brings a leftover cross-out back (as `withChecked`).
                    item.isChecked && (item.checkedAt ?: Instant.MIN) < due ->
                        item.copy(isChecked = false, checkedAt = null, checkedBy = null).withCrossOutCleared()
                    crossedOutAt != null && crossedOutAt < due -> item.withCrossOutCleared()
                    else -> item
                }
            }
        return list.copy(completedAt = null, lastResetAt = now, updatedAt = now) to reset
    }

    /** A shared list resets only on its owner's devices (for everyone); members' schedules there only remind. */
    public fun resetsHere(list: ClearList): Boolean = !list.isSharedRemotely || list.shareRole == ShareRole.OWNER

    /** The reset due on the foreground pass for [list], or null. Its clock starts at the last reset, else creation. */
    public fun dueReset(
        list: ClearList,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): Instant? {
        // Everyday lists only: a stop (filed under its trip, or restored on an older iPhone) never resets
        // (ServicesNotificationService.swift:184, M5 design §3.3).
        if (!isRecurring(list) || !list.isEverydayList || !resetsHere(list)) return null
        return latestResetDate(list, list.lastResetAt ?: list.createdAt, now, zone)
    }

    /** A list just armed starts its reset clock now, so the first reset is the next one, not a retroactive one. */
    public fun startingClock(
        list: ClearList,
        now: Instant = Instant.now(),
    ): ClearList = if (isRecurring(list) && list.lastResetAt == null) list.copy(lastResetAt = now) else list
}

/** What a list's notifications say and when they fire (iOS `NotificationService`). */
public object ListNotifications {
    public fun resetId(listId: UUID): String = "clearlist.reset.${listId.toString().uppercase()}"

    public fun reminderId(listId: UUID): String = "clearlist.reminder.${listId.toString().uppercase()}"

    public const val DUE_PREFIX: String = "clearlist.due."

    public fun dueId(itemId: UUID): String = DUE_PREFIX + itemId.toString().uppercase()

    public data class Notice(
        val title: String,
        val body: String,
        val listId: UUID,
    )

    /** When a notice fires: repeating at a time of day, or once. */
    public sealed interface Trigger {
        public data class Repeating(
            val time: RepeatingTime,
        ) : Trigger

        public data class Once(
            val at: Instant,
        ) : Trigger
    }

    /** The "list has reset" notice, repeating each cycle; null when the list doesn't recur or is archived. */
    public fun reset(list: ClearList): Pair<Notice, Trigger>? {
        // `isEverydayList`, not `isArchived` alone: a stop never notifies (ServicesNotificationService.swift:52).
        if (!list.isEverydayList) return null
        val time = ListSchedule.resetTime(list) ?: return null
        return Notice("${list.emoji} ${list.name}", "Your list has reset — time to get everything ready.", list.id) to
            Trigger.Repeating(time)
    }

    /**
     * The "check you have everything" reminder, only while something is left
     * to tick (a finished list never nags). A repeating reminder can't quote a
     * live count, so only the one-time reminder names how many are left.
     */
    public fun reminder(
        list: ClearList,
        items: List<ListItem>,
        now: Instant = Instant.now(),
    ): Pair<Notice, Trigger>? {
        if (!list.reminderEnabled || !list.isEverydayList) return null // ServicesNotificationService.swift:75
        // Crossed-out items aren't still to tick (ServicesNotificationService.swift:77-79).
        val remaining = items.count { it.isOpen }
        if (items.isEmpty() || remaining == 0) return null
        val trigger =
            ListSchedule.repeatingReminderTime(list)?.let { Trigger.Repeating(it) }
                ?: list.reminderDate?.takeIf { it > now }?.let { Trigger.Once(it) }
                ?: return null
        val body =
            when {
                ListSchedule.isRecurring(list) -> "Check you have everything on your list."
                remaining == 1 -> "1 item still unticked — check you have everything."
                else -> "$remaining items still unticked — check you have everything."
            }
        return Notice("${list.emoji} ${list.name}", body, list.id) to trigger
    }

    /**
     * Which open items remind this device when due: all of a personal list's, and on a shared list the user's own and
     * nobody's. Checked and crossed-out items never remind (ServicesNotificationService.swift:122-129).
     */
    public fun remindsHere(
        item: ListItem,
        list: ClearList,
        myUserId: String?,
    ): Boolean {
        // `isEverydayList` (ServicesNotificationService.swift:126): a stop's plans never remind, even restored on an older iPhone.
        if (item.isChecked || item.isCrossedOut || item.dueDate == null || !list.isEverydayList || list.isTemplate) return false
        if (!list.isSharedRemotely) return true
        return item.assigneeKey == null || (myUserId != null && item.assignedToUserId?.lowercase() == myUserId.lowercase())
    }

    /**
     * A due item's notice: [id] is iOS's request identifier ([dueId]), [at] when it fires. iOS's trigger matches the
     * due date's year, month, day, hour and minute in the device's calendar, so it fires at the start of that minute.
     */
    public data class DueReminder(
        val id: String,
        val notice: Notice,
        val at: Instant,
    )

    /**
     * Due-item notices, nearest first, at most [room] ("⏰ 🎂 Cake" / "Due now for Lily · 🎉 Party"); one whose minute
     * has already begun has no time left to fire at, as iOS's calendar trigger has no next date.
     */
    public fun dueReminders(
        items: List<Pair<ListItem, ClearList>>,
        myUserId: String?,
        room: Int,
        visibleTo: (ClearList) -> Boolean = { true },
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<DueReminder> =
        items
            .distinctBy { it.first.id }
            .filter { (item, list) -> (item.dueDate ?: Instant.MIN) > now && visibleTo(list) && remindsHere(item, list, myUserId) }
            .sortedBy { it.first.dueDate }
            .take(maxOf(0, room))
            .mapNotNull { (item, list) ->
                val at =
                    item.dueDate!!
                        .atZone(zone)
                        .truncatedTo(ChronoUnit.MINUTES)
                        .toInstant()
                if (at <= now) return@mapNotNull null
                val forWhom =
                    if (list.isSharedRemotely) {
                        ""
                    } else {
                        item.assignedTo
                            ?.takeIf { it != "You" }
                            ?.let { " for $it" }
                            .orEmpty()
                    }
                DueReminder(
                    dueId(item.id),
                    Notice("⏰ ${item.emoji} ${item.name}", "Due now$forWhom · ${list.emoji} ${list.name}", list.id),
                    at,
                )
            }
}

/** Where a list's event stands: ahead, just reached (the hour of "It's time!"), or over (iOS `EventPhase`). */
public enum class EventPhase {
    UPCOMING,
    CELEBRATING,
    OVER,
    ;

    public companion object {
        public val celebrationWindow: Duration = Duration.ofHours(1)

        public fun of(
            date: Instant,
            now: Instant = Instant.now(),
        ): EventPhase =
            when {
                now < date -> UPCOMING
                now < date + celebrationWindow -> CELEBRATING
                else -> OVER
            }
    }
}

/** The event card's words (iOS `EventText`, `RSVPStatus`, `ListEventSheet.defaultStart`). */
public object EventText {
    /** "2d 14h 05m" a day or more out, "14:05:32" in the final day ("14h 05m" without seconds), null once passed. */
    public fun liveCountdown(
        date: Instant,
        now: Instant = Instant.now(),
        showsSeconds: Boolean = true,
    ): String? {
        val remaining = Math.floorDiv(Duration.between(now, date).toMillis(), 1_000L)
        if (remaining <= 0) return null
        val days = remaining / 86_400
        val hours = remaining % 86_400 / 3_600
        val minutes = remaining % 3_600 / 60
        val seconds = remaining % 60
        return when {
            days >= 1 -> String.format(Locale.ROOT, "%dd %dh %02dm", days, hours, minutes)
            !showsSeconds -> String.format(Locale.ROOT, "%dh %02dm", hours, minutes)
            else -> String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, seconds)
        }
    }

    /**
     * "Sun 25 Oct at 19:00", "Sun, Oct 25 at 7:00 PM" (iOS `when`: `weekday(.abbreviated).day().month(.abbreviated)
     * .hour().minute()`, as event-card-*.png shows it on iOS 26): the weekday, day and month in [datePattern], the
     * locale's best pattern for them, then "at" and the time on the device's 12/24-hour clock ([DueText.time]), as
     * Apple's English formats join a date and a time. The app's words are English, as the iOS app's are.
     */
    public fun whenText(
        date: Instant,
        locale: Locale = Locale.getDefault(),
        zone: ZoneId = ZoneId.systemDefault(),
        datePattern: String = "EEE d MMM",
        use24Hour: Boolean? = null,
    ): String {
        val day = DateTimeFormatter.ofPattern(datePattern, locale).withZone(zone).format(date)
        return "$day at ${DueText.time(date, zone, locale, use24Hour)}"
    }

    /**
     * The event's dates (iOS `EventText.range`, ViewsListEventSheet.swift:61-73): [whenText] alone without an end;
     * [whenText] + "–23:00" when it ends the same local day; [whenText] + " – Mon 23 Nov" when it ends on a later one.
     * Pass `EventRange.effectiveEnd`. [datePattern] is the locale's best pattern for the weekday, day and month, as for
     * [whenText].
     */
    public fun range(
        start: Instant,
        end: Instant?,
        locale: Locale = Locale.getDefault(),
        zone: ZoneId = ZoneId.systemDefault(),
        datePattern: String = "EEE d MMM",
        use24Hour: Boolean? = null,
    ): String {
        val from = whenText(start, locale, zone, datePattern, use24Hour)
        end ?: return from
        if (start.atZone(zone).toLocalDate() ==
            end.atZone(zone).toLocalDate()
        ) {
            return from + "–" + DueText.time(end, zone, locale, use24Hour)
        }
        return from + " – " + DateTimeFormatter.ofPattern(datePattern, locale).withZone(zone).format(end)
    }

    /** "4 going · 1 maybe", or null before anyone says they're coming. Replies are `list_rsvps` statuses by user. */
    public fun rsvpSummary(replies: Map<String, String>): String? {
        val going = replies.values.count { it == "going" }
        val maybe = replies.values.count { it == "maybe" }
        val parts = listOfNotNull(if (going > 0) "$going going" else null, if (maybe > 0) "$maybe maybe" else null)
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    /** A new event: 7 pm today, or tomorrow once that's passed. */
    public fun defaultStart(
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): Instant = nextAtHour(19, now, zone)

    /** A new due date: 6 pm today, or tomorrow once that's passed (iOS `ItemDetailSheet.defaultDue`). */
    public fun defaultDue(
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): Instant = nextAtHour(18, now, zone)

    private fun nextAtHour(
        hour: Int,
        now: Instant,
        zone: ZoneId,
    ): Instant {
        val today =
            now
                .atZone(zone)
                .toLocalDate()
                .atTime(hour, 0)
                .atZone(zone)
        return if (today.toInstant() > now) today.toInstant() else today.plusDays(1).toInstant()
    }

    /**
     * When the countdown should redraw (iOS `CountdownSchedule`): each whole
     * minute before [date] until the final day, each second within it (each
     * minute in [lowFrequency] mode, as for an always-on display), then at
     * [date] and once more when the celebration ends. Anchored to [date].
     */
    public fun countdownTicks(
        date: Instant,
        from: Instant,
        lowFrequency: Boolean = false,
    ): Sequence<Instant> =
        sequence {
            val end = date + EventPhase.celebrationWindow
            var current: Instant? = from
            while (current != null && current <= end) {
                yield(current)
                val remainingMillis = Duration.between(current, date).toMillis()
                current =
                    if (remainingMillis <= 0) {
                        if (current < end) end else null
                    } else {
                        val step = if (remainingMillis > 86_400_000L || lowFrequency) 60_000L else 1_000L
                        // The boundary just after `current`.
                        val stepsLeft = maxOf(0L, Math.floorDiv(remainingMillis - 1, step))
                        date.minusMillis(step * stepsLeft)
                    }
            }
        }
}

/** A due date in plain words (iOS `DueText`): "Due today, 18:00", "Due Fri, 18:00", "Overdue · Mon, 18:00", "Due 5 Nov". */
public object DueText {
    /**
     * [use24Hour] is the device's 12/24-hour choice (Android `DateFormat.is24HourFormat`), which iOS's `hour().minute()`
     * follows too; null keeps the locale's own clock.
     */
    public fun text(
        due: Instant,
        now: Instant = Instant.now(),
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        use24Hour: Boolean? = null,
    ): String {
        val time = time(due, zone, locale, use24Hour)
        val days =
            java.time.temporal.ChronoUnit.DAYS
                .between(now.atZone(zone).toLocalDate(), due.atZone(zone).toLocalDate())
        val weekday = DateTimeFormatter.ofPattern("EEE", locale).withZone(zone).format(due)
        val day =
            when (days) {
                0L -> "today, $time"
                1L -> "tomorrow, $time"
                in 2L..6L, in -6L..-1L -> "$weekday, $time"
                else -> DateTimeFormatter.ofPattern(dayMonthPattern(locale), locale).withZone(zone).format(due)
            }
        return if (due < now) "Overdue · $day" else "Due $day"
    }

    /**
     * A time of day as the locale writes it short ("18:00", "6:00 PM"), on a 24-hour clock or a 12-hour one when
     * [use24Hour] says which (iOS's formats follow the device's 24-Hour Time switch, Android's `DateFormat` its
     * "Use 24-hour format"); null keeps the locale's.
     */
    public fun time(
        at: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
        use24Hour: Boolean? = null,
    ): String {
        val localized =
            java.time.format.DateTimeFormatterBuilder.getLocalizedDateTimePattern(
                null,
                FormatStyle.SHORT,
                java.time.chrono.IsoChronology.INSTANCE,
                locale,
            )
        val twelveHour = localized.any { it == 'h' || it == 'K' }
        val pattern =
            when {
                use24Hour == true && twelveHour -> "HH:mm"
                use24Hour == false && !twelveHour -> "h:mm a"
                else -> localized
            }
        return DateTimeFormatter.ofPattern(pattern, locale).withZone(zone).format(at)
    }

    /** Day then month ("5 Nov") or month then day ("Nov 5"), as the locale writes dates. */
    private fun dayMonthPattern(locale: Locale): String {
        val medium =
            java.time.format.DateTimeFormatterBuilder.getLocalizedDateTimePattern(
                FormatStyle.MEDIUM,
                null,
                java.time.chrono.IsoChronology.INSTANCE,
                locale,
            )
        return if (medium.indexOf('M') in 0 until medium.indexOf('d').coerceAtLeast(0)) "MMM d" else "d MMM"
    }
}
