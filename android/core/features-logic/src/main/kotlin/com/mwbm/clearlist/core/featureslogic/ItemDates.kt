package com.mwbm.clearlist.core.featureslogic

import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.ZoneId

// What an item's dates mean now (ClearList V2 A12): whether it has passed or expired, and exactly which reminders should
// exist. iOS UtilitiesItemDates.swift, with the same answers on ios/ClearlistTests/ItemDatesVectors.json. Both are worked
// out each time and never stored, so every device agrees and nothing needs undoing. Pure.
//
// How to call it:
//   ItemDates.state(facts, now, zone)     passed or expired, with the date it rests on. Passed never means attended or done
//   ItemDates.reminders(item, …)          the whole set for one item. Make the phone match it: add what is missing, replace
//                                         one whose time differs, remove any other of this item's (`ItemDates.prefix(item)`)
// Call it again after an edit, a sync, a restart, a changed clock or zone, or a change of settings: the ids are the same, so
// there is never a second copy. Remember the ids already delivered and don't add one again: after a zone change its time can
// come round twice. `since` is when the reminders were accepted or the item's dates last changed, the later of the two.
// Settings belong to one person and never go on a shared list.

/** A list's reminders, off until the person accepts them. */
@Serializable
public data class ReminderSettings(
    val on: Boolean = false,
    /** [ItemFacts.DateRole] words. Only the first eight can remind. */
    val roles: List<String> = ItemDates.ROLES.map { it.raw },
    /** 0 to 365; at most five are used. */
    val daysBefore: List<Int> = listOf(1),
    /** "HH:MM" where the person is; anything else is 09:00. */
    val time: String = "09:00",
    /** 0 to 2 more, each when half the time from the one before is left. */
    val followUps: Int = 0,
    /** "HH:MM". A reminder due in the quiet hours comes when they end, or just before them if that would be too late. */
    val quietFrom: String? = null,
    val quietTo: String? = null,
)

/** One item's own choices. What is absent is as the list says. */
@Serializable
public data class ReminderOverride(
    val on: Boolean? = null,
    val roles: List<String>? = null,
    val daysBefore: List<Int>? = null,
    val time: String? = null,
    val followUps: Int? = null,
)

@Serializable
public data class ItemReminder(
    /** The same for the same date and the same number of days before, whenever it is worked out. */
    val id: String,
    /** Seconds since 1970. */
    val at: Long,
    /** Which of the item's dates it is for, and which day: a repeat has many. */
    val dateID: String,
    val role: String,
    val day: String,
    /** before, followUp, or soon: the chosen time had gone but the date hasn't. */
    val kind: String,
    /** How many days before [day] it comes; absent for `soon`. */
    val days: Int? = null,
)

@Serializable
public data class DateState(
    /** open, passed or expired. */
    val state: String,
    /** The last of its dates, for passed and expired. */
    val dateID: String? = null,
)

public object ItemDates {
    /** The roles that can cause a reminder. */
    public val ROLES: List<ItemFacts.DateRole> = ItemFacts.DateRole.entries.take(8)

    /** The last moment counts for these, the first for the others. */
    private val DEADLINES =
        setOf(ItemFacts.DateRole.ENDS, ItemFacts.DateRole.BOOK_BY, ItemFacts.DateRole.CANCEL_BY, ItemFacts.DateRole.EXPIRES)
    public const val MAX_DAYS_BEFORE: Int = 5

    /** An expiry whose first reminder is further off than this has none unless the person asks for it on the item itself. */
    private const val FAR_EXPIRY = 366 * 86_400L

    /** How many turns of a repeating date, the one under way among them, have reminders at once. */
    private const val TURNS = 3

    /** "Still time" isn't worth saying with less than this left. */
    private const val LEAST_SOON = 3600L
    private const val DAY = 86_400L

    public fun prefix(item: String): String = "$item."

    // Passed

    /**
     * Passed once every start, end, deadline and delivery that is printed, checked or the person's own is over. A renewal or a
     * service that is late isn't over. A repeating date never is, and one with no year can't be said to be.
     */
    public fun state(
        facts: ItemFacts,
        now: Long,
        zone: ZoneId,
    ): DateState {
        val dates = relevant(facts).filter { it.role != ItemFacts.DateRole.RENEWS && it.role != ItemFacts.DateRole.SERVICE_DUE }
        var last: Pair<Long, ItemFacts.DateFact>? = null
        for (date in dates) {
            val until = if (date.date.repeats == null) until(date, dates, zone) else null
            if (until == null || until > now) return DateState("open")
            val best = last
            if (best == null || until > best.first || (until == best.first && date.role == ItemFacts.DateRole.EXPIRES)) last = until to date
        }
        val date = last?.second ?: return DateState("open")
        return DateState(if (date.role == ItemFacts.DateRole.EXPIRES) "expired" else "passed", date.id)
    }

    /**
     * When the date a reminder is for is over ([day] is the reminder's own). Null once it is, and for what is done or
     * cancelled: nothing may be said of it any more.
     */
    public fun end(
        dateID: String,
        day: String,
        facts: ItemFacts,
        now: Long,
        zone: ZoneId,
    ): Long? {
        val status = facts.status?.takeIf { it.basis?.isFirm == true }?.value
        if (status == ItemFacts.Status.DONE || status == ItemFacts.Status.CANCELLED) return null
        val all = relevant(facts)
        val date = all.firstOrNull { it.id == dateID } ?: return null
        val rule = Rule(ReminderSettings(), null, zone)
        return occurrences(date, now, zone).firstNotNullOfOrNull { (turn, _) ->
            until(turn, all, zone)?.takeIf { it > now && rule.slots(turn, it)?.day == day }
        }
    }

    /** The dates that can be acted on. A run of days gives way to the one evening in it that the item has too. */
    private fun relevant(facts: ItemFacts): List<ItemFacts.DateFact> {
        val firm = facts.dates.filter { it.role in ROLES && it.basis?.isFirm == true }
        return firm.filter { run -> run.date.end == null || firm.none { it.role == run.role && it.isInside(run) } }
    }

    /** When a date is over. A day lasts until the end of it where it is, or where the person is when the zone isn't known. */
    private fun until(
        date: ItemFacts.DateFact,
        among: List<ItemFacts.DateFact>,
        zone: ZoneId,
    ): Long? {
        val last = date.date.last ?: return null
        val day = ItemFacts.When.day(last, last = true) ?: return null
        val own = own(date, zone)
        if (last.minute != null) {
            // How long something lasts isn't known from its start alone.
            val known =
                date.role != ItemFacts.DateRole.STARTS ||
                    date.date.end != null ||
                    among.any { it.role == ItemFacts.DateRole.ENDS && (it.date.days?.last ?: Int.MIN_VALUE) >= day }
            if (known) return instant(day, last.minute, own)
        }
        return instant(day + 1, 0, own)
    }

    private fun own(
        date: ItemFacts.DateFact,
        zone: ZoneId,
    ): ZoneId = date.date.zone?.let(BookingShape::zone) ?: zone

    internal fun instant(
        day: Int,
        minute: Int,
        zone: ZoneId,
    ): Long = BookingShape.instant(day * DAY + minute * 60L, zone)

    private fun local(
        at: Long,
        zone: ZoneId,
    ): Long = at + zone.rules.getOffset(Instant.ofEpochSecond(at)).totalSeconds

    /** The local day of an instant. */
    internal fun localDay(
        at: Long,
        zone: ZoneId,
    ): Int = Math.floorDiv(local(at, zone), DAY).toInt()

    // Reminders

    /**
     * Every reminder that should exist from [now] on, soonest first. Nothing for a [closed] item (ticked or crossed out), nor
     * for one that is done or cancelled. Starts, ends, deadlines and dates to be somewhere are for doing something about. An
     * expiry may only be printed there, so the list's settings alone don't make one of an expiry that says no more than its
     * year, or whose reminder is over a year off ([FAR_EXPIRY]): it gets one when it is nearer. Whether to offer reminders for
     * an item is the same question: offer them when this has any with the settings on.
     */
    public fun reminders(
        item: String,
        facts: ItemFacts,
        settings: ReminderSettings,
        since: Long,
        now: Long,
        zone: ZoneId,
        override: ReminderOverride? = null,
        closed: Boolean = false,
    ): List<ItemReminder> {
        if (!(override?.on ?: settings.on) || closed) return emptyList()
        val status = facts.status?.takeIf { it.basis?.isFirm == true }?.value
        if (status == ItemFacts.Status.DONE || status == ItemFacts.Status.CANCELLED) return emptyList()
        val rule = Rule(settings, override, zone)
        val wanted = override?.roles ?: settings.roles
        val began = minOf(since, now)
        val isAsked = override?.on == true || override?.roles != null
        // A date the reader wasn't sure can be acted on waits for the person: theirs to say it is right, or to ask for reminders.
        val all = relevant(facts).filter { isAsked || !it.isAsk }
        val found = mutableListOf<Pair<ItemReminder, Long>>()
        var soon: Pair<ItemReminder, Long>? = null
        for (date in all) {
            val role = date.role ?: continue
            // What is booked needs no more reminding to book it.
            if (role.raw !in wanted || (role == ItemFacts.DateRole.BOOK_BY && status == ItemFacts.Status.CONFIRMED)) continue
            for ((turn, isFirst) in occurrences(date, now, zone)) {
                val until = until(turn, all, zone) ?: continue
                val slots = rule.slots(turn, until) ?: continue
                val isFar = turn.date.last?.month == null || (slots.times.minOfOrNull { it.at } ?: now) - now > FAR_EXPIRY
                if (role == ItemFacts.DateRole.EXPIRES && !isAsked && isFar) continue

                fun reminder(
                    kind: String,
                    days: Int?,
                    at: Long,
                ) = ItemReminder(
                    "${prefix(item)}${date.id}.${slots.day.replace("-", "")}.${days ?: "soon"}",
                    at,
                    date.id,
                    role.raw,
                    slots.day,
                    kind,
                    days,
                )
                slots.times.filter { it.at > now }.forEach { found.add(reminder(it.kind, it.days, it.at) to until) }
                // All of them had gone when this began, and it isn't over: one more, for the date that ends first.
                if (isFirst && slots.times.none { it.at > began } && until < (soon?.second ?: Long.MAX_VALUE)) {
                    rule.soon(began, until)?.let { soon = reminder("soon", null, it) to until }
                }
            }
        }
        soon?.takeIf { it.first.at > now }?.let(found::add)
        // One item never speaks twice at once: the date that ends first is the one to say.
        return found
            .sortedWith(
                compareBy<Pair<ItemReminder, Long>>({ it.first.at }, { it.second }).thenBy(codePointOrder) { it.first.id },
            ).map { it.first }
            .distinctBy { it.at }
    }

    private class Slot(
        val days: Int,
        val at: Long,
        val kind: String,
    )

    private class Slots(
        /** The date's own day, "YYYY-MM-DD". */
        val day: String,
        val times: List<Slot>,
    )

    /** The settings in force, as numbers. */
    private class Rule(
        settings: ReminderSettings,
        override: ReminderOverride?,
        private val zone: ZoneId,
    ) {
        private val days =
            (override?.daysBefore ?: settings.daysBefore)
                .filter { it in 0..365 }
                .distinct()
                .sortedDescending()
                .take(MAX_DAYS_BEFORE)
        private val minute = CivilDate.minutes(override?.time ?: settings.time) ?: 540
        private val followUps = (override?.followUps ?: settings.followUps).coerceIn(0, 2)
        private val quiet =
            settings.quietFrom?.let(CivilDate::minutes)?.let { from ->
                settings.quietTo?.let(CivilDate::minutes)?.let { to -> (from to to).takeIf { from != to } }
            }

        /** Its times, all before the date itself. Null with none asked for, or a date too vague to count days back from. */
        fun slots(
            date: ItemFacts.DateFact,
            until: Long,
        ): Slots? {
            val deadline = date.role in DEADLINES
            val moment = (if (deadline) date.date.last else date.date.first) ?: return null
            val day = ItemFacts.When.day(moment, last = deadline) ?: return null
            if (days.isEmpty() || (moment.day == null && date.role != ItemFacts.DateRole.EXPIRES)) return null
            var before = until
            var counted = day
            if (moment.minute != null) {
                before = instant(day, moment.minute, own(date, zone))
                // The day it is where the person is.
                if (date.date.zone != null) counted = localDay(before, zone)
            } else if (!deadline) {
                before = instant(day + 1, 0, own(date, zone))
            }
            // Not so early that it is about the time before.
            val longest = date.date.repeats?.let { it.every * LEAST_DAYS.getValue(it.unit) - 1 } ?: Int.MAX_VALUE
            val days = days.map { minOf(it, longest) }.distinct()
            val times = mutableListOf<Slot>()

            fun add(
                asked: Int,
                kind: String,
            ) {
                // Its day's own time may be too late: then the day before.
                for (days in asked..asked + 1) {
                    val at = at(counted - days, before) ?: continue
                    if (times.none { it.days == days || it.at == at }) times.add(Slot(days, at, kind))
                    return
                }
            }
            days.forEach { add(it, "before") }
            var left = days.last()
            repeat(followUps) {
                if (left > 0) {
                    left /= 2
                    add(left, "followUp")
                }
            }
            return Slots(CivilDate.text(day), times)
        }

        /** The chosen time on a day, moved out of the quiet hours; null when that isn't before [limit]. */
        private fun at(
            day: Int,
            limit: Long,
        ): Long? {
            if (quiet == null || !isQuiet(minute)) return instant(day, minute, zone).takeIf { it < limit }
            val (from, to) = quiet
            val after = instant(if (to > minute) day else day + 1, to, zone)
            if (after < limit) return after
            return (instant(if (from <= minute) day else day - 1, from, zone) - 60).takeIf { it < limit }
        }

        private fun isQuiet(minute: Int): Boolean {
            val (from, to) = quiet ?: return false
            return if (from < to) minute in from until to else minute >= from || minute < to
        }

        /** The next chosen time after [since]; failing that, half way to the end if that is worth it and not in the quiet hours. */
        fun soon(
            since: Long,
            until: Long,
        ): Long? {
            if (until <= since) return null
            val today = localDay(since, zone)
            (today - 1..today + 1).firstNotNullOfOrNull { day -> at(day, until)?.takeIf { it > since } }?.let { return it }
            if (until - since < LEAST_SOON) return null
            val half = Math.floorDiv(since + (until - since) / 2, 60L) * 60
            return half.takeIf { !isQuiet((Math.floorMod(local(it, zone), DAY) / 60).toInt()) }
        }
    }

    // Repeats

    private val LEAST_DAYS = mapOf("day" to 1, "week" to 7, "month" to 28, "year" to 365)
    private val MOST_DAYS = mapOf("day" to 1, "week" to 7, "month" to 31, "year" to 366)

    /**
     * The date itself, or a repeating one's next turns that aren't over. A date with no year has turns only when it repeats
     * every year, and then the year is no guess.
     */
    private fun occurrences(
        date: ItemFacts.DateFact,
        now: Long,
        zone: ZoneId,
    ): List<Pair<ItemFacts.DateFact, Boolean>> {
        val first = date.date.first ?: return emptyList()
        val repeats = date.date.repeats ?: return if (first.year == null) emptyList() else listOf(date to true)
        val today = localDay(now, zone)
        val whole = (if (first.year == null) withYear(date.date, today) else date.date) ?: return emptyList()
        val start = whole.first?.takeIf { it.day != null }?.let { ItemFacts.When.day(it, last = false) } ?: return emptyList()
        // Close to today without counting through every turn, then on to the first that isn't over.
        val length = repeats.every * MOST_DAYS.getValue(repeats.unit)
        val span = (whole.days?.let { it.last - it.first + 1 } ?: 1) + 2
        val from = maxOf(0, (today - start - span) / length)
        val out = mutableListOf<Pair<ItemFacts.DateFact, Boolean>>()
        for (turn in from until from + 200) {
            if (out.size == TURNS) break
            val begins = shifted(whole.start, repeats, turn) ?: break
            val ends = whole.end?.let { shifted(it, repeats, turn) ?: return out }
            val next = date.copy(date = whole.copy(start = begins, end = ends))
            val until = until(next, emptyList(), zone)
            if (until != null && until > now) out.add(next to (turn == 0 && first.year != null))
        }
        return out
    }

    private fun withYear(
        date: ItemFacts.When,
        today: Int,
    ): ItemFacts.When? {
        val first = date.first ?: return null
        val last = date.last ?: return null
        if (date.repeats?.unit != "year" || date.repeats.every != 1) return null
        // From a leap year, so 29 February is found again.
        val year = (CivilDate.text(today).take(4).toInt() - 1) / 4 * 4
        val wraps = last.month!! < first.month!! || (last.month == first.month && last.day!! < first.day!!)
        var end: String? = null
        if (date.end != null || date.endTime != null) {
            val day = text(if (wraps) year + 1 else year, last.month, last.day!!, "")
            // "22:00 to 02:00" ends the next morning.
            val isLate = date.end == null && date.endTime!! <= date.time!!
            end = (if (isLate) CivilDate.text(CivilDate.day(day)!! + 1) else day) + (date.endTime?.let { "T$it" } ?: "")
        }
        val start = text(year, first.month, first.day!!, date.time?.let { "T$it" } ?: "")
        return date.copy(start = start, end = end, time = null, endTime = null)
    }

    /** A written date moved on by [turn] repeats. The 31st of a month stays the last day of a shorter one. */
    private fun shifted(
        text: String,
        repeats: ItemFacts.Repeats,
        turn: Int,
    ): String? {
        val m = ItemFacts.When.moment(text) ?: return null
        val day = m.day ?: return null
        val step = repeats.every * turn
        if (repeats.unit == "day" || repeats.unit == "week") {
            val from = ItemFacts.When.day(m, last = false) ?: return null
            val to = CivilDate.text(from + step * if (repeats.unit == "week") 7 else 1)
            return if (CivilDate.day(to) == null) null else to + text.drop(10)
        }
        val months = m.year!! * 12 + m.month!! - 1 + step * if (repeats.unit == "year") 12 else 1
        return if (months / 12 > 2100) null else text(months / 12, months % 12 + 1, day, text.drop(10))
    }

    private fun text(
        year: Int,
        month: Int,
        day: Int,
        time: String,
    ): String {
        fun digits(
            n: Int,
            count: Int,
        ) = n.toString().padStart(count, '0')
        return "${digits(year, 4)}-${digits(month, 2)}-${digits(minOf(day, CivilDate.length(month, year)), 2)}$time"
    }
}
