package com.mwbm.clearlist.core.featureslogic

// The top of a trip's screen (V2 brief §2.8), from facts the app already has: iOS UtilitiesTripHub.swift, with the same
// answers on ios/ClearlistTests/TripHubVectors.json. Days are "yyyy-MM-dd" in the trip's zone, the order is stable, each
// group has a limit and a count of the rest. Overlaps are found by the trip screen's own rule ([TripDayRows]) and passed
// in. Money is minor units, never added across currencies, and an amount nobody recorded is counted, not guessed. Pure.

import java.text.Normalizer

public data class TripHubPlan(
    val id: String,
    val name: String,
    val day: String? = null,
    /** Seconds since 1970. */
    val start: Long? = null,
    /** It is a booking (a reference makes it one too). */
    val booking: Boolean = false,
    val bookingRef: String? = null,
    val hasPlace: Boolean? = null,
    /** False when its source left it to be confirmed; null when nothing says. */
    val confirmed: Boolean? = null,
    val done: Boolean = false,
    val cancelled: Boolean = false,
    /** [CancelBy.text]. */
    val cancelBy: String? = null,
    val costMinor: Long? = null,
    val currency: String? = null,
)

/** Two plans of one day that overlap ([TripDayRows]). */
public data class TripHubClash(
    val planID: String,
    val day: String,
    val planName: String,
    val otherName: String,
)

public data class TripHubPacking(
    val left: Int,
    val total: Int,
)

public data class TripHubMoney(
    val minor: Long? = null,
    val currency: String? = null,
)

public data class TripHubInput(
    /** Today in the trip's zone. */
    val today: String,
    val now: Long,
    val startDay: String? = null,
    val endDay: String? = null,
    val plans: List<TripHubPlan> = emptyList(),
    val clashes: List<TripHubClash> = emptyList(),
    val packing: TripHubPacking? = null,
    val budgets: List<TripHubMoney> = emptyList(),
    /** One per bill on the trip. */
    val bills: List<TripHubMoney> = emptyList(),
)

public data class TripHubStep(
    /** copyTrip, decideCancellation, fixOverlap, nextPlan, completeBooking, addDates, addPlan or pack. */
    val kind: String,
    val reason: String,
    val planID: String? = null,
)

public data class TripHubBooking(
    val planID: String,
    val name: String,
    val day: String?,
    /** day, time, place, reference, confirmation. */
    val missing: List<String>,
)

public data class TripHubDeadline(
    val planID: String,
    val name: String,
    val cancelBy: String,
    val daysLeft: Int,
    val level: String,
)

public data class TripHubSpending(
    val currency: String,
    val budgetMinor: Long?,
    /** Costs written on plans, and bill totals. A bill may be for a plan's cost, so the two are not added. */
    val bookedMinor: Long,
    val billedMinor: Long,
    /** The budget less the larger of the two: no more than this is left. */
    val leftAtMostMinor: Long?,
    val over: Boolean,
)

public data class TripHubResult(
    /** undated, upcoming, underway or over. */
    val phase: String,
    val daysToGo: Int?,
    val dayNumber: Int?,
    val dayCount: Int?,
    val next: TripHubStep?,
    val bookings: List<TripHubBooking>,
    val moreBookings: Int,
    val deadlines: List<TripHubDeadline>,
    val moreDeadlines: Int,
    val overlaps: List<TripHubClash>,
    val moreOverlaps: Int,
    val packingLeft: Int?,
    val spending: List<TripHubSpending>,
    /** Bookings without a cost and bills without a total. */
    val unknownAmounts: Int,
)

public object TripHub {
    public const val LIMIT: Int = 3
    public const val BOOKING_SOON_DAYS: Int = 14
    public const val PACKING_DAYS: Int = 3

    public fun make(input: TripHubInput): TripHubResult {
        val today = dayIndex(input.today) ?: 0
        val first = dayIndex(input.startDay)
        val last = dayIndex(input.endDay) ?: first
        var phase = "undated"
        var toGo: Int? = null
        var number: Int? = null
        var count: Int? = null
        if (first != null && last != null) {
            count = maxOf(last - first, 0) + 1
            when {
                today < first -> {
                    phase = "upcoming"
                    toGo = first - today
                }
                today <= last -> {
                    phase = "underway"
                    number = today - first + 1
                }
                else -> phase = "over"
            }
        }
        val over = phase == "over"
        val live = input.plans.filter { !it.cancelled }
        // Still ahead: not over, ticked or on a day gone by.
        val ahead =
            if (over) {
                emptyList()
            } else {
                live
                    .filter { plan -> !plan.done && (dayIndex(plan.day)?.let { it >= today } ?: true) }
                    .sortedWith(
                        compareBy<TripHubPlan>({ it.day ?: "9999" }, { it.start ?: Long.MAX_VALUE }).thenBy(codePointOrder) { it.id },
                    )
            }

        // The same name typed two ways ("é" as one character or two) is one stay, as Swift compares them.
        val names = live.mapTo(mutableSetOf()) { Normalizer.normalize(it.name, Normalizer.Form.NFC) }
        val bookings = ahead.mapNotNull { booking(it, names) }

        // A deadline counts even when its plan's day has passed or isn't set: the money is still at stake.
        val deadlines =
            (if (over) emptyList() else live)
                .mapNotNull { plan ->
                    val by = CancelBy.parse(plan.cancelBy)?.takeIf { !plan.done && it.isDue(input.now) } ?: return@mapNotNull null
                    val mention = by.mention(input.now)
                    by to TripHubDeadline(plan.id, plan.name, by.text, mention.daysLeft, mention.level)
                }.sortedWith(
                    compareBy<Pair<CancelBy, TripHubDeadline>>({ it.first.date }, { it.first.time.orEmpty() })
                        .thenBy(codePointOrder) { it.second.planID },
                ).map { it.second }

        val liveIDs = live.mapTo(mutableSetOf()) { it.id }
        val overlaps =
            (if (over) emptyList() else input.clashes)
                .filter { clash -> clash.planID in liveIDs && (dayIndex(clash.day)?.let { it >= today } ?: false) }
                .sortedWith(compareBy<TripHubClash> { it.day }.thenBy(codePointOrder) { it.planID })

        val packingLeft = if (over) null else input.packing?.left?.takeIf { it > 0 }
        val upNext =
            ahead
                .filter { plan -> plan.start?.let { it >= input.now } ?: false }
                .minWithOrNull(compareBy<TripHubPlan> { it.start }.thenBy(codePointOrder) { it.id })

        fun step(): TripHubStep? {
            if (over) return TripHubStep("copyTrip", "tripOver")
            val due = deadlines.firstOrNull()
            if (due != null && due.daysLeft <= CancelBy.SOON_DAYS) {
                return TripHubStep("decideCancellation", "cancelBySoon", due.planID)
            }
            overlaps.firstOrNull()?.let { return TripHubStep("fixOverlap", "plansOverlap", it.planID) }
            if ((phase == "underway" || toGo == 1) && upNext != null) return TripHubStep("nextPlan", "happeningNext", upNext.id)
            bookings
                .firstOrNull { b -> dayIndex(b.day)?.let { it - today <= BOOKING_SOON_DAYS } ?: false }
                ?.let { return TripHubStep("completeBooking", "bookingIncomplete", it.planID) }
            if (phase == "undated") return TripHubStep("addDates", "noDates")
            if (live.isEmpty()) return TripHubStep("addPlan", "nothingPlanned")
            if (packingLeft != null && toGo != null && toGo <= PACKING_DAYS) return TripHubStep("pack", "packingBeforeLeaving")
            if (due != null) return TripHubStep("decideCancellation", "cancelByComing", due.planID)
            bookings.firstOrNull()?.let { return TripHubStep("completeBooking", "bookingIncomplete", it.planID) }
            return upNext?.let { TripHubStep("nextPlan", "comingUp", it.id) }
        }

        val booked = mutableMapOf<String, Long>()
        val billed = mutableMapOf<String, Long>()
        val budgets = mutableMapOf<String, Long>()
        var unknown = 0
        for (plan in live) {
            if (plan.costMinor != null && plan.currency != null) {
                booked.merge(plan.currency, plan.costMinor, ::sum)
            } else if (isBooking(plan) && !plan.name.startsWith(CHECK_OUT)) {
                unknown += 1
            }
        }
        for (bill in input.bills) {
            if (bill.minor != null && bill.currency != null) billed.merge(bill.currency, bill.minor, ::sum) else unknown += 1
        }
        for (budget in input.budgets) {
            if (budget.minor != null && budget.currency != null) budgets.merge(budget.currency, budget.minor, ::sum)
        }
        val spending =
            (booked.keys + billed.keys + budgets.keys).sortedWith(codePointOrder).map { currency ->
                val plansMinor = booked[currency] ?: 0
                val billsMinor = billed[currency] ?: 0
                val spent = maxOf(plansMinor, billsMinor)
                val left = budgets[currency]?.let { sum(it, if (spent == Long.MIN_VALUE) Long.MAX_VALUE else -spent) }
                TripHubSpending(currency, budgets[currency], plansMinor, billsMinor, left, (left ?: 0) < 0)
            }

        return TripHubResult(
            phase = phase,
            daysToGo = toGo,
            dayNumber = number,
            dayCount = count,
            next = step(),
            bookings = bookings.take(LIMIT),
            moreBookings = maxOf(bookings.size - LIMIT, 0),
            deadlines = deadlines.take(LIMIT),
            moreDeadlines = maxOf(deadlines.size - LIMIT, 0),
            overlaps = overlaps.take(LIMIT),
            moreOverlaps = maxOf(overlaps.size - LIMIT, 0),
            packingLeft = packingLeft,
            spending = spending,
            unknownAmounts = unknown,
        )
    }

    /** Money stops at the largest amount rather than overflowing. */
    private fun sum(
        a: Long,
        b: Long,
    ): Long {
        val total = a + b
        return if ((a xor total) and (b xor total) < 0) {
            if (a < 0) Long.MIN_VALUE else Long.MAX_VALUE
        } else {
            total
        }
    }

    private fun booking(
        plan: TripHubPlan,
        names: Set<String>,
    ): TripHubBooking? {
        if (!isBooking(plan)) return null
        // A stay is two plans; its check-in speaks for both.
        val stay = plan.name.takeIf { it.startsWith(CHECK_OUT) }?.removePrefix(CHECK_OUT)
        if (stay != null && Normalizer.normalize("Check in: $stay", Normalizer.Form.NFC) in names) return null
        val missing =
            listOfNotNull(
                "day".takeIf { plan.day == null },
                "time".takeIf { plan.start == null },
                "place".takeIf { plan.hasPlace == false },
                "reference".takeIf { plan.bookingRef.isNullOrEmpty() },
                "confirmation".takeIf { plan.confirmed == false },
            )
        return if (missing.isEmpty()) null else TripHubBooking(plan.id, plan.name, plan.day, missing)
    }

    private const val CHECK_OUT = "Check out: "

    private fun isBooking(plan: TripHubPlan) = plan.booking || !plan.bookingRef.isNullOrEmpty()

    private fun dayIndex(day: String?): Int? = day?.let(TripTime::parseDay)?.toEpochDay()?.toInt()
}
