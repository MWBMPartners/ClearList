package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.json
import com.mwbm.clearlist.core.featureslogic.VectorCases.obj
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** ios/ClearlistTests/StayVectors.json and StayDraftVectors.json through [StayPlanner] and [StayDraft]. A test of the build: the iOS tree is not on a device. */
class StayVectorsTest {
    @Test
    fun `every stay vector`() {
        val cases = VectorCases.read("StayVectors.json")
        assertTrue(cases.size >= 40)
        val differences =
            cases.flatMap { case ->
                val result = StayPlanner.plan(input(case.obj("input")!!))
                VectorCases.differences(case.getValue("expected"), encode(result), case.text("name")!!)
            }
        assertEquals(emptyList(), differences)
    }

    @Test
    fun `every stay draft vector`() {
        val cases = VectorCases.read("StayDraftVectors.json")
        assertTrue(cases.size >= 30)
        val differences =
            cases.flatMap { VectorCases.differences(it.getValue("expected"), draftAnswer(it.obj("input")!!), it.text("name")!!) }
        assertEquals(emptyList(), differences)
    }

    private fun draftAnswer(o: JsonObject): JsonObject {
        val read =
            when (val reading = StayDraft.read(o.text("text"))) {
                StayDraft.Reading.None -> return json("reading" to "none")
                StayDraft.Reading.Newer -> return json("reading" to "newer")
                StayDraft.Reading.Damaged -> return json("reading" to "damaged")
                is StayDraft.Reading.Draft -> reading.draft
            }
        val trip = o.obj("trip")?.let(::trip) ?: return json("reading" to "draft", "text" to read.text)
        // `ownEstimates`: the draft's own guesses, not ones the case gives.
        val own = o["ownEstimates"]?.jsonPrimitive?.booleanOrNull == true
        val setup = read.setup(trip, if (own) read.estimates(trip) else o.objects("estimates").map(::leg))
        val choice = o["choose"]?.jsonPrimitive?.intOrNull
        val option =
            StayPlanner
                .plan(setup.input)
                .options
                ?.firstOrNull { it.stays == choice }
                ?.plan
        val draft = option?.let { read.choosing(it, trip) } ?: read
        val days = o.obj("days")?.mapValues { it.value.jsonPrimitive.content }.orEmpty()
        return json(
            "reading" to "draft",
            "text" to draft.text,
            "booked" to
                StayDraft.booked(trip).map {
                    json(
                        "id" to it.id,
                        "hotel" to it.hotel,
                        "checkIn" to it.checkIn,
                        "checkOut" to it.checkOut,
                        "lat" to it.lat,
                        "lng" to it.lng,
                    )
                },
            "setup" to
                json(
                    "input" to encode(setup.input),
                    "assumedMinutes" to setup.assumedMinutes,
                    "gone" to setup.gone,
                    "unplaced" to setup.unplaced,
                ),
            "acceptance" to encode(draft.accept(trip, days)),
        )
    }

    private fun trip(o: JsonObject) =
        StayTrip(
            days = o.getValue("days").jsonArray.map { it.jsonPrimitive.content },
            nodes =
                o.objects("nodes").map { node ->
                    StayTripNode(
                        node.text("id")!!,
                        node.getValue("days").jsonArray.map { it.jsonPrimitive.content },
                        node["hasStops"]?.jsonPrimitive?.booleanOrNull ?: false,
                    )
                },
            plans =
                o.objects("plans").map {
                    StayTripPlan(
                        id = it.text("id")!!,
                        node = it.text("node")!!,
                        name = it.text("name")!!,
                        day = it.text("day"),
                        minutes = it["minutes"]?.jsonPrimitive?.intOrNull,
                        lat = it["lat"]?.jsonPrimitive?.doubleOrNull,
                        lng = it["lng"]?.jsonPrimitive?.doubleOrNull,
                        cancelled = it["cancelled"]?.jsonPrimitive?.booleanOrNull ?: false,
                    )
                },
        )

    private fun encode(i: StayInput) =
        json(
            "days" to i.days,
            "places" to
                i.places.map {
                    json(
                        "id" to it.id,
                        "lat" to it.lat,
                        "lng" to it.lng,
                        "visitMinutes" to it.visitMinutes,
                        "priority" to it.priority,
                        "fixedDay" to it.fixedDay,
                        "opens" to it.opens,
                        "closes" to it.closes,
                    )
                },
            "bases" to
                i.bases.map {
                    json(
                        "id" to it.id,
                        "lat" to it.lat,
                        "lng" to it.lng,
                        "price" to it.price?.let(::encode),
                        "checkIn" to it.checkIn,
                        "checkOut" to it.checkOut,
                        "minNights" to it.minNights,
                    )
                },
            "travel" to i.travel.map { json("from" to it.from, "to" to it.to, "minutes" to it.minutes, "kind" to it.kind) },
            "bookings" to
                i.bookings.map {
                    json("id" to it.id, "lat" to it.lat, "lng" to it.lng, "checkIn" to it.checkIn, "checkOut" to it.checkOut)
                },
            "dayVisitMinutes" to i.dayVisitMinutes,
            "maxLegMinutes" to i.maxLegMinutes,
        )

    private fun encode(p: StayPrice) = json("minor" to p.minor, "currency" to p.currency)

    private fun encode(a: StayAcceptance) =
        json(
            "status" to a.status,
            "refusal" to a.refusal,
            "stays" to
                a.stays.map {
                    json(
                        "checkInID" to it.checkInID,
                        "checkOutID" to it.checkOutID,
                        "base" to it.base,
                        "node" to it.node,
                        "checkIn" to it.checkIn,
                        "checkOut" to it.checkOut,
                    )
                },
            "days" to a.days.map { json("item" to it.item, "day" to it.day) },
            "leftAlone" to a.leftAlone,
        )

    private fun leg(o: JsonObject) = StayLeg(o.text("from")!!, o.text("to")!!, o["minutes"]?.jsonPrimitive?.intOrNull, o.text("kind")!!)

    private fun JsonObject.number(key: String) = getValue(key).jsonPrimitive

    private fun price(o: JsonObject?) = o?.let { StayPrice(it.number("minor").long, it.text("currency")!!) }

    internal fun input(o: JsonObject): StayInput =
        StayInput(
            days = o.getValue("days").jsonArray.map { it.jsonPrimitive.content },
            places =
                o.objects("places").map {
                    StayPlace(
                        it.text("id")!!,
                        it.number("lat").double,
                        it.number("lng").double,
                        it.number("visitMinutes").int,
                        it.number("priority").int,
                        it.text("fixedDay"),
                        it.text("opens"),
                        it.text("closes"),
                    )
                },
            bases =
                o.objects("bases").map {
                    StayBase(
                        it.text("id")!!,
                        it.number("lat").double,
                        it.number("lng").double,
                        price(it.obj("price")),
                        it.text("checkIn"),
                        it.text("checkOut"),
                        it["minNights"]?.jsonPrimitive?.intOrNull,
                    )
                },
            travel = o.objects("travel").map(::leg),
            bookings =
                o.objects("bookings").map {
                    StayBooking(
                        it.text("id")!!,
                        it.number("lat").double,
                        it.number("lng").double,
                        it.text("checkIn")!!,
                        it.text("checkOut")!!,
                        price(it.obj("price")),
                    )
                },
            weights =
                o.obj("weights")?.let {
                    StayWeights(
                        it.number("unknownLegMinutes").int,
                        it.number("transferMinutes").int,
                        it.number("leftOutMinutes").int,
                        it["minorPerMinute"]?.jsonPrimitive?.longOrNull,
                    )
                } ?: StayWeights(),
            dayVisitMinutes = o["dayVisitMinutes"]?.jsonPrimitive?.intOrNull,
            maxLegMinutes = o["maxLegMinutes"]?.jsonPrimitive?.intOrNull,
        )

    internal fun encode(r: StayResult): JsonObject =
        json(
            "status" to r.status,
            "refusal" to r.refusal,
            "method" to r.method,
            "limits" to
                r.limits?.let {
                    json(
                        "maxNights" to it.maxNights,
                        "maxPlaces" to it.maxPlaces,
                        "maxBases" to it.maxBases,
                        "maxBookings" to it.maxBookings,
                        "searchLimit" to it.searchLimit,
                        "shortlist" to it.shortlist,
                        "dayVisitMinutes" to it.dayVisitMinutes,
                    )
                },
            "weights" to
                r.weights?.let {
                    json(
                        "unknownLegMinutes" to it.unknownLegMinutes,
                        "transferMinutes" to it.transferMinutes,
                        "leftOutMinutes" to it.leftOutMinutes,
                        "minorPerMinute" to it.minorPerMinute,
                    )
                },
            "priceScored" to r.priceScored,
            "priceNote" to r.priceNote,
            "derivedBases" to r.derivedBases,
            "options" to
                r.options?.map {
                    json("stays" to it.stays, "plan" to it.plan?.let(::encode), "unavailable" to it.unavailable, "behind" to it.behind)
                },
            "ruledOut" to r.ruledOut?.map { json("base" to it.base, "reason" to it.reason, "nights" to it.nights) },
            "suggested" to r.suggested?.let { json("stays" to it.stays, "reasons" to it.reasons) },
        )

    internal fun encode(p: StayPlan): JsonObject =
        json(
            "score" to
                json(
                    "total" to p.score.total,
                    "travel" to p.score.travel,
                    "unknown" to p.score.unknown,
                    "transfers" to p.score.transfers,
                    "leftOut" to p.score.leftOut,
                    "price" to p.score.price,
                    "longLegs" to p.score.longLegs,
                    "waiting" to p.score.waiting,
                ),
            "travel" to
                json(
                    "knownMinutes" to p.travel.knownMinutes,
                    "estimatedMinutes" to p.travel.estimatedMinutes,
                    "unknownLegs" to p.travel.unknownLegs,
                ),
            "missing" to p.missing.map { json("from" to it.from, "to" to it.to) },
            "transfers" to p.transfers,
            "cost" to
                json(
                    "totals" to p.cost.totals.map { json("currency" to it.currency, "minor" to it.minor, "nights" to it.nights) },
                    "unpricedNights" to p.cost.unpricedNights,
                ),
            "stays" to
                p.stays.map { block ->
                    json(
                        "baseId" to block.baseId,
                        "from" to block.from,
                        "nights" to block.nights,
                        "bookedNights" to block.bookedNights,
                        "days" to block.days.map { json("date" to it.date, "places" to it.places) },
                    )
                },
            "leftOut" to p.leftOut.map { json("id" to it.id, "reason" to it.reason) },
            "flags" to p.flags,
            "longJourneys" to p.longJourneys,
            "waitingMinutes" to p.waitingMinutes,
            "notChecked" to p.notChecked,
        )
}
