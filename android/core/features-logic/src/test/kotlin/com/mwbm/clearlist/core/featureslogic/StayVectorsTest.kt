package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.json
import com.mwbm.clearlist.core.featureslogic.VectorCases.obj
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** ios/ClearlistTests/StayVectors.json through [StayPlanner]. A test of the build: the iOS tree is not on a device. */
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
                    )
                },
            bases =
                o.objects("bases").map {
                    StayBase(it.text("id")!!, it.number("lat").double, it.number("lng").double, price(it.obj("price")))
                },
            travel =
                o.objects("travel").map {
                    StayLeg(it.text("from")!!, it.text("to")!!, it["minutes"]?.jsonPrimitive?.intOrNull, it.text("kind")!!)
                },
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
            "options" to r.options?.map { json("stays" to it.stays, "plan" to it.plan?.let(::encode), "unavailable" to it.unavailable) },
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
        )
}
