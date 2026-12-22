package com.mwbm.clearlist.core.featureslogic

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

// Where to stay (V2 brief §2.8): iOS UtilitiesStayPlanner.swift, whose header states the model, the score and the
// search; the same answers on ios/ClearlistTests/StayVectors.json. Pure: no storage, no network, no clock.

public data class StayPrice(
    /** Minor units per night. */
    val minor: Long,
    val currency: String,
)

public data class StayPlace(
    val id: String,
    val lat: Double,
    val lng: Double,
    val visitMinutes: Int,
    /** 1 (if there's time) to 3 (must see). */
    val priority: Int,
    val fixedDay: String? = null,
    /** "HH:MM", as typed, the same every day. */
    val opens: String? = null,
    val closes: String? = null,
)

public data class StayBase(
    val id: String,
    val lat: Double,
    val lng: Double,
    val price: StayPrice? = null,
    /** "HH:MM": the earliest you can check in and the latest you can check out. */
    val checkIn: String? = null,
    val checkOut: String? = null,
    val minNights: Int? = null,
)

/** A stay already made: the nights from [checkIn] up to, not including, [checkOut]. */
public data class StayBooking(
    val id: String,
    val lat: Double,
    val lng: Double,
    val checkIn: String,
    val checkOut: String,
    val price: StayPrice? = null,
)

public data class StayLeg(
    val from: String,
    val to: String,
    val minutes: Int?,
    /** known, estimated or missing. */
    val kind: String,
)

public data class StayWeights(
    val unknownLegMinutes: Int = 240,
    val transferMinutes: Int = 90,
    val leftOutMinutes: Int = 600,
    /** Minor units of money worth one minute of travel; null leaves price out of the score. */
    val minorPerMinute: Long? = null,
)

public data class StayInput(
    /** The trip's days, consecutive, "YYYY-MM-DD". */
    val days: List<String>,
    val places: List<StayPlace>,
    /** Places to stay the person added; empty derives one at each distinct saved place. */
    val bases: List<StayBase> = emptyList(),
    val travel: List<StayLeg> = emptyList(),
    val bookings: List<StayBooking> = emptyList(),
    val weights: StayWeights = StayWeights(),
    val dayVisitMinutes: Int? = null,
    /** The longest walk or journey the person is comfortable with. */
    val maxLegMinutes: Int? = null,
)

public data class StayLimits(
    val maxNights: Int = 30,
    val maxPlaces: Int = 60,
    val maxBases: Int = 60,
    val maxBookings: Int = 6,
    val searchLimit: Int = 20_000,
    val shortlist: Int = 8,
    val dayVisitMinutes: Int = 480,
)

public data class StayScore(
    val total: Long,
    val travel: Long,
    val unknown: Long,
    val transfers: Long,
    val leftOut: Long,
    val price: Long,
    val longLegs: Long = 0,
    val waiting: Long = 0,
)

public data class StayTravel(
    val knownMinutes: Long,
    val estimatedMinutes: Long,
    val unknownLegs: Int,
)

public data class StayPair(
    val from: String,
    val to: String,
)

public data class StayTotal(
    val currency: String,
    val minor: Long,
    val nights: Int,
)

public data class StayCost(
    /** One per currency; they are never added together. */
    val totals: List<StayTotal>,
    val unpricedNights: Int,
)

public data class StayDay(
    val date: String,
    /** In the order to visit. */
    val places: List<String>,
)

public data class StayBlock(
    val baseId: String,
    val from: String,
    val nights: Int,
    val bookedNights: Int,
    val days: List<StayDay>,
)

public data class StayLeftOut(
    val id: String,
    /** tooLong, openingHours, noRoom or outsideTrip. */
    val reason: String,
)

public data class StayPlan(
    val score: StayScore,
    val travel: StayTravel,
    val missing: List<StayPair>,
    val transfers: Int,
    val cost: StayCost,
    val stays: List<StayBlock>,
    val leftOut: List<StayLeftOut>,
    val flags: List<String>,
    /** Journeys longer than the person is comfortable with. */
    val longJourneys: Int = 0,
    /** Between checking out and checking in, over all changes of place, less the journeys. */
    val waitingMinutes: Long = 0,
    /** What nobody typed, so wasn't checked: openingHours, minNights, checkTimes, longJourney. */
    val notChecked: List<String> = emptyList(),
)

public data class StayOption(
    val stays: Int,
    val plan: StayPlan? = null,
    /** Why there is no plan: tooFewNights, tooFewBases, minNights or bookings. */
    val unavailable: String? = null,
    /**
     * Why it ranks below the suggested one: moreTravel, moreTransfers, moreUnknownLegs, moreLeftOut, moreLongJourneys,
     * moreWaiting, dearer or moreStays.
     */
    val behind: List<String>? = null,
)

/** A place to stay that no option can use. */
public data class StayRuledOut(
    val base: String,
    /** minNights. */
    val reason: String,
    val nights: Int,
)

public data class StaySuggestion(
    val stays: Int,
    /** onlyPossible, lowestScore or tieFewerStays, then what it does better than the next best. */
    val reasons: List<String>,
)

public data class StayResult(
    /** ok or refused. */
    val status: String,
    /** tooFewDays, daysNotConsecutive, noPlaces, tooLarge, invalidInput, conflictingBookings or noTravelTimes. */
    val refusal: String? = null,
    /** exact or heuristic. */
    val method: String? = null,
    val limits: StayLimits? = null,
    val weights: StayWeights? = null,
    val priceScored: Boolean? = null,
    /** Why price isn't scored: noWeight, unpriced or mixedCurrencies. */
    val priceNote: String? = null,
    val derivedBases: Boolean? = null,
    val options: List<StayOption>? = null,
    val suggested: StaySuggestion? = null,
    val ruledOut: List<StayRuledOut>? = null,
)

public object StayPlanner {
    internal const val MAX_MINUTES = 100_000
    internal const val MAX_MINOR = 1_000_000_000L
    private const val LONG_LEG_MINUTES = 120
    private const val WAITING_DIVISOR = 4

    /** Minutes after midnight for "HH:MM" (24-hour, two digits each), else null. */
    public fun clock(text: String): Int? {
        if (text.length != 5 || text[2] != ':' || intArrayOf(0, 1, 3, 4).any { text[it] !in '0'..'9' }) return null
        val hours = (text[0] - '0') * 10 + (text[1] - '0')
        val minutes = (text[3] - '0') * 10 + (text[4] - '0')
        return if (hours < 24 && minutes < 60) hours * 60 + minutes else null
    }

    /**
     * A travel time guessed from the straight-line distance, over a third further than the crow flies: on foot 80 m a
     * minute; a ride only if it beats that: by car 30 km an hour and 5 minutes, by public transport 15 km an hour and
     * 10 minutes, with no way of travelling chosen 20 km an hour and 5 minutes. Never stored.
     */
    public fun estimatedMinutes(
        meters: Double,
        mode: String?,
    ): Int {
        val road = max(meters, 0.0) * 1.3
        val walk = ceil(road / 80)
        val ride =
            when (mode) {
                "walk" -> walk
                "drive" -> 5 + ceil(road / 500)
                "transit" -> 10 + ceil(road / 250)
                else -> 5 + ceil(road / 333)
            }
        return minOf(walk, ride, MAX_MINUTES.toDouble()).toInt()
    }

    public fun plan(input: StayInput): StayResult {
        val limits = StayLimits(dayVisitMinutes = input.dayVisitMinutes ?: StayLimits().dayVisitMinutes)
        val search =
            when (val made = make(input, limits)) {
                is Made.Refused -> return StayResult("refused", refusal = made.reason)
                is Made.Ready -> made.search
            }

        var heuristic = false
        val options =
            (1..3).map { stays ->
                if (stays > search.nights) return@map StayOption(stays, unavailable = "tooFewNights")
                val (sequence, coarse) = search.best(stays)
                heuristic = heuristic || coarse
                if (sequence != null) {
                    StayOption(stays, plan = search.describe(sequence))
                } else {
                    val tooShort = search.minNights.any { it > 1 } && search.best(stays, checkingMinNights = false).first != null
                    val reason =
                        when {
                            tooShort -> "minNights"
                            search.booked.any { it != null } -> "bookings"
                            else -> "tooFewBases"
                        }
                    StayOption(stays, unavailable = reason)
                }
            }
        val suggested = suggestion(options)
        val best = suggested?.let { pick -> options.first { it.stays == pick.stays }.plan }
        val ranked =
            options.map { option ->
                if (best == null || option.stays == suggested.stays) {
                    option
                } else {
                    option.copy(behind = option.plan?.let { behind(it, best) })
                }
            }
        val ruledOut =
            search.candidates.indices
                .filter { search.minNights[it] > search.nights }
                .map { StayRuledOut(search.candidates[it].id, "minNights", search.minNights[it]) }
        return StayResult(
            status = "ok",
            method = if (heuristic) "heuristic" else "exact",
            limits = limits,
            weights = input.weights,
            priceScored = search.priceNote == null,
            priceNote = search.priceNote,
            derivedBases = search.derived,
            options = ranked,
            suggested = suggested,
            ruledOut = ruledOut.ifEmpty { null },
        )
    }

    private fun behind(
        plan: StayPlan,
        best: StayPlan,
    ): List<String> =
        listOfNotNull(
            "moreTravel".takeIf {
                plan.travel.knownMinutes + plan.travel.estimatedMinutes > best.travel.knownMinutes + best.travel.estimatedMinutes
            },
            "moreTransfers".takeIf { plan.transfers > best.transfers },
            "moreUnknownLegs".takeIf { plan.travel.unknownLegs > best.travel.unknownLegs },
            "moreLeftOut".takeIf { plan.score.leftOut > best.score.leftOut },
            "moreLongJourneys".takeIf { plan.longJourneys > best.longJourneys },
            "moreWaiting".takeIf { plan.waitingMinutes > best.waitingMinutes },
            "dearer".takeIf { plan.score.price > best.score.price },
        ).ifEmpty { listOf("moreStays") }

    private fun suggestion(options: List<StayOption>): StaySuggestion? {
        val ranked =
            options
                .mapNotNull { option -> option.plan?.let { option.stays to it } }
                .sortedWith(compareBy<Pair<Int, StayPlan>>({ it.second.score.total }, { it.first }))
        val (stays, plan) = ranked.firstOrNull() ?: return null
        val next = ranked.getOrNull(1)?.second ?: return StaySuggestion(stays, listOf("onlyPossible"))
        val reasons = mutableListOf(if (plan.score.total < next.score.total) "lowestScore" else "tieFewerStays")
        if (plan.travel.knownMinutes + plan.travel.estimatedMinutes < next.travel.knownMinutes + next.travel.estimatedMinutes) {
            reasons.add("lessTravel")
        }
        if (plan.transfers < next.transfers) reasons.add("fewerTransfers")
        if (plan.travel.unknownLegs < next.travel.unknownLegs) reasons.add("fewerUnknownLegs")
        if (plan.score.leftOut < next.score.leftOut) reasons.add("fewerLeftOut")
        if (plan.longJourneys < next.longJourneys) reasons.add("fewerLongJourneys")
        if (plan.waitingMinutes < next.waitingMinutes) reasons.add("lessWaiting")
        if (plan.score.price < next.score.price) reasons.add("cheaper")
        return StaySuggestion(stays, reasons)
    }

    // Reading

    private sealed interface Made {
        class Ready(
            val search: Search,
        ) : Made

        class Refused(
            val reason: String,
        ) : Made
    }

    /** A point for telling places at the same spot apart: longitude 180 is −180, and at a pole every longitude is one point. */
    private data class Coordinate(
        val lat: Double,
        val lng: Double,
    ) {
        companion object {
            fun of(
                lat: Double,
                lng: Double,
            ): Coordinate {
                val east =
                    when {
                        abs(lat) == 90.0 -> 0.0
                        lng == 180.0 -> -180.0
                        else -> lng
                    }
                // −0.0 and 0.0 are one spot (a data class tells them apart).
                return Coordinate(lat + 0.0, east + 0.0)
            }
        }
    }

    /** A base before it has its place in the sorted list: [key] is the id the travel table knows it by. */
    private data class Point(
        val id: String,
        val key: String,
        val at: Coordinate,
        val price: StayPrice?,
        /** The added place to stay; null for one a booking or a plan gave. */
        val base: StayBase? = null,
    )

    private fun validPoint(
        lat: Double,
        lng: Double,
    ): Boolean = lat.isFinite() && lng.isFinite() && abs(lat) <= 90 && abs(lng) <= 180

    private fun validPrice(price: StayPrice?): Boolean =
        price == null || (price.minor in 0..MAX_MINOR && price.currency.length == 3 && price.currency.all { it in 'A'..'Z' })

    private fun make(
        input: StayInput,
        limits: StayLimits,
    ): Made {
        val weights = input.weights
        val invalid = Made.Refused("invalidInput")
        if (input.days.size < 2) return Made.Refused("tooFewDays")
        if (input.days.size > limits.maxNights + 1) return Made.Refused("tooLarge")
        val numbers = mutableListOf<Int>()
        for (date in input.days) {
            val day = CivilDate.day(date) ?: return invalid
            if (numbers.isNotEmpty() && day != numbers.last() + 1) return Made.Refused("daysNotConsecutive")
            numbers.add(day)
        }
        val nights = numbers.size - 1
        if (input.places.isEmpty()) return Made.Refused("noPlaces")
        if (input.places.size > limits.maxPlaces ||
            input.bases.size > limits.maxBases ||
            input.bookings.size > limits.maxBookings ||
            input.travel.size > 20_000
        ) {
            return Made.Refused("tooLarge")
        }
        val minutes = 0..MAX_MINUTES
        val rate = weights.minorPerMinute
        if (weights.unknownLegMinutes !in minutes ||
            weights.transferMinutes !in minutes ||
            weights.leftOutMinutes !in minutes ||
            (rate != null && rate !in 1..MAX_MINOR) ||
            limits.dayVisitMinutes !in 1..1440
        ) {
            return invalid
        }

        if (input.maxLegMinutes != null && input.maxLegMinutes !in 1..MAX_MINUTES) return invalid

        fun validClock(text: String?) = text == null || clock(text) != null

        val placeIds = mutableSetOf<String>()
        for (place in input.places) {
            if (place.id.isEmpty() ||
                !placeIds.add(place.id) ||
                !validPoint(place.lat, place.lng) ||
                place.visitMinutes !in 0..1440 ||
                place.priority !in 1..3 ||
                (place.fixedDay != null && CivilDate.day(place.fixedDay) == null) ||
                !validClock(place.opens) ||
                !validClock(place.closes)
            ) {
                return invalid
            }
        }
        val baseIds = mutableSetOf<String>()
        for (base in input.bases) {
            if (base.id.isEmpty() ||
                base.id in placeIds ||
                !baseIds.add(base.id) ||
                !validPoint(base.lat, base.lng) ||
                !validPrice(base.price) ||
                !validClock(base.checkIn) ||
                !validClock(base.checkOut) ||
                (base.minNights != null && base.minNights !in 1..limits.maxNights)
            ) {
                return invalid
            }
        }

        val points = input.bases.map { Point(it.id, it.id, Coordinate.of(it.lat, it.lng), it.price, it) }.toMutableList()
        val bookedIds = arrayOfNulls<String>(nights)
        val bookedPrice = arrayOfNulls<StayPrice>(nights)
        for (booking in input.bookings) {
            val from = CivilDate.day(booking.checkIn)
            val to = CivilDate.day(booking.checkOut)
            if (booking.id.isEmpty() ||
                booking.id in placeIds ||
                !validPoint(booking.lat, booking.lng) ||
                !validPrice(booking.price) ||
                from == null ||
                to == null ||
                to <= from
            ) {
                return invalid
            }
            val start = max(0, from - numbers[0])
            val end = min(nights, to - numbers[0])
            if (start >= end) continue
            val at = Coordinate.of(booking.lat, booking.lng)
            val same = points.firstOrNull { it.id == booking.id }
            if (same == null) {
                points.add(Point(booking.id, booking.id, at, null))
            } else if (same.at != at) {
                return invalid
            }
            for (night in start until end) {
                if (bookedIds[night] != null) return Made.Refused("conflictingBookings")
                bookedIds[night] = booking.id
                bookedPrice[night] = booking.price
            }
        }

        val derived = input.bases.isEmpty() && bookedIds.any { it == null }
        if (derived) {
            val seen = points.map { it.at }.toMutableSet()
            for (place in input.places.sortedWith(compareBy(codePointOrder) { it.id })) {
                val at = Coordinate.of(place.lat, place.lng)
                if (!seen.add(at)) continue
                val id = "near:${place.id}"
                if (id in placeIds || points.any { it.id == id }) return invalid
                points.add(Point(id, place.id, at, null))
            }
        }
        points.sortWith(compareBy(codePointOrder) { it.id })

        val ordered =
            input.places.sortedWith(
                compareBy<StayPlace>({ it.fixedDay == null }, { -it.priority }, { -it.visitMinutes }).thenBy(codePointOrder) { it.id },
            )
        val visits =
            ordered.map { place ->
                val fixed = place.fixedDay?.let { numbers.indexOf(CivilDate.day(it)) }
                val open = place.opens?.let(::clock)
                val close = place.closes?.let(::clock)
                val window =
                    if (open == null || close == null) {
                        null
                    } else if (close > open) {
                        close - open
                    } else {
                        close - open + 1440
                    }
                Visit(place.id, place.visitMinutes, place.priority, fixed, window)
            }

        val keys = points.map { it.key } + visits.map { it.id }
        val coordinates = points.map { it.at } + ordered.map { Coordinate.of(it.lat, it.lng) }
        // Points at one spot share their travel times: `spots` holds the first point there.
        val spots = coordinates.map { coordinates.indexOf(it) }
        val spotOf = HashMap<String, Int>()
        keys.forEachIndexed { index, key -> spotOf[key] = spots[index] }
        points.forEachIndexed { index, point -> spotOf[point.id] = spots[index] }

        val table = HashMap<Pair<Int, Int>, Pair<Int, Boolean>>()
        for (leg in input.travel) {
            if (leg.kind == "missing") continue
            val time = leg.minutes
            if ((leg.kind != "known" && leg.kind != "estimated") || time == null || time !in minutes) return invalid
            val pair = (spotOf[leg.from] ?: continue) to (spotOf[leg.to] ?: continue)
            val estimate = leg.kind == "estimated"
            // Given twice: a known time beats an estimate, then the longer one, whatever the order.
            val have = table[pair]
            if (have != null) {
                val better = if (have.second != estimate) have.second else time > have.first
                if (!better) continue
            }
            table[pair] = time to estimate
        }

        val size = keys.size
        val times = IntArray(size * size) { -1 }
        val estimated = BooleanArray(size * size)
        var anyFromTable = false
        var anyApart = false
        for (a in 0 until size) {
            for (b in 0 until size) {
                if (spots[a] == spots[b]) {
                    times[a * size + b] = 0
                    continue
                }
                val candidateToPlace = (a < points.size) != (b < points.size)
                if (candidateToPlace) anyApart = true
                val entry = table[spots[a] to spots[b]] ?: continue
                times[a * size + b] = entry.first
                estimated[a * size + b] = entry.second
                if (candidateToPlace) anyFromTable = true
            }
        }
        if (anyApart && !anyFromTable) return Made.Refused("noTravelTimes")

        val candidates = points.map { Candidate(it.id, it.price) }
        val booked = bookedIds.map { id -> id?.let { candidates.indexOfFirst { candidate -> candidate.id == it } } }
        val priceNote =
            when {
                rate == null -> "noWeight"
                booked.none { it == null } -> null
                candidates.any { it.price == null } -> "unpriced"
                candidates.mapNotNull { it.price?.currency }.toSet().size > 1 -> "mixedCurrencies"
                else -> null
            }
        return Made.Ready(
            Search(
                limits,
                weights,
                input.days,
                candidates,
                visits,
                booked,
                bookedPrice.toList(),
                times,
                estimated,
                derived,
                priceNote,
                minNights = points.map { it.base?.minNights ?: 0 },
                checkIns = points.map { it.base?.checkIn?.let(::clock) },
                checkOuts = points.map { it.base?.checkOut?.let(::clock) },
                longest = input.maxLegMinutes,
            ),
        )
    }

    private class Candidate(
        val id: String,
        val price: StayPrice?,
    )

    private class Visit(
        val id: String,
        val minutes: Int,
        val priority: Int,
        /** The day index it must be on; -1 when that day isn't in the trip. */
        val fixed: Int?,
        /** How long the place is open; null when both hours weren't typed. */
        val window: Int?,
    )

    /** One night-by-night choice of base, placed and costed. */
    private class Evaluation(
        val score: StayScore,
        val travel: StayTravel,
        val transfers: Int,
        /** Per day, visit indices in order. */
        val days: List<List<Int>>,
        val leftOut: List<Pair<Int, String>>,
        val longJourneys: Int,
        val waitingMinutes: Long,
    )

    private class Spot(
        val delta: Long,
        val load: Int,
        val day: Int,
        val at: Int,
    )

    /** The order of two complete sequences: score, unknown legs, travel, longest stay, then base ids. */
    private class Rank(
        val total: Long,
        val unknown: Int,
        val travel: Long,
        val longest: Int,
        val sequence: IntArray,
    ) : Comparable<Rank> {
        override fun compareTo(other: Rank): Int {
            var order = total.compareTo(other.total)
            if (order == 0) order = unknown.compareTo(other.unknown)
            if (order == 0) order = travel.compareTo(other.travel)
            if (order == 0) order = longest.compareTo(other.longest)
            var night = 0
            // Candidates are sorted by id, so comparing indices compares ids.
            while (order == 0 && night < sequence.size) {
                order = sequence[night].compareTo(other.sequence[night])
                night++
            }
            return order
        }
    }

    /** The input as integers: points (candidates then places), a matrix of travel times and the nights. */
    private class Search(
        val limits: StayLimits,
        val weights: StayWeights,
        val dates: List<String>,
        /** Sorted by id. */
        val candidates: List<Candidate>,
        /** In the order they are placed. */
        val visits: List<Visit>,
        /** Per night: the booked candidate, and its price. */
        val booked: List<Int?>,
        val bookedPrice: List<StayPrice?>,
        /** `from * size + to` over candidates then places; -1 is unknown. */
        val times: IntArray,
        val estimated: BooleanArray,
        val derived: Boolean,
        val priceNote: String?,
        /** By candidate; 0 when not typed. */
        val minNights: List<Int>,
        val checkIns: List<Int?>,
        val checkOuts: List<Int?>,
        val longest: Int?,
    ) {
        val nights: Int = dates.size - 1
        val size: Int = candidates.size + visits.size

        /** A leg's cost in score minutes. */
        private fun cost(
            from: Int,
            to: Int,
        ): Int {
            val minutes = times[from * size + to]
            return if (minutes < 0) weights.unknownLegMinutes else minutes + (if (tooLong(minutes)) LONG_LEG_MINUTES else 0)
        }

        private fun tooLong(minutes: Int): Boolean = longest != null && minutes > longest

        private fun evaluate(sequence: IntArray): Evaluation {
            val days = List(dates.size) { mutableListOf<Int>() }
            val load = IntArray(dates.size)
            val leftOut = mutableListOf<Pair<Int, String>>()
            var leftOutScore = 0L
            val base = IntArray(dates.size) { sequence[min(it, nights - 1)] }
            visits.forEachIndexed { index, visit ->
                val point = candidates.size + index
                val reason =
                    when {
                        visit.fixed == -1 -> "outsideTrip"
                        visit.minutes > limits.dayVisitMinutes -> "tooLong"
                        visit.window != null && visit.minutes > visit.window -> "openingHours"
                        else -> "noRoom"
                    }
                var best: Spot? = null
                if (reason == "noRoom") {
                    for (day in dates.indices) {
                        if (visit.fixed != null && visit.fixed != day) continue
                        if (load[day] + visit.minutes > limits.dayVisitMinutes) continue
                        val stops = days[day]
                        for (at in 0..stops.size) {
                            val before = if (at == 0) base[day] else candidates.size + stops[at - 1]
                            val after = if (at == stops.size) base[day] else candidates.size + stops[at]
                            var delta = cost(before, point).toLong() + cost(point, after)
                            if (stops.isNotEmpty()) delta -= cost(before, after)
                            val held = best
                            if (held == null || delta < held.delta || (delta == held.delta && load[day] < held.load)) {
                                best = Spot(delta, load[day], day, at)
                            }
                        }
                    }
                }
                val spot = best
                if (spot == null) {
                    leftOut.add(index to reason)
                    leftOutScore += weights.leftOutMinutes.toLong() * visit.priority
                } else {
                    days[spot.day].add(spot.at, index)
                    load[spot.day] += visit.minutes
                }
            }

            var known = 0L
            var estimate = 0L
            var unknown = 0
            var longJourneys = 0
            var waiting = 0L

            fun add(
                from: Int,
                to: Int,
            ) {
                val minutes = times[from * size + to]
                if (tooLong(minutes)) longJourneys++
                when {
                    minutes < 0 -> unknown++
                    estimated[from * size + to] -> estimate += minutes
                    else -> known += minutes
                }
            }
            var transfers = 0
            var scoredPrice = 0L
            for (night in 0 until nights) {
                if (night > 0 && sequence[night] != sequence[night - 1]) {
                    transfers++
                    add(sequence[night - 1], sequence[night])
                    val out = checkOuts[sequence[night - 1]]
                    val into = checkIns[sequence[night]]
                    if (out != null && into != null) {
                        val journey = max(times[sequence[night - 1] * size + sequence[night]], 0)
                        waiting += max(into - out - journey, 0)
                    }
                }
                if (booked[night] == null && priceNote == null) scoredPrice += candidates[sequence[night]].price?.minor ?: 0L
            }
            days.forEachIndexed { day, stops ->
                if (stops.isEmpty()) return@forEachIndexed
                var from = base[day]
                for (stop in stops) {
                    add(from, candidates.size + stop)
                    from = candidates.size + stop
                }
                add(from, base[day])
            }
            val travel = known + estimate
            val unknownScore = unknown.toLong() * weights.unknownLegMinutes
            val transferScore = transfers.toLong() * weights.transferMinutes
            val rate = weights.minorPerMinute
            val price = if (priceNote == null && rate != null) scoredPrice / rate else 0L
            val score =
                StayScore(
                    total =
                        travel + unknownScore + transferScore + leftOutScore + price +
                            longJourneys.toLong() * LONG_LEG_MINUTES + waiting / WAITING_DIVISOR,
                    travel = travel,
                    unknown = unknownScore,
                    transfers = transferScore,
                    leftOut = leftOutScore,
                    price = price,
                    longLegs = longJourneys.toLong() * LONG_LEG_MINUTES,
                    waiting = waiting / WAITING_DIVISOR,
                )
            return Evaluation(score, StayTravel(known, estimate, unknown), transfers, days, leftOut, longJourneys, waiting)
        }

        /** The best sequence with exactly [stays] runs of one base, if any can be made, and whether the search was cut down. */
        fun best(
            stays: Int,
            checkingMinNights: Boolean = true,
        ): Pair<IntArray?, Boolean> {
            var pool = candidates.indices.toList()
            var boundaries = (1 until nights).toList()
            var heuristic = false
            if (bound(boundaries.size, pool.size, stays) > limits.searchLimit) {
                heuristic = true
                pool = shortlist()
                var step = 1
                while (bound(boundaries.size, pool.size, stays) > limits.searchLimit && step < nights) {
                    step++
                    boundaries = (1 until nights).filter { it % step == 0 || booked[it] != booked[it - 1] }
                }
            }

            var best: Rank? = null
            val sequence = IntArray(nights)

            fun consider() {
                val result = evaluate(sequence)
                var longest = 0
                var run = 0
                for (night in 0 until nights) {
                    run = if (night > 0 && sequence[night] == sequence[night - 1]) run + 1 else 1
                    longest = max(longest, run)
                }
                val rank = Rank(result.score.total, result.travel.unknownLegs, result.score.travel, longest, sequence)
                val held = best
                if (held == null || rank < held) {
                    best = Rank(rank.total, rank.unknown, rank.travel, rank.longest, sequence.copyOf())
                }
            }

            fun fill(
                block: Int,
                start: Int,
                previous: Int,
                nextBoundary: Int,
            ) {
                val last = block == stays - 1
                val ends = if (last) listOf(nights) else boundaries.drop(nextBoundary)
                ends.forEachIndexed { offset, end ->
                    for (base in pool) {
                        if (base == previous || (start until end).any { booked[it] != null && booked[it] != base }) continue
                        if (checkingMinNights && end - start < minNights[base]) continue
                        sequence.fill(base, start, end)
                        if (last) consider() else fill(block + 1, end, base, nextBoundary + offset + 1)
                    }
                }
            }
            fill(0, 0, -1, 0)
            return best?.sequence to heuristic
        }

        /** An upper bound on the sequences: choices of boundaries × bases per stay, capped just past the limit. */
        private fun bound(
            boundaries: Int,
            bases: Int,
            stays: Int,
        ): Long {
            val cap = limits.searchLimit + 1L
            var choices = 1L
            for (index in 0 until stays - 1) choices = choices * max(boundaries - index, 0) / (index + 1)
            var total = min(choices, cap)
            for (index in 0 until stays) total = min(total * (if (index == 0) bases else max(bases - 1, 0)), cap)
            return total
        }

        /**
         * Every booked base, and `shortlist` others: each in turn the one that most shortens the priority-weighted time
         * from the nearest kept base to every place (ties to the first id).
         */
        private fun shortlist(): List<Int> {
            val kept = booked.filterNotNull().toSortedSet()
            val nearest = LongArray(visits.size) { MAX_MINUTES * 2L }

            fun keep(base: Int) {
                for (index in visits.indices) nearest[index] = min(nearest[index], cost(base, candidates.size + index).toLong())
            }
            kept.forEach(::keep)
            repeat(limits.shortlist) {
                var pick = -1
                var pickTotal = 0L
                var pickAlone = 0L
                for (base in candidates.indices) {
                    if (base in kept) continue
                    var total = 0L
                    var alone = 0L
                    for (index in visits.indices) {
                        val time = cost(base, candidates.size + index).toLong()
                        total += visits[index].priority * min(nearest[index], time)
                        alone += visits[index].priority * time
                    }
                    if (pick < 0 || total < pickTotal || (total == pickTotal && alone < pickAlone)) {
                        pick = base
                        pickTotal = total
                        pickAlone = alone
                    }
                }
                if (pick >= 0) {
                    kept.add(pick)
                    keep(pick)
                }
            }
            return kept.toList()
        }

        /** The winner, described. */
        fun describe(sequence: IntArray): StayPlan {
            val result = evaluate(sequence)
            val names = candidates.map { it.id } + visits.map { it.id }
            val missing = linkedSetOf<Pair<Int, Int>>()

            fun note(
                from: Int,
                to: Int,
            ) {
                if (times[from * size + to] < 0) missing.add(from to to)
            }

            val stays = mutableListOf<StayBlock>()
            var night = 0
            while (night < nights) {
                val base = sequence[night]
                var end = night
                while (end < nights && sequence[end] == base) end++
                if (night > 0) note(sequence[night - 1], base)
                val dayEnd = if (end == nights) dates.size else end
                val days =
                    (night until dayEnd).map { day ->
                        var from = base
                        for (stop in result.days[day]) {
                            note(from, candidates.size + stop)
                            from = candidates.size + stop
                        }
                        if (result.days[day].isNotEmpty()) note(from, base)
                        StayDay(dates[day], result.days[day].map { visits[it].id })
                    }
                val bookedNights = (night until end).count { booked[it] != null }
                stays.add(StayBlock(candidates[base].id, dates[night], end - night, bookedNights, days))
                night = end
            }

            val totals = sortedMapOf<String, StayTotal>()
            var unpriced = 0
            for (at in 0 until nights) {
                val price = if (booked[at] == null) candidates[sequence[at]].price else bookedPrice[at]
                if (price == null) {
                    unpriced++
                    continue
                }
                val total = totals[price.currency] ?: StayTotal(price.currency, 0, 0)
                totals[price.currency] = total.copy(minor = total.minor + price.minor, nights = total.nights + 1)
            }

            val leftOut = result.leftOut.map { StayLeftOut(visits[it.first].id, it.second) }.sortedWith(compareBy(codePointOrder) { it.id })
            val flags =
                listOfNotNull(
                    "estimatedTimes".takeIf { result.travel.estimatedMinutes > 0 },
                    "unknownTimes".takeIf { result.travel.unknownLegs > 0 },
                    "placesLeftOut".takeIf { leftOut.isNotEmpty() },
                    "unpricedNights".takeIf { unpriced > 0 },
                    "mixedCurrencies".takeIf { totals.size > 1 },
                )
            return StayPlan(
                score = result.score,
                travel = result.travel,
                missing =
                    missing
                        .map {
                            StayPair(names[it.first], names[it.second])
                        }.sortedWith(compareBy<StayPair, String>(codePointOrder) { it.from }.thenBy(codePointOrder) { it.to }),
                transfers = result.transfers,
                cost = StayCost(totals.values.toList(), unpriced),
                stays = stays,
                leftOut = leftOut,
                flags = flags,
                longJourneys = result.longJourneys,
                waitingMinutes = result.waitingMinutes,
                notChecked = notChecked(sequence),
            )
        }

        private fun notChecked(sequence: IntArray): List<String> =
            listOfNotNull(
                "openingHours".takeIf { visits.any { it.window == null } },
                "minNights".takeIf { (0 until nights).any { booked[it] == null && minNights[sequence[it]] == 0 } },
                "checkTimes".takeIf {
                    (1 until nights).any {
                        sequence[it] != sequence[it - 1] && (checkOuts[sequence[it - 1]] == null || checkIns[sequence[it]] == null)
                    }
                },
                "longJourney".takeIf { longest == null },
            )
    }
}
