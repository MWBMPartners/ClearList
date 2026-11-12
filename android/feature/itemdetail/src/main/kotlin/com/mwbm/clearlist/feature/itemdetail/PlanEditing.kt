package com.mwbm.clearlist.feature.itemdetail

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.featureslogic.MinorUnitsText
import com.mwbm.clearlist.core.featureslogic.PlanSpan
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import java.time.ZoneId
import java.util.UUID

/** The "Length" picker's choices (iOS `PlanLength`, ViewsPlanDetailsSection.swift:60-63). */
internal enum class PlanLength { NONE, END, DURATION }

/**
 * What changing a plan in Item Details does to its stop (iOS `PlanDetailsFields`' setters, ViewsPlanDetailsSection.swift:
 * 119-218): each takes the stop's items as they are and returns them as they should be, the day re-flowed by
 * `TripPlanEdits` (design §7.2) when [shift] says later plans move. Pure, so the view model writes only what differs.
 */
internal class PlanEditing(
    private val items: List<ListItem>,
    private val id: UUID,
    private val zone: ZoneId,
    private val days: List<String>,
    private val shift: Boolean,
    private val today: () -> String,
) {
    private val item: ListItem get() = items.first { it.id == id }

    private fun with(change: (ListItem) -> ListItem): List<ListItem> = items.map { if (it.id == id) change(it) else it }

    /** The plan's `(start, planEnd)` on its day before a change; null for an untimed plan or an idea (iOS `spanBefore`). */
    private fun spanBefore(): PlanSpan? {
        val start = item.startAt?.epochSecond ?: return null
        if (item.dayDate == null) return null
        return PlanSpan(start, item.planEnd?.epochSecond ?: start)
    }

    private fun reflowAfter(
        changed: List<ListItem>,
        before: PlanSpan?,
    ): List<ListItem> {
        val day = changed.first { it.id == id }.dayDate ?: return changed
        return TripPlanEdits.reflow(changed, day, id, before, zone, shift).items
    }

    /** "Day" (iOS `setDay`): the plan moves to that day, or to Ideas with null. */
    fun setDay(day: String?): List<ListItem> = if (day == item.dayDate) items else TripPlanEdits.move(items, id, day, zone, shift)

    /** The day a newly timed plan starts on (iOS `anchorDay`). */
    private val anchorDay: String
        get() = item.dayDate ?: item.startAt?.let { TripTime.localDate(it, zone) } ?: days.firstOrNull() ?: today()

    /** "Time" (iOS `setTimed`): on, 09:00 on its day; off, no start, end or duration. */
    fun setTimed(on: Boolean): List<ListItem> {
        if (on) {
            val start = TripTime.instant(anchorDay, 540, zone) ?: return items
            return reflowAfter(with { it.copy(startAt = start) }, null)
        }
        val untimed = with { it.copy(startAt = null, endAt = null, durationMinutes = null) }
        return item.dayDate?.let { TripPlanEdits.normalize(untimed, it) } ?: untimed
    }

    /** "Starts" (iOS `setStart`): the minute of the day, on the day it has; the end keeps its distance. */
    fun setStart(minute: Int): List<ListItem> {
        val before = spanBefore()
        val old = item.startAt ?: return items
        val start = TripTime.instant(TripTime.localDate(old, zone), minute, zone) ?: return items
        val changed =
            with {
                it.copy(
                    startAt = start,
                    endAt =
                        it.endAt?.let { end ->
                            start.plusSeconds(maxOf(0L, end.epochSecond - old.epochSecond))
                        },
                )
            }
        return reflowAfter(changed, before)
    }

    /** "Length" (iOS `setLength`). */
    fun setLength(length: PlanLength): List<ListItem> {
        val before = spanBefore()
        val start = item.startAt ?: return items
        val minutes = item.endAt?.let { maxOf(15, ((it.epochSecond - start.epochSecond) / 60).toInt()) } ?: item.durationMinutes ?: 60
        val changed =
            when (length) {
                PlanLength.NONE -> with { it.copy(endAt = null, durationMinutes = null) }
                PlanLength.END -> with { it.copy(endAt = start.plusSeconds(minutes * 60L), durationMinutes = null) }
                PlanLength.DURATION -> with { it.copy(durationMinutes = minOf(1440, minutes), endAt = null) }
            }
        return reflowAfter(changed, before)
    }

    /** "Ends" (iOS `setEnd`): not before the start, on the start's day. */
    fun setEnd(minute: Int): List<ListItem> {
        val before = spanBefore()
        val start = item.startAt ?: return items
        val day = TripTime.localDate(start, zone)
        val end = TripTime.instant(day, maxOf(minute, TripTime.minuteOfDay(start, zone)), zone)
        return reflowAfter(with { it.copy(endAt = end) }, before)
    }

    /** "Duration" (iOS `setDuration`). */
    fun setDuration(minutes: Int): List<ListItem> {
        val before = spanBefore()
        return reflowAfter(with { it.copy(durationMinutes = minutes) }, before)
    }

    companion object {
        /** The text of a "📍 query" note, the add bar's place waiting to be found (iOS `notesQuery`, :249-253). */
        fun notesQuery(notes: String?): String? {
            if (notes == null || !notes.startsWith("📍 ")) return null
            return notes.removePrefix("📍 ").takeWhile { it != '\n' }
        }

        /** A picked place (iOS: `item.place = picked`, and a "📍" note is cleared); null removes it. */
        fun placed(
            item: ListItem,
            place: Place?,
        ): ListItem =
            item.copy(
                place = with(ServerBounds) { place(place) },
                notes = if (place != null) TripPlanEdits.removingPlaceLine(item.notes) else item.notes,
            )

        /** The booking reference as typed, cut to the server's bound; empty is none (iOS `setBooking`). */
        fun booked(
            item: ListItem,
            text: String,
        ): ListItem = item.copy(bookingRef = text.take(ServerBounds.BOOKING_REF_LENGTH).ifEmpty { null })

        /**
         * The cost field and currency (iOS `commitCost`): empty clears both; an amount that parses whole in the currency's
         * minor units and is within the server's bounds sets them; anything else changes nothing.
         */
        fun costed(
            item: ListItem,
            text: String,
            currency: String,
            locale: java.util.Locale,
        ): ListItem {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return item.copy(costMinor = null, currency = null)
            val minor = MinorUnitsText.parseExact(trimmed, currency, locale) ?: return item
            val cost = ServerBounds.cost(minor, currency) ?: return item
            return item.copy(costMinor = cost.first, currency = cost.second)
        }

        /**
         * The plan fields [edited] changed from [before], copied onto [stored] (so a write never puts back a field another
         * write, made before this one landed, has just changed).
         */
        fun applying(
            stored: ListItem,
            before: ListItem,
            edited: ListItem,
        ): ListItem {
            var out = stored
            if (edited.sortOrder != before.sortOrder) out = out.copy(sortOrder = edited.sortOrder)
            if (edited.startAt != before.startAt) out = out.copy(startAt = edited.startAt)
            if (edited.endAt != before.endAt) out = out.copy(endAt = edited.endAt)
            if (edited.durationMinutes != before.durationMinutes) out = out.copy(durationMinutes = edited.durationMinutes)
            if (edited.dayDate != before.dayDate) out = out.copy(dayDate = edited.dayDate)
            if (edited.place != before.place) out = out.copy(place = edited.place)
            if (edited.notes != before.notes) out = out.copy(notes = edited.notes)
            if (edited.bookingRef != before.bookingRef) out = out.copy(bookingRef = edited.bookingRef)
            if (edited.costMinor != before.costMinor) out = out.copy(costMinor = edited.costMinor)
            if (edited.currency != before.currency) out = out.copy(currency = edited.currency)
            return out
        }
    }
}
