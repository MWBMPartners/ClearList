package com.mwbm.clearlist.feature.trip

import android.content.res.Resources
import com.mwbm.clearlist.core.featureslogic.BookingChoice
import com.mwbm.clearlist.core.featureslogic.BookingDraft
import com.mwbm.clearlist.core.featureslogic.BookingTarget
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.featureslogic.TripTime
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/**
 * The words of one plan row in Review Booking (iOS `BookingRowText`, ServicesBookingImportService.swift:749-843), pure so they
 * are tested: the target line, the date-and-time line, and the label TalkBack reads. The plan's own words (its name, the
 * place the booking named) are the booking's and are shown as they came, as plain text.
 */
internal object BookingRowText {
    /** The days of the trip as the review shows it: every choice's range, sorted (for "Day n"). */
    fun tripDays(choices: List<BookingChoice>): List<String> {
        val days = sortedSetOf<String>()
        for (choice in choices) {
            val first = choice.firstDay ?: continue
            val last = choice.lastDay ?: first
            var day = TripTime.parseDay(first) ?: continue
            var count = 0
            while (day.toString() <= last && count < TripTime.DAY_LIMIT) {
                days += day.toString()
                day = day.plusDays(1)
                count++
            }
        }
        return days.toList()
    }

    /** "London · Day 2", "London · Ideas" or "Spring tour · not in a stop". */
    fun targetLine(
        resources: Resources,
        draft: BookingDraft,
        choices: List<BookingChoice>,
        tripName: String,
    ): String {
        if (draft.target == BookingTarget.NotInStop) {
            val name = choices.firstOrNull { it.target == BookingTarget.NotInStop }?.name ?: tripName
            return resources.getString(R.string.booking_target_trip, name)
        }
        val name = choices.firstOrNull { it.target == draft.target }?.name ?: tripName
        val number = draft.dayDate?.let { TripTime.dayNumber(it, tripDays(choices)) }
        return if (number == null) {
            resources.getString(R.string.booking_target_ideas, name)
        } else {
            resources.getString(R.string.booking_target_day, name, number)
        }
    }

    /** Line 2: the date, the time in the target's zone, the place, and the endpoint's own clock when it differs. */
    fun detailLine(
        resources: Resources,
        draft: BookingDraft,
        locale: Locale,
    ): String {
        val parts = ArrayList<String>()
        val day = draft.dayDate
        if (day == null) {
            parts += resources.getString(R.string.booking_no_date)
            placeName(draft)?.let { parts += it }
            return parts.joinToString(SEPARATOR)
        }
        parts += TripText.headerDate(day, locale)
        val zone = zoneOf(draft)
        draft.start?.let { start ->
            val end = draft.end?.let(Instant::ofEpochSecond)
            TripText.planTime(Instant.ofEpochSecond(start), end, null, zone, locale)?.let { parts += it }
        }
        placeName(draft)?.let { parts += it }
        localTime(draft, zone, locale)?.let { parts += resources.getString(R.string.booking_local_time, it) }
        return parts.joinToString(SEPARATOR)
    }

    fun placeName(draft: BookingDraft): String? = (draft.place?.name ?: draft.placeLabel)?.takeIf { it.isNotEmpty() }

    /** The clock time as printed, when it isn't the target zone's time of the start (the endpoint is in another zone). */
    fun localTime(
        draft: BookingDraft,
        zone: ZoneId,
        locale: Locale,
    ): String? {
        val start = draft.start ?: return null
        val minute = draft.minute ?: return null
        val date = draft.date ?: return null
        if (!draft.zoneKnown || TripTime.minuteOfDay(Instant.ofEpochSecond(start), zone) == minute) return null
        val printed = TripTime.instant(date, minute, ZoneOffset.UTC) ?: return null
        return TripText.time(printed, ZoneOffset.UTC, locale)
    }

    /** The row read aloud: "name, Sunday 2 June, 10:30 to 12:00, place, goes to London · Day 2". */
    fun label(
        resources: Resources,
        draft: BookingDraft,
        targetLine: String,
        locale: Locale,
    ): String {
        val parts = arrayListOf(draft.name)
        draft.dayDate?.let { parts += TripText.longDate(it, locale) }
        val start = draft.start
        if (start != null && draft.dayDate != null) {
            val zone = zoneOf(draft)
            val from = TripText.time(Instant.ofEpochSecond(start), zone, locale)
            val end = draft.end
            parts +=
                if (end != null) {
                    resources.getString(R.string.booking_time_range, from, TripText.time(Instant.ofEpochSecond(end), zone, locale))
                } else {
                    from
                }
        }
        placeName(draft)?.takeIf { it != draft.name }?.let { parts += it }
        parts += resources.getString(R.string.booking_goes_to, targetLine)
        return parts.joinToString(", ")
    }

    /**
     * What TalkBack reads for the row: [label], then the row's badges, which are only drawn (the row replaces its children's
     * semantics): ", already in the trip" and ", check the time: the time zone was guessed" (iOS `BookingRowText.spokenLabel`,
     * ServicesBookingImportService.swift:835-845). F8 §2: ", near Cape Town: check the stop" for a hotel near another stop than
     * its dates ([nearStop], from [com.mwbm.clearlist.core.featureslogic.BookingReview.nearStop]), one string around the label
     * so a translation can order it.
     */
    fun spokenLabel(
        resources: Resources,
        draft: BookingDraft,
        targetLine: String,
        locale: Locale,
        nearStop: String? = null,
    ): String {
        var text = label(resources, draft, targetLine, locale)
        if (draft.flags.duplicate) text += resources.getString(R.string.booking_duplicate_label)
        if (draft.flags.zoneGuessed) text += resources.getString(R.string.booking_zone_guessed_label)
        if (nearStop != null) text = resources.getString(R.string.booking_near_stop_label, text, nearStop)
        return text
    }

    private fun zoneOf(draft: BookingDraft): ZoneId = runCatching { ZoneId.of(draft.zoneId) }.getOrDefault(ZoneId.systemDefault())

    private const val SEPARATOR = " · "
}
