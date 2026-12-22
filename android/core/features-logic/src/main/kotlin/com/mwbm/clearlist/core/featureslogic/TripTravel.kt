package com.mwbm.clearlist.core.featureslogic

// Two things the trip hub says about getting there (ClearList V2 G1): a move between stops with no travel plan, and an
// arrival before check-in. Only from days, places and times the trip already holds: nothing is guessed, and a missing one
// says nothing. iOS UtilitiesTripTravel.swift, on ios/ClearlistTests/TripTravelVectors.json. Pure.

public data class TripTravelStop(
    val name: String,
    val place: String? = null,
    val first: String? = null,
    val last: String? = null,
)

public data class TripTravelPlan(
    val id: String,
    val name: String,
    /** What the booking's confirmation called it ([BookingFacts.type]), when one is kept. */
    val kind: String? = null,
    val day: String? = null,
    /** Seconds since 1970, as [end]. */
    val start: Long? = null,
    val endDay: String? = null,
    val end: Long? = null,
    val cancelled: Boolean = false,
)

public data class TripTravelInput(
    /** Today in the trip's zone. */
    val today: String,
    val stops: List<TripTravelStop>,
    val plans: List<TripTravelPlan>,
)

public data class TripTravelLeg(
    val from: String,
    val to: String,
    val day: String,
)

public data class TripEarlyArrival(
    val arrivalID: String,
    val arrivalName: String,
    val stayID: String,
    val stayName: String,
    val day: String,
    val arrival: Long,
    val checkIn: Long,
)

public data class TripTravelResult(
    val legs: List<TripTravelLeg>,
    val early: List<TripEarlyArrival>,
)

public object TripTravel {
    private const val LIMIT = 3
    private val JOURNEY_KINDS = setOf("flight", "train", "coach", "ferry")
    private val JOURNEY_WORDS =
        setOf("flight", "flights", "fly", "train", "rail", "eurostar", "coach", "bus", "ferry", "drive", "driving", "transfer", "taxi")
    private val STAY_WORDS = setOf("hotel", "hostel", "airbnb", "resort", "lodge", "motel", "apartment")

    public fun isJourney(plan: TripTravelPlan): Boolean {
        if (plan.kind in JOURNEY_KINDS) return true
        if (plan.kind == "hotel" || isCheck(plan.name)) return false
        return plan.name.contains('→') || words(plan.name).any { it in JOURNEY_WORDS }
    }

    public fun isStay(plan: TripTravelPlan): Boolean {
        if (plan.name.startsWith(StayPlanNames.CHECK_OUT)) return false
        if (plan.name.startsWith(StayPlanNames.CHECK_IN) || plan.kind == "hotel") return true
        return !isJourney(plan) && words(plan.name).any { it in STAY_WORDS }
    }

    private fun isCheck(name: String): Boolean = name.startsWith(StayPlanNames.CHECK_IN) || name.startsWith(StayPlanNames.CHECK_OUT)

    /** The runs of letters and digits, lower case (iOS `InboxChecks.words`). */
    private fun words(text: String): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var index = 0
        val lower = text.lowercase()
        while (index < lower.length) {
            val point = lower.codePointAt(index)
            index += Character.charCount(point)
            if (Character.isLetterOrDigit(point)) {
                current.appendCodePoint(point)
            } else if (current.isNotEmpty()) {
                out += current.toString()
                current.clear()
            }
        }
        if (current.isNotEmpty()) out += current.toString()
        return out
    }

    public fun make(input: TripTravelInput): TripTravelResult {
        val live = input.plans.filter { !it.cancelled }
        val journeys = live.filter(::isJourney)

        val stops =
            input.stops
                .filter { it.first != null }
                .sortedWith(compareBy<TripTravelStop> { it.first }.thenBy { it.name })
        val legs =
            stops.zipWithNext().mapNotNull { (a, b) ->
                val from = key(a.place) ?: return@mapNotNull null
                val to = key(b.place) ?: return@mapNotNull null
                val left = a.last ?: return@mapNotNull null
                val arrive = b.first ?: return@mapNotNull null
                if (from == to || left > arrive || arrive < input.today) return@mapNotNull null
                val covered = journeys.any { plan -> listOfNotNull(plan.day, plan.endDay).any { it >= left && it <= arrive } }
                if (covered) null else TripTravelLeg(a.name, b.name, arrive)
            }

        val stays = live.filter(::isStay)
        val early =
            journeys
                .mapNotNull { journey ->
                    val arrival = journey.end ?: return@mapNotNull null
                    val day = journey.endDay ?: journey.day ?: return@mapNotNull null
                    if (day < input.today) return@mapNotNull null
                    val stay =
                        stays
                            .filter { it.day == day && it.id != journey.id }
                            .minByOrNull { it.start ?: Long.MAX_VALUE } ?: return@mapNotNull null
                    val checkIn = stay.start ?: return@mapNotNull null
                    if (arrival >= checkIn) return@mapNotNull null
                    TripEarlyArrival(journey.id, journey.name, stay.id, stay.name, day, arrival, checkIn)
                }.sortedWith(compareBy<TripEarlyArrival> { it.arrival }.thenBy { it.arrivalID })

        return TripTravelResult(legs.take(LIMIT), early.take(LIMIT))
    }

    private fun key(place: String?): String? = place?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
}
