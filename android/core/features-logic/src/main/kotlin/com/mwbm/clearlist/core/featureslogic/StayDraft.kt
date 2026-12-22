package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.LocalDay
import kotlin.math.abs
import kotlin.math.roundToLong

// The choice of where to stay while it is being worked out (V2 P7-2; ARCHITECTURE.md A11): what is stored, what
// StayPlanner is given, and what accepting it writes. iOS UtilitiesStayDraft.swift, with the same bytes and answers on
// ios/ClearlistTests/StayDraftVectors.json. Pure. The draft holds only what a person chose or typed. Days, places, bookings
// and the time a visit takes are read from the trip each time, so they can't go stale here. Travel times are stored only
// when someone typed them; an estimate or a missing one never is.

/** The names a stay's two plans have. A stay is read back by them. */
public object StayPlanNames {
    public const val CHECK_IN: String = "Check in: "
    public const val CHECK_OUT: String = "Check out: "
}

public data class StayDraft(
    /** Lower-case UUID. The accepted plans' ids are made from it, so accepting twice, or on two phones, makes one set. */
    val id: String,
    val activities: List<Activity> = emptyList(),
    val bases: List<Base> = emptyList(),
    val legs: List<Leg> = emptyList(),
    val stays: List<Stay> = emptyList(),
    /** How many minutes of visits fit in a day; null is the planner's own. */
    val dayMinutes: Int? = null,
    /** How people travel, a [TravelMode] word; null when not said. */
    val mode: String? = null,
    /** The longest comfortable walk or journey, in minutes. */
    val longest: Int? = null,
) {
    /** A plan of the trip to plan around. */
    public data class Activity(
        /** The plan's id, lower case. */
        val item: String,
        /** It must be on this day. The plan's own day, if it has one, wins. */
        val day: String? = null,
        /** How long to allow; null uses the plan's length. */
        val minutes: Int? = null,
        /** 1 (if there's time) to 3 (must see); null reads as 2. */
        val priority: Int? = null,
        /** Opening hours the person typed, "HH:MM", the same every day. */
        val opens: String? = null,
        val closes: String? = null,
    )

    /** A place to stay the person added. */
    public data class Base(
        val id: String,
        val name: String,
        val lat: Double,
        val lng: Double,
        val address: String? = null,
        val zone: String? = null,
        /** A night's price, as the person typed it. */
        val price: StayPrice? = null,
        /** "HH:MM", as the person typed them. */
        val checkIn: String? = null,
        val checkOut: String? = null,
        val minNights: Int? = null,
    )

    /** A travel time the person typed. */
    public data class Leg(
        val from: String,
        val to: String,
        val minutes: Int,
    )

    /** Nights chosen at a base. */
    public data class Stay(
        val base: String,
        val from: String,
        val nights: Int,
    )

    public sealed interface Reading {
        public data object None : Reading

        public data class Draft(
            val draft: StayDraft,
        ) : Reading

        /** A newer app wrote it: show nothing of it and don't write over it. */
        public data object Newer : Reading

        /** Not a draft. It may be replaced. */
        public data object Damaged : Reading
    }

    /**
     * What is stored, or null when it isn't valid or is too long. A point is whole millionths of a degree, so that both
     * platforms write the same bytes.
     */
    val text: String?
        get() {
            if (!isValid) return null
            val json =
                RecipeJson.obj(
                    "v" to RecipeJson.int(VERSION),
                    "id" to RecipeJson.Str(id),
                    "dayMinutes" to dayMinutes?.let(RecipeJson::int),
                    "longest" to longest?.let(RecipeJson::int),
                    "mode" to RecipeJson.string(mode),
                    "activities" to
                        array(activities) {
                            RecipeJson.obj(
                                "item" to RecipeJson.Str(it.item),
                                "day" to RecipeJson.string(it.day),
                                "minutes" to it.minutes?.let(RecipeJson::int),
                                "priority" to it.priority?.let(RecipeJson::int),
                                "opens" to RecipeJson.string(it.opens),
                                "closes" to RecipeJson.string(it.closes),
                            )
                        },
                    "bases" to
                        array(bases) {
                            RecipeJson.obj(
                                "id" to RecipeJson.Str(it.id),
                                "name" to RecipeJson.Str(it.name),
                                "address" to RecipeJson.string(it.address),
                                "lat6" to micro(it.lat),
                                "lng6" to micro(it.lng),
                                "zone" to RecipeJson.string(it.zone),
                                "price" to it.price?.let { price -> RecipeJson.Num(price.minor.toString()) },
                                "currency" to RecipeJson.string(it.price?.currency),
                                "checkIn" to RecipeJson.string(it.checkIn),
                                "checkOut" to RecipeJson.string(it.checkOut),
                                "minNights" to it.minNights?.let(RecipeJson::int),
                            )
                        },
                    "legs" to
                        array(legs) {
                            RecipeJson.obj(
                                "from" to RecipeJson.Str(it.from),
                                "to" to RecipeJson.Str(it.to),
                                "minutes" to RecipeJson.int(it.minutes),
                            )
                        },
                    "stays" to
                        array(stays) {
                            RecipeJson.obj(
                                "base" to RecipeJson.Str(it.base),
                                "from" to RecipeJson.Str(it.from),
                                "nights" to RecipeJson.int(it.nights),
                            )
                        },
                )
            return json.text.takeIf { it.codePointCount(0, it.length) <= MAX_LENGTH }
        }

    val isValid: Boolean
        get() =
            id.isNotEmpty() &&
                activities.size <= MAX_ACTIVITIES &&
                distinct(activities.map { it.item }) &&
                activities.all { isDay(it.day) && (it.minutes ?: 0) in 0..1440 && (it.priority ?: 1) in 1..3 } &&
                activities.all { isClock(it.opens) && isClock(it.closes) } &&
                bases.all { isClock(it.checkIn) && isClock(it.checkOut) && (it.minNights ?: 1) in 1..StayLimits().maxNights } &&
                (mode == null || TravelMode.fromRaw(mode) != null) &&
                (longest ?: 1) in 1..1440 &&
                bases.size <= MAX_BASES &&
                distinct(bases.map { it.id }) &&
                bases.all { it.name.isNotEmpty() && isPoint(it.lat, it.lng) && isPrice(it.price) } &&
                legs.size <= MAX_LEGS &&
                legs.all { it.from != it.to && it.minutes in 0..StayPlanner.MAX_MINUTES } &&
                stays.size <= MAX_STAYS &&
                stays.map { it.base }.toSet().size <= MAX_CHOSEN_BASES &&
                stays.all { isDay(it.from) && it.nights in 1..StayLimits().maxNights } &&
                (dayMinutes ?: 1) in 1..1440

    /**
     * Guesses from straight-line distances between every two of the bases, the chosen activities and the stays already
     * booked that have a point.
     */
    public fun estimates(trip: StayTrip): List<StayLeg> {
        val chosen = activities.map { it.item }.toSet()
        val points = bases.map { it.id to TravelPoint(it.lat, it.lng) }.toMutableList()
        for (plan in trip.plans) {
            if (plan.id in chosen && !plan.cancelled && plan.lat != null && plan.lng != null) {
                points += plan.id to TravelPoint(plan.lat, plan.lng)
            }
        }
        for (stay in booked(trip)) {
            if (stay.lat != null && stay.lng != null) points += stay.id to TravelPoint(stay.lat, stay.lng)
        }
        return points.flatMap { (from, at) ->
            points.filter { it.first != from }.map { (to, there) ->
                StayLeg(from, to, StayPlanner.estimatedMinutes(BookingPlans.meters(at, there), mode), "estimated")
            }
        }
    }

    /**
     * What to give [StayPlanner]. [estimates] are travel times the app worked out (kind "estimated"). One the person typed
     * holds both ways unless the other way was typed too, and always wins; a pair in neither stays unknown.
     */
    public fun setup(
        trip: StayTrip,
        estimates: List<StayLeg> = emptyList(),
    ): StaySetup {
        val plans = trip.plans.asReversed().associateBy { it.id }
        val places = mutableListOf<StayPlace>()
        val assumed = mutableListOf<String>()
        val gone = mutableListOf<String>()
        val unplaced = mutableListOf<String>()
        for (activity in activities) {
            val plan = plans[activity.item]
            if (plan == null || plan.cancelled) {
                gone += activity.item
                continue
            }
            if (plan.lat == null || plan.lng == null) {
                unplaced += activity.item
                continue
            }
            val minutes = activity.minutes ?: plan.minutes
            if (minutes == null) assumed += activity.item
            places +=
                StayPlace(
                    id = plan.id,
                    lat = plan.lat,
                    lng = plan.lng,
                    visitMinutes = (minutes ?: ASSUMED_MINUTES).coerceIn(0, 1440),
                    priority = activity.priority ?: 2,
                    fixedDay = plan.day ?: activity.day,
                    opens = activity.opens,
                    closes = activity.closes,
                )
        }
        val bookings = mutableListOf<StayBooking>()
        for (stay in booked(trip)) {
            if (stay.lat != null && stay.lng != null) {
                bookings += StayBooking(stay.id, stay.lat, stay.lng, stay.checkIn, stay.checkOut)
            } else {
                unplaced += stay.id
            }
        }
        val ids = (places.map { it.id } + bases.map { it.id } + bookings.map { it.id }).toSet()
        val typed = legs.map { StayLeg(it.from, it.to, it.minutes, "known") }.toMutableList()
        val pairs = typed.map { it.from to it.to }.toMutableSet()
        for (leg in legs) if (pairs.add(leg.to to leg.from)) typed += StayLeg(leg.to, leg.from, leg.minutes, "known")
        val travel = (typed + estimates.filter { (it.from to it.to) !in pairs }).filter { it.from in ids && it.to in ids }
        val input =
            StayInput(
                days = trip.days,
                places = places,
                bases = bases.map { StayBase(it.id, it.lat, it.lng, it.price, it.checkIn, it.checkOut, it.minNights) },
                travel = travel,
                bookings = bookings,
                dayVisitMinutes = dayMinutes,
                maxLegMinutes = longest,
            )
        return StaySetup(input, assumed, gone, unplaced)
    }

    /**
     * This draft with one of the planner's options chosen: the nights that aren't booked yet. A base the planner took from
     * an activity's place becomes one the person can rename ("Near …"): no hotel is known there.
     */
    public fun choosing(
        option: StayPlan,
        trip: StayTrip,
    ): StayDraft {
        val booked = booked(trip)
        val bases = this.bases.toMutableList()
        val stays = mutableListOf<Stay>()
        for (block in option.stays) {
            val free =
                (0 until block.nights)
                    .mapNotNull { addingDays(it, block.from) }
                    .filter { night -> booked.none { it.checkIn <= night && night < it.checkOut } }
            if (free.isEmpty()) continue
            var base = block.baseId
            val source = trip.plans.firstOrNull { it.id == base.removePrefix(NEAR_PREFIX) }
            if (bases.none { it.id == base } && source?.lat != null && source.lng != null) {
                val hotel = booked.firstOrNull { it.id == base }?.hotel
                val used = bases.map { it.id }.toSet()
                base = generateSequence(1) { it + 1 }.map { "b$it" }.first { it !in used }
                bases += Base(base, hotel ?: "Near ${source.name}", source.lat, source.lng)
            }
            var run = Stay(base, free.first(), 0)
            for (night in free) {
                if (addingDays(run.nights, run.from) != night) {
                    stays += run
                    run = Stay(base, night, 0)
                }
                run = run.copy(nights = run.nights + 1)
            }
            stays += run
        }
        return copy(bases = bases, stays = stays)
    }

    /**
     * What accepting writes: a check-in and a check-out plan per chosen stay, and a day for activities that have none.
     * [days] is activity id to day, from the option on screen; leave it empty to write the stays alone. All or nothing. A
     * stay already on the trip on the same nights isn't written again.
     */
    public fun accept(
        trip: StayTrip,
        days: Map<String, String> = emptyMap(),
    ): StayAcceptance {
        fun refused(why: String) = StayAcceptance("refused", why)
        if (stays.isEmpty()) return refused("noStays")
        val booked = booked(trip)
        val writes = mutableListOf<StayWrite>()
        for (stay in stays.sortedWith(compareBy({ it.from }, { it.base }))) {
            val base = bases.firstOrNull { it.id == stay.base } ?: return refused("baseMissing")
            val from = stay.from
            val to = addingDays(stay.nights, from)
            if (to == null || from !in trip.days || to !in trip.days) return refused("outsideTrip")
            if (booked.any { it.hotel == base.name.trim() && it.checkIn == from && it.checkOut == to }) continue
            if (writes.any { it.checkIn < to && from < it.checkOut } || booked.any { it.checkIn < to && from < it.checkOut }) {
                return refused("overlap")
            }
            val node =
                trip.nodes.firstOrNull { !it.hasStops && from in it.days && to in it.days }
                    ?: trip.nodes.firstOrNull()
                    ?: return refused("outsideTrip")
            val key = "clearlist.stay.$id.${stay.base}.$from."
            writes += StayWrite(NamedId.uuid(key + "in").toString(), NamedId.uuid(key + "out").toString(), stay.base, node.id, from, to)
        }
        val nodes = trip.nodes.associateBy { it.id }
        val dated = mutableListOf<StayDayWrite>()
        val leftAlone = mutableListOf<String>()
        for (activity in activities) {
            val day = days[activity.item] ?: continue
            val plan = trip.plans.firstOrNull { it.id == activity.item } ?: continue
            if (plan.cancelled || plan.day == day) continue
            if (plan.day == null && day in nodes[plan.node]?.days.orEmpty()) dated += StayDayWrite(plan.id, day) else leftAlone += plan.id
        }
        return StayAcceptance("ok", stays = writes, days = dated, leftAlone = leftAlone)
    }

    public companion object {
        public const val VERSION: Int = 1
        public const val MAX_LENGTH: Int = 16_000
        public const val MAX_ACTIVITIES: Int = 60
        public const val MAX_BASES: Int = 12
        public const val MAX_LEGS: Int = 60

        /** The bases a choice may use, and its runs of nights: a stay already booked can split one in two. */
        public const val MAX_CHOSEN_BASES: Int = 3
        public const val MAX_STAYS: Int = 6
        public const val ASSUMED_MINUTES: Int = 90

        /** How [StayPlanner] names a base it took from a place. */
        private const val NEAR_PREFIX = "near:"

        public fun read(text: String?): Reading {
            if (text.isNullOrEmpty()) return Reading.None
            val top = RecipeJson.parse(text, MAX_LENGTH * 4) as? RecipeJson.Obj ?: return Reading.Damaged
            val version = top.int("v") ?: return Reading.Damaged
            if (version > VERSION) return Reading.Newer
            val draft = parse(top)?.takeIf { it.isValid } ?: return Reading.Damaged
            return Reading.Draft(draft)
        }

        /** The stays already on the trip, by check-in day. */
        public fun booked(trip: StayTrip): List<BookedStay> {
            val live = trip.plans.filter { !it.cancelled && it.day != null }

            fun hotel(
                plan: StayTripPlan,
                prefix: String,
            ) = plan.name
                .takeIf { it.startsWith(prefix) }
                ?.removePrefix(prefix)
                ?.trim()
                ?.ifEmpty { null }
            return live
                .mapNotNull { plan ->
                    val name = hotel(plan, StayPlanNames.CHECK_IN) ?: return@mapNotNull null
                    val first = plan.day ?: return@mapNotNull null
                    live
                        .filter { hotel(it, StayPlanNames.CHECK_OUT) == name }
                        .mapNotNull { it.day }
                        .filter { it > first }
                        .minOrNull()
                        ?.let { BookedStay(plan.id, name, first, it, plan.lat, plan.lng) }
                }.sortedWith(compareBy({ it.checkIn }, { it.id }))
        }

        private fun parse(top: RecipeJson.Obj): StayDraft? {
            fun <T> rows(
                key: String,
                row: (RecipeJson.Obj) -> T?,
            ): List<T>? {
                val items = (top[key] ?: return emptyList()) as? RecipeJson.Arr ?: return null
                return items.items.map { (it as? RecipeJson.Obj)?.let(row) ?: return null }
            }
            return StayDraft(
                id = top.string("id") ?: return null,
                activities =
                    rows("activities") { o ->
                        o.string("item")?.let {
                            Activity(it, o.string("day"), o.int("minutes"), o.int("priority"), o.string("opens"), o.string("closes"))
                        }
                    } ?: return null,
                bases = rows("bases", ::base) ?: return null,
                legs =
                    rows("legs") { o ->
                        Leg(o.string("from") ?: return@rows null, o.string("to") ?: return@rows null, o.int("minutes") ?: return@rows null)
                    } ?: return null,
                stays =
                    rows("stays") { o ->
                        Stay(
                            o.string("base") ?: return@rows null,
                            o.string("from") ?: return@rows null,
                            o.int("nights") ?: return@rows null,
                        )
                    } ?: return null,
                dayMinutes = top.int("dayMinutes"),
                mode = top.string("mode"),
                longest = top.int("longest"),
            )
        }

        private fun base(o: RecipeJson.Obj): Base? {
            val lat = o.long("lat6") ?: return null
            val lng = o.long("lng6") ?: return null
            return Base(
                id = o.string("id") ?: return null,
                name = o.string("name") ?: return null,
                lat = lat / 1e6,
                lng = lng / 1e6,
                address = o.string("address"),
                zone = o.string("zone"),
                price = o.long("price")?.let { minor -> o.string("currency")?.let { StayPrice(minor, it) } },
                checkIn = o.string("checkIn"),
                checkOut = o.string("checkOut"),
                minNights = o.int("minNights"),
            )
        }

        private fun RecipeJson.Obj.string(key: String) = (this[key] as? RecipeJson.Str)?.value

        private fun RecipeJson.Obj.long(key: String) = (this[key] as? RecipeJson.Num)?.literal?.toLongOrNull()

        private fun RecipeJson.Obj.int(key: String) = (this[key] as? RecipeJson.Num)?.literal?.toIntOrNull()

        private fun <T> array(
            items: List<T>,
            row: (T) -> RecipeJson,
        ): RecipeJson? = if (items.isEmpty()) null else RecipeJson.Arr(items.map(row))

        private fun micro(degrees: Double): RecipeJson = RecipeJson.Num((degrees * 1e6).roundToLong().toString())

        private fun isDay(text: String?) = text == null || TripTime.parseDay(text) != null

        private fun isClock(text: String?) = text == null || StayPlanner.clock(text) != null

        private fun isPoint(
            lat: Double,
            lng: Double,
        ) = lat.isFinite() && abs(lat) <= 90 && lng.isFinite() && abs(lng) <= 180

        private fun isPrice(price: StayPrice?) =
            price == null || (price.minor in 0..StayPlanner.MAX_MINOR && CURRENCY.matches(price.currency))

        private fun distinct(ids: List<String>) = ids.toSet().size == ids.size && "" !in ids

        private fun addingDays(
            days: Int,
            day: String,
        ): String? = LocalDay.parse(day)?.plusDays(days.toLong())?.toString()

        private val CURRENCY = Regex("[A-Z]{3}")
    }
}

/** The trip, as the draft reads it. */
public data class StayTripPlan(
    /** Lower case. */
    val id: String,
    /** The trip or the stop it is in, lower case. */
    val node: String,
    val name: String,
    val day: String? = null,
    val minutes: Int? = null,
    val lat: Double? = null,
    val lng: Double? = null,
    val cancelled: Boolean = false,
)

public data class StayTripNode(
    val id: String,
    /** Its own days, sorted. */
    val days: List<String>,
    /** It has stops of its own. */
    val hasStops: Boolean = false,
)

public data class StayTrip(
    /** Every day of the trip, sorted. */
    val days: List<String>,
    /** The trip first, then its stops in order. Packing and to-do lists aren't among them. */
    val nodes: List<StayTripNode>,
    val plans: List<StayTripPlan>,
)

/** A stay the trip already has: its check-in plan and its check-out plan. */
public data class BookedStay(
    /** The check-in plan's id. */
    val id: String,
    val hotel: String,
    val checkIn: String,
    val checkOut: String,
    val lat: Double?,
    val lng: Double?,
)

public data class StaySetup(
    val input: StayInput,
    /** Activities whose length nobody gave: 90 minutes was assumed. Say so. */
    val assumedMinutes: List<String>,
    /** Activities that have left the trip or were cancelled. */
    val gone: List<String>,
    /** Activities, and stays already on the trip, without a place on the map: they can't be planned around. */
    val unplaced: List<String>,
)

public data class StayWrite(
    val checkInID: String,
    val checkOutID: String,
    val base: String,
    /** Where both plans go. */
    val node: String,
    val checkIn: String,
    val checkOut: String,
)

public data class StayDayWrite(
    val item: String,
    val day: String,
)

public data class StayAcceptance(
    /** ok or refused. */
    val status: String,
    /** noStays, baseMissing, outsideTrip or overlap. */
    val refusal: String? = null,
    val stays: List<StayWrite> = emptyList(),
    val days: List<StayDayWrite> = emptyList(),
    /** Activities left where they are: they have a day, or their stop doesn't have the suggested one. */
    val leftAlone: List<String> = emptyList(),
)
