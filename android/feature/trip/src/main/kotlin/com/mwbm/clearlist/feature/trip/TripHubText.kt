package com.mwbm.clearlist.feature.trip

import android.content.res.Resources
import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.featureslogic.BookingEdit
import com.mwbm.clearlist.core.featureslogic.BookingFieldChange
import com.mwbm.clearlist.core.featureslogic.MinorUnitsText
import com.mwbm.clearlist.core.featureslogic.StayCost
import com.mwbm.clearlist.core.featureslogic.StayPlan
import com.mwbm.clearlist.core.featureslogic.StayPlanNames
import com.mwbm.clearlist.core.featureslogic.StayPlanner
import com.mwbm.clearlist.core.featureslogic.StayTravel
import com.mwbm.clearlist.core.featureslogic.StoredCancelBy
import com.mwbm.clearlist.core.featureslogic.TripCopyCounts
import com.mwbm.clearlist.core.featureslogic.TripCopyLeftOut
import com.mwbm.clearlist.core.featureslogic.TripHubClash
import com.mwbm.clearlist.core.featureslogic.TripHubMoney
import com.mwbm.clearlist.core.featureslogic.TripHubPacking
import com.mwbm.clearlist.core.featureslogic.TripHubPlan
import com.mwbm.clearlist.core.featureslogic.TripHubSpending
import com.mwbm.clearlist.core.featureslogic.TripHubStep
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.featureslogic.TripTime
import java.util.Locale

/**
 * The words and small decisions of V2's trip screens (P7-1 to P7-4): what the hub, a booking's changes, a trip copy and the
 * choice of where to stay say (iOS UtilitiesTripHubText.swift). No model and no clock.
 */
internal class TripHubText(
    private val resources: Resources,
    private val locale: Locale = resources.configuration.locales[0],
) {
    fun money(
        minor: Long,
        currency: String,
    ): String = MinorUnits.text(minor, currency, locale)

    fun travellers(count: Int): String = resources.getQuantityString(R.plurals.trip_hub_travellers, count, count)

    /** "Europe/Rome" as "Rome time". */
    fun zoneName(zone: String): String = text(R.string.trip_hub_zone_time, zone.substringAfterLast('/').replace('_', ' '))

    fun day(day: String): String = TripText.headerDate(day, locale)

    /** A stored cancel-by ("yyyy-MM-dd[ HH:mm] zone[ assumed]") in words; null when there is none this app can read. */
    fun cancelBy(
        stored: String?,
        now: Long,
    ): String? {
        val read = StoredCancelBy.parse(stored) ?: return null
        val moment = listOfNotNull(day(read.by.date), read.by.time).joinToString(", ")
        val zone = text(if (read.zoneAssumed) R.string.trip_hub_zone_assumed else R.string.trip_hub_zone, zoneName(read.by.zone))
        val words = "$moment $zone"
        val mention = read.by.mention(now)
        return when (mention.level) {
            "passed" -> text(R.string.trip_hub_cancel_passed, words)
            "today" -> text(R.string.trip_hub_cancel_today, words)
            "soon", "coming" ->
                text(R.string.trip_hub_cancel_left, words, plural(R.plurals.trip_hub_days, mention.daysLeft))
            else -> text(R.string.trip_hub_cancel_by, words)
        }
    }

    // Hub

    fun missing(fields: List<String>): String? {
        if (fields.isEmpty()) return null
        val words =
            fields.map {
                when (it) {
                    "reference" -> text(R.string.trip_hub_missing_reference)
                    "confirmation" -> text(R.string.trip_hub_missing_confirmation)
                    "day" -> text(R.string.trip_hub_missing_day)
                    "time" -> text(R.string.trip_hub_missing_time)
                    "place" -> text(R.string.trip_hub_missing_place)
                    else -> it
                }
            }
        return text(R.string.trip_hub_missing, words.joinToString(", "))
    }

    data class Step(
        val title: String,
        val detail: String,
    )

    fun step(
        step: TripHubStep,
        planName: String?,
        clash: TripHubClash?,
        missing: List<String>,
    ): Step {
        val name = planName ?: text(R.string.trip_hub_this_booking)
        return when (step.kind) {
            "copyTrip" -> Step(text(R.string.trip_hub_step_copy), text(R.string.trip_hub_step_copy_detail))
            "decideCancellation" ->
                Step(
                    text(R.string.trip_hub_step_decide, name),
                    text(
                        if (step.reason == "cancelBySoon") {
                            R.string.trip_hub_step_decide_close
                        } else {
                            R.string.trip_hub_step_decide_coming
                        },
                    ),
                )
            "fixOverlap" ->
                Step(
                    text(R.string.trip_hub_step_overlap),
                    clash?.let { text(R.string.trip_hub_step_overlap_detail, it.planName, it.otherName) }
                        ?: text(R.string.trip_hub_step_overlap_two),
                )
            "nextPlan" ->
                Step(
                    text(R.string.trip_hub_step_next, planName ?: text(R.string.trip_hub_your_plan)),
                    text(if (step.reason == "happeningNext") R.string.trip_hub_step_happening else R.string.trip_hub_step_coming),
                )
            "completeBooking" ->
                Step(text(R.string.trip_hub_step_finish, name), missing(missing) ?: text(R.string.trip_hub_step_finish_detail))
            "addDates" -> Step(text(R.string.trip_hub_step_dates), text(R.string.trip_hub_step_dates_detail))
            "addPlan" -> Step(text(R.string.trip_hub_step_plan), text(R.string.trip_hub_step_plan_detail))
            else -> Step(text(R.string.trip_hub_step_pack), text(R.string.trip_hub_step_pack_detail))
        }
    }

    /** One currency's budget against what is booked and billed. A bill may be for a plan's cost, so they aren't added. */
    fun spending(spending: TripHubSpending): List<String> {
        fun amount(minor: Long) = money(minor, spending.currency)
        return buildList {
            spending.budgetMinor?.let { add(text(R.string.trip_hub_budget, amount(it))) }
            if (spending.bookedMinor != 0L) add(text(R.string.trip_hub_booked, amount(spending.bookedMinor)))
            if (spending.billedMinor != 0L) add(text(R.string.trip_hub_billed, amount(spending.billedMinor)))
            spending.leftAtMostMinor?.let { left ->
                add(
                    if (spending.over) {
                        text(R.string.trip_hub_over, amount(if (left == Long.MIN_VALUE) Long.MAX_VALUE else -left))
                    } else {
                        text(R.string.trip_hub_left, amount(left))
                    },
                )
            }
        }
    }

    fun unknownAmounts(count: Int): String? = if (count == 0) null else plural(R.plurals.trip_hub_unknown, count)

    fun packing(packing: TripHubPacking): String =
        if (packing.total == 0) {
            text(R.string.trip_hub_packing_empty)
        } else {
            text(R.string.trip_hub_packed, packing.total - packing.left, packing.total)
        }

    // A booking's changes

    fun field(field: String): String =
        text(
            when (field) {
                "number" -> R.string.booking_change_number
                "start" -> R.string.booking_change_start
                "end" -> R.string.booking_change_end
                "place" -> R.string.booking_change_place
                "cost" -> R.string.booking_change_cost
                else -> R.string.booking_change_cancel_by
            },
        )

    /** A change's value as a person reads it; "Not set" for none. */
    fun value(
        field: String,
        value: String?,
    ): String {
        if (value.isNullOrEmpty()) return text(R.string.booking_change_not_set)
        val parts = value.split(" ").filter { it.isNotEmpty() }
        return when (field) {
            "start", "end", "cancelBy" -> {
                val day = parts.firstOrNull()?.takeIf { TripTime.parseDay(it) != null } ?: return value
                var words = day(day)
                var rest = parts.drop(1)
                val time = rest.firstOrNull()?.takeIf { TIME.matches(it) }
                if (time != null) {
                    words += ", $time"
                    rest = rest.drop(1)
                }
                rest.firstOrNull()?.let { words += " ${text(R.string.trip_hub_zone, zoneName(it))}" }
                words
            }
            "cost" -> {
                val minor = parts.getOrNull(0)?.toLongOrNull()
                if (parts.size != 2 || minor == null) value else money(minor, parts[1])
            }
            else -> value
        }
    }

    fun byHand(byHand: String): String? =
        when (byHand) {
            "yes" -> text(R.string.booking_change_by_hand)
            "unknown" -> text(R.string.booking_change_maybe_by_hand)
            else -> null
        }

    fun status(state: ChangeState): String =
        when (state) {
            ChangeState.OFFERED -> ""
            ChangeState.UPDATED -> text(R.string.booking_change_updated)
            ChangeState.ALREADY -> text(R.string.booking_change_already)
            ChangeState.KEPT -> text(R.string.booking_change_kept)
            ChangeState.DECLINED -> text(R.string.booking_change_declined)
        }

    // Copying a trip

    /** What the copy holds, without the parts it holds none of. */
    fun counts(counts: TripCopyCounts): List<String> =
        listOf(
            counts.plans to R.plurals.trip_copy_plans,
            counts.places to R.plurals.trip_copy_ideas,
            counts.listItems to R.plurals.trip_copy_list_items,
            counts.notes to R.plurals.trip_copy_notes,
            counts.budgets to R.plurals.trip_copy_budgets,
            counts.reminders to R.plurals.trip_copy_reminders,
        ).filter { it.first > 0 }.map { plural(it.second, it.first) }

    /** "2 booking references (from the old booking)"; null for what isn't worth telling. */
    fun leftOut(left: TripCopyLeftOut): String? {
        val what =
            when (left.what) {
                "lists" -> R.plurals.trip_copy_lists
                "listItems" -> R.plurals.trip_copy_list_items
                "budgets" -> R.plurals.trip_copy_budgets
                "places" -> R.plurals.trip_copy_ideas
                "plans" -> R.plurals.trip_copy_plans
                "bookingReferences" -> R.plurals.trip_copy_references_count
                "prices" -> R.plurals.trip_copy_prices
                "attachments" -> R.plurals.trip_copy_photos
                "votes" -> R.plurals.trip_copy_votes
                "assignments" -> R.plurals.trip_copy_assignments
                "ticks" -> R.plurals.trip_copy_ticks
                "notes" -> R.plurals.trip_copy_notes
                "links" -> R.plurals.trip_copy_links
                "reminders" -> R.plurals.trip_copy_reminders
                "members" -> R.plurals.trip_copy_people
                "bills" -> R.plurals.trip_copy_bills
                else -> return null
            }
        val why =
            text(
                when (left.why) {
                    "oldBooking" -> R.string.trip_copy_why_old_booking
                    "oldTrip" -> R.string.trip_copy_why_old_trip
                    "people" -> R.string.trip_copy_why_people
                    "private" -> R.string.trip_copy_why_private
                    "done" -> R.string.trip_copy_why_done
                    "past" -> R.string.trip_copy_why_past
                    "cancelled" -> R.string.trip_copy_why_cancelled
                    "notChosen" -> R.string.trip_copy_why_not_chosen
                    "tooDeep" -> R.string.trip_copy_why_too_deep
                    else -> R.string.trip_copy_why_too_many
                },
            )
        return text(R.string.trip_copy_left_line, plural(what, left.count), why)
    }

    // Where to stay

    fun duration(minutes: Long): String {
        val hours = (minutes / 60).toInt()
        val rest = (minutes % 60).toInt()
        return when {
            hours == 0 -> text(R.string.stay_minutes, rest)
            rest == 0 -> text(R.string.stay_hours, hours)
            else -> text(R.string.stay_hours_minutes, hours, rest)
        }
    }

    fun nights(nights: Int): String = plural(R.plurals.stay_nights, nights)

    fun bases(count: Int): String =
        text(
            when (count) {
                1 -> R.string.stay_one_base
                2 -> R.string.stay_two_bases
                else -> R.string.stay_three_bases
            },
        )

    fun travel(travel: StayTravel): List<String> =
        buildList {
            if (travel.knownMinutes > 0) add(text(R.string.stay_travel_typed, duration(travel.knownMinutes)))
            if (travel.estimatedMinutes > 0) add(text(R.string.stay_travel_estimated, duration(travel.estimatedMinutes)))
            if (travel.unknownLegs > 0) add(plural(R.plurals.stay_journeys_unknown, travel.unknownLegs))
        }

    fun cost(cost: StayCost): List<String> =
        buildList {
            cost.totals.forEach { add(text(R.string.stay_cost, money(it.minor, it.currency), nights(it.nights))) }
            if (cost.unpricedNights > 0) add(text(R.string.stay_unpriced, nights(cost.unpricedNights)))
        }

    fun unavailable(reason: String?): String =
        text(
            when (reason) {
                "tooFewNights" -> R.string.stay_no_nights
                "tooFewBases" -> R.string.stay_no_bases
                "minNights" -> R.string.stay_no_min_nights
                else -> R.string.stay_no_bookings
            },
        )

    fun why(reasons: List<String>): String {
        val words =
            reasons.mapNotNull {
                when (it) {
                    "onlyPossible" -> R.string.stay_why_only
                    "lowestScore" -> R.string.stay_why_score
                    "tieFewerStays" -> R.string.stay_why_fewer_stays
                    "lessTravel" -> R.string.stay_why_travel
                    "fewerTransfers" -> R.string.stay_why_transfers
                    "fewerUnknownLegs" -> R.string.stay_why_unknown
                    "fewerLeftOut" -> R.string.stay_why_left_out
                    "cheaper" -> R.string.stay_why_cheaper
                    "fewerLongJourneys" -> R.string.stay_why_long_journeys
                    "lessWaiting" -> R.string.stay_why_waiting
                    else -> null
                }?.let { id -> text(id) }
            }
        return text(R.string.stay_option_suggested, words.joinToString(", "))
    }

    fun behind(reasons: List<String>): String {
        val words =
            reasons.mapNotNull {
                when (it) {
                    "moreTravel" -> R.string.stay_behind_travel
                    "moreTransfers" -> R.string.stay_behind_transfers
                    "moreUnknownLegs" -> R.string.stay_behind_unknown
                    "moreLeftOut" -> R.string.stay_behind_left_out
                    "moreLongJourneys" -> R.string.stay_behind_long_journeys
                    "moreWaiting" -> R.string.stay_behind_waiting
                    "dearer" -> R.string.stay_behind_dearer
                    "moreStays" -> R.string.stay_behind_stays
                    else -> null
                }?.let { id -> text(id) }
            }
        return text(R.string.stay_behind, words.joinToString(", "))
    }

    fun leftOut(
        name: String,
        reason: String,
    ): String =
        text(
            R.string.stay_left_out_line,
            name,
            text(
                when (reason) {
                    "openingHours" -> R.string.stay_left_out_hours
                    "tooLong" -> R.string.stay_left_out_long
                    "outsideTrip" -> R.string.stay_left_out_day
                    else -> R.string.stay_left_out_room
                },
            ),
        )

    fun ruledOut(
        name: String,
        nights: Int,
    ): String = text(R.string.stay_ruled_out, name, nights(nights))

    /** The journeys over the limit, the waiting at changes of place and what nobody typed. */
    fun checks(plan: StayPlan): List<String> =
        buildList {
            if (plan.longJourneys > 0) add(plural(R.plurals.stay_long_journeys, plan.longJourneys))
            if (plan.waitingMinutes > 0) add(text(R.string.stay_waiting, duration(plan.waitingMinutes)))
            val missing =
                plan.notChecked.mapNotNull {
                    when (it) {
                        "openingHours" -> R.string.stay_check_hours
                        "minNights" -> R.string.stay_check_min_nights
                        "checkTimes" -> R.string.stay_check_times
                        "longJourney" -> R.string.stay_check_longest
                        else -> null
                    }?.let { id -> text(id) }
                }
            if (missing.isNotEmpty()) add(text(R.string.stay_not_checked, missing.joinToString(", ")))
        }

    fun mode(word: String): String =
        text(
            when (word) {
                "walk" -> R.string.stay_mode_walk
                "drive" -> R.string.stay_mode_drive
                else -> R.string.stay_mode_transit
            },
        )

    fun refusal(reason: String?): String =
        text(
            when (reason) {
                "tooFewDays" -> R.string.stay_refusal_days
                "daysNotConsecutive" -> R.string.stay_refusal_gap
                "noPlaces" -> R.string.stay_refusal_places
                "tooLarge" -> R.string.stay_refusal_large
                "conflictingBookings" -> R.string.stay_refusal_bookings
                "noTravelTimes" -> R.string.stay_refusal_travel
                "noStays" -> R.string.stay_refusal_none
                "baseMissing" -> R.string.stay_refusal_missing
                "outsideTrip" -> R.string.stay_refusal_outside
                "overlap" -> R.string.stay_refusal_overlap
                else -> R.string.stay_refusal_other
            },
        )

    private fun text(
        id: Int,
        vararg args: Any,
    ): String = if (args.isEmpty()) resources.getString(id) else resources.getString(id, *args)

    private fun plural(
        id: Int,
        count: Int,
    ): String = resources.getQuantityString(id, count, count)

    /** A booking on the hub. */
    data class Booking(
        val id: String,
        val name: String,
        val day: String?,
        val cancelled: Boolean,
        val cancelBy: String?,
    )

    companion object {
        private val TIME = Regex("([01][0-9]|2[0-3]):[0-5][0-9]")

        /** The trip's bookings in date order; a stay's check-out is left to its check-in. */
        fun bookings(plans: List<TripHubPlan>): List<Booking> {
            val booked = plans.filter { it.booking || !it.bookingRef.isNullOrEmpty() }
            val names = booked.map { it.name }.toSet()
            return booked
                .filter {
                    !it.name.startsWith(StayPlanNames.CHECK_OUT) ||
                        (StayPlanNames.CHECK_IN + it.name.removePrefix(StayPlanNames.CHECK_OUT)) !in names
                }.sortedWith(compareBy({ it.day ?: "9999" }, { it.start ?: Long.MAX_VALUE }, { it.id }))
                .map { Booking(it.id, it.name, it.day, it.cancelled, it.cancelBy) }
        }

        /** The typed number of travellers: empty is none; null for text that isn't 1 to 99. */
        fun typedTravellers(text: String): Typed<Int>? {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return Typed(null)
            return trimmed.toIntOrNull()?.takeIf { it in 1..99 }?.let { Typed(it) }
        }

        /** The typed budget: empty is none; null for text that isn't an amount above nothing. */
        fun typedBudget(
            text: String,
            currency: String,
            locale: Locale = Locale.getDefault(),
        ): Typed<TripHubMoney>? {
            if (text.isBlank()) return Typed(null)
            val minor = MinorUnitsText.parseExact(text, currency, locale)?.takeIf { it > 0 } ?: return null
            return Typed(TripHubMoney(minor, currency))
        }

        /** "9:00" or "15.30" as typed, made "09:00" and "15:30"; null when it isn't a time. */
        fun clock(typed: String): String? {
            val trimmed = typed.trim().replace('.', ':')
            val text = if (trimmed.length == 4) "0$trimmed" else trimmed
            return text.takeIf { StayPlanner.clock(it) != null }
        }

        /**
         * The rows on screen: the first preview's fields, each with what it replaces now (accepting one can move another, as
         * a new start moves the end) and who is said to have edited it, which only the first preview can tell.
         */
        fun rows(
            first: List<BookingFieldChange>,
            current: List<BookingFieldChange>,
            done: Map<String, ChangeState>,
        ): List<ChangeRow> =
            first.map { change ->
                val state = done[change.field]
                val now = current.firstOrNull { it.field == change.field }
                when {
                    state != null -> ChangeRow(change, state)
                    now == null -> ChangeRow(change, ChangeState.ALREADY)
                    else -> ChangeRow(now.copy(byHand = change.byHand), ChangeState.OFFERED)
                }
            }

        /** What accepting [field] did. */
        fun state(
            field: String,
            edit: BookingEdit,
        ): ChangeState =
            when (field) {
                in edit.applied -> ChangeState.UPDATED
                in edit.already -> ChangeState.ALREADY
                else -> ChangeState.KEPT
            }
    }
}

/** What a typed field says: [value] null is nothing typed. */
internal data class Typed<T>(
    val value: T?,
)

internal enum class ChangeState {
    /** Waiting for a tap. */
    OFFERED,
    UPDATED,

    /** The plan reads as the message does. */
    ALREADY,

    /** Accepted, but left alone: edited since, or the plan can't hold it. */
    KEPT,

    /** The person said to leave it. */
    DECLINED,
}

internal data class ChangeRow(
    val change: BookingFieldChange,
    val state: ChangeState,
)

/** A stored cancel-by date in the hub's words as of [at], for its reminder; null when there is none this app can read. */
public fun tripCancelByWords(
    resources: Resources,
    stored: String,
    at: Long,
): String? = TripHubText(resources).cancelBy(stored, at)
