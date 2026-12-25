package com.mwbm.clearlist.feature.inbox

import android.content.Context
import androidx.annotation.StringRes
import com.mwbm.clearlist.core.data.inbox.InboxChoiceProblem
import com.mwbm.clearlist.core.data.inbox.InboxDecisionOutcome
import com.mwbm.clearlist.core.data.inbox.InboxDetails
import com.mwbm.clearlist.core.data.inbox.InboxProviders
import com.mwbm.clearlist.core.data.inbox.InboxReason
import com.mwbm.clearlist.core.featureslogic.CancelBy
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationLearning
import com.mwbm.clearlist.core.featureslogic.DestinationSuggestion
import com.mwbm.clearlist.core.featureslogic.FilingPatterns
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

// Which words say where an item goes and why (iOS `InboxDestinationText`, UtilitiesInboxDestination.swift). The words are
// strings_destination.xml.

/** The words for an item's [type] alone ("Travel booking"), as Settings names the types too. */
@StringRes
public fun inboxTypeLabel(type: String): Int =
    when (type) {
        "travel" -> R.string.inbox_type_travel
        "event" -> R.string.inbox_type_event
        "appointment" -> R.string.inbox_type_appointment
        "shopping" -> R.string.inbox_type_shopping
        "receipt" -> R.string.inbox_type_receipt
        "recipe" -> R.string.inbox_type_recipe
        "link" -> R.string.inbox_type_link
        "document" -> R.string.inbox_type_document
        else -> R.string.inbox_type_not_sure
    }

internal object InboxDestinationText {
    @StringRes
    fun typeLabel(
        type: String,
        subtype: String?,
    ): Int =
        when (subtype) {
            "flight" -> R.string.inbox_type_flight
            "train" -> R.string.inbox_type_train
            "coach" -> R.string.inbox_type_coach
            "ferry" -> R.string.inbox_type_ferry
            "hotel" -> R.string.inbox_type_hotel
            "carHire" -> R.string.inbox_type_car_hire
            "concert" -> R.string.inbox_type_concert
            "theatre" -> R.string.inbox_type_theatre
            "sport" -> R.string.inbox_type_sport
            "cinema" -> R.string.inbox_type_cinema
            "restaurant" -> R.string.inbox_type_restaurant
            "appointment" -> R.string.inbox_type_appointment
            "delivery" -> R.string.inbox_type_delivery
            "invoice" -> R.string.inbox_type_invoice
            "place" -> R.string.inbox_type_place
            else -> inboxTypeLabel(type)
        }

    /** Who it is from. A "From:" line is only a claim and says so. */
    fun providerLine(
        context: Context,
        details: InboxDetails,
    ): String? {
        val code = details.provider?.takeIf { it.isNotEmpty() } ?: return null
        val format = if (details.providerClaimed) R.string.inbox_provider_claimed else R.string.inbox_provider_shared
        return context.getString(format, InboxProviders.name(code))
    }

    fun cancelByLine(
        context: Context,
        details: InboxDetails,
    ): String? {
        val cancel = CancelBy.parse(details.cancelBy) ?: return null
        val day = runCatching { LocalDate.parse(cancel.date) }.getOrNull()?.format(DAY) ?: return null
        val time = cancel.time
        val moment = if (time == null) day else context.getString(R.string.inbox_cancel_by_at, day, time)
        return if (details.cancelByZoneAssumed) {
            context.getString(R.string.inbox_cancel_by_assumed, moment)
        } else {
            context.getString(R.string.inbox_cancel_by_zone, moment, cancel.zone)
        }
    }

    /** Why a saved choice was handed back. */
    @StringRes
    fun askedAgain(reason: String): Int =
        when (reason) {
            "gone" -> R.string.inbox_again_gone
            "archived" -> R.string.inbox_again_archived
            "view_only" -> R.string.inbox_again_view_only
            "wrong_kind" -> R.string.inbox_again_wrong_kind
            "cancelled" -> R.string.inbox_again_cancelled
            else -> R.string.inbox_again_failed
        }

    /** Where something goes, in one line. [name] is the list, group, project or trip's. */
    fun title(
        context: Context,
        destination: Destination,
        name: String?,
        newTripName: String? = null,
    ): String {
        val calendar = if (destination.calendar) context.getString(R.string.inbox_dest_calendar) else null
        val place =
            when (destination.kind) {
                null -> null
                "newTrip" ->
                    newTripName?.let { context.getString(R.string.inbox_dest_new_trip_named, it) }
                        ?: context.getString(R.string.inbox_dest_new_trip)
                else -> name ?: context.getString(R.string.inbox_dest_place_missing)
            }
        return if (calendar != null && place != null) {
            context.getString(R.string.inbox_dest_and, calendar, place)
        } else {
            calendar ?: place.orEmpty()
        }
    }

    fun reason(
        context: Context,
        reason: InboxReason,
    ): String =
        when (reason) {
            is InboxReason.Rule -> reason.note
            is InboxReason.Suggestion -> suggestionReason(context, reason.suggestion, reason.shapeReason)
        }

    private fun suggestionReason(
        context: Context,
        suggestion: DestinationSuggestion,
        shape: String?,
    ): String {
        if (suggestion.reason == "learned") {
            val count = (suggestion.count ?: DestinationLearning.THRESHOLD).toString()
            val format = if (suggestion.by == "sender") R.string.inbox_reason_learned_sender else R.string.inbox_reason_learned_type
            return context.getString(format, count)
        }
        if (suggestion.reason == "pattern") {
            val count = (suggestion.count ?: FilingPatterns.HINT).toString()
            return context.getString(R.string.inbox_reason_pattern, count, suggestion.words.orEmpty().joinToString(", "))
        }
        return context.getString(
            when (suggestion.reason) {
                "datesInTrip" ->
                    if (shape == "daysAndPlace") R.string.inbox_reason_dates_place else R.string.inbox_reason_dates
                "newTrip" -> if (shape == "multiDay") R.string.inbox_reason_multi_day else R.string.inbox_reason_no_trip
                "dated" -> if (shape == "shortItem") R.string.inbox_reason_short else R.string.inbox_reason_dated
                "nameMatch" ->
                    when (suggestion.field) {
                        "sender" -> R.string.inbox_reason_name_sender
                        "place" -> R.string.inbox_reason_name_place
                        else -> R.string.inbox_reason_name_title
                    }
                "groupMatch" -> R.string.inbox_reason_group
                "typeMatch" -> R.string.inbox_reason_type
                "tripNearby" -> R.string.inbox_reason_nearby
                "recent" -> R.string.inbox_reason_recent
                "earlierBooking" -> R.string.inbox_reason_earlier
                else -> R.string.inbox_reason_other
            },
        )
    }

    /** What is known of the calendar. Android only ever learns that it was opened; "saved" comes from another phone. */
    @StringRes
    fun calendarStatus(outcome: String?): Int =
        when (outcome) {
            "saved" -> R.string.inbox_calendar_saved
            "opened" -> R.string.inbox_calendar_opened
            else -> R.string.inbox_calendar_not_yet
        }

    /** The note under a row when a choice didn't go through. */
    fun problem(
        context: Context,
        problem: InboxChoiceProblem,
    ): String =
        when (problem) {
            is InboxChoiceProblem.AskedAgain -> context.getString(askedAgain(problem.reason))
            InboxChoiceProblem.Unavailable -> context.getString(R.string.inbox_choosing_unavailable)
            InboxChoiceProblem.Busy -> InboxSheetModel.message(InboxDecisionOutcome.Busy).orEmpty()
            InboxChoiceProblem.Stale -> InboxSheetModel.message(InboxDecisionOutcome.Stale).orEmpty()
            InboxChoiceProblem.StaleDetails -> context.getString(R.string.item_action_stale)
            is InboxChoiceProblem.Failed -> InboxSheetModel.message(InboxDecisionOutcome.Failed(problem.error)).orEmpty()
        }

    /** "2027-05-03" as "3 May 2027"; null for a text that isn't a day. */
    fun day(value: String): String? = runCatching { LocalDate.parse(value) }.getOrNull()?.format(DAY)

    private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK)

    /**
     * A plan's date, and time when it has one, as a person reads it (V2, where the destination is chosen), in the patterns the
     * phone's locale and 12 or 24-hour setting give. The date and time are the ones printed, never moved into the phone's
     * zone. A text that isn't one is shown as it is.
     */
    fun readableStamp(
        value: String,
        datePattern: String,
        timePattern: String,
        locale: Locale,
    ): String {
        val (day, time) = STAMP.matchEntire(value)?.destructured ?: return value
        return try {
            val date = LocalDate.parse(day).format(DateTimeFormatter.ofPattern(datePattern, locale))
            if (time.isEmpty()) {
                date
            } else {
                "$date, ${LocalTime.parse(time).format(DateTimeFormatter.ofPattern(timePattern, locale))}"
            }
        } catch (_: DateTimeException) {
            value
        }
    }

    private val STAMP = Regex("""(\d{4}-\d{2}-\d{2})(?:[T ](\d{2}:\d{2})(?::\d{2}(?:\.\d+)?)?(?:Z|[+-]\d{2}:?\d{2})?)?""")
}
