package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.json
import com.mwbm.clearlist.core.featureslogic.VectorCases.obj
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * ios/ClearlistTests/TripCopyVectors.json, TripHubVectors.json, BookingChangeVectors.json and BookingPlanVectors.json
 * through [TripCopy], [TripHub], [BookingChange] and [BookingPlan]. A test of the build: the iOS tree is not on a device.
 */
class TripToolsVectorsTest {
    private fun check(
        file: String,
        least: Int,
        answer: (JsonObject) -> JsonObject,
    ) {
        val cases = VectorCases.read(file)
        assertTrue(cases.size >= least)
        val differences =
            cases.flatMap { case ->
                VectorCases.differences(case.getValue("expected"), answer(case.obj("input")!!), case.text("name")!!)
            }
        assertEquals(emptyList(), differences)
    }

    @Test
    fun `every trip copy vector`() =
        check("TripCopyVectors.json", 18) { input ->
            var next = 0
            val trip = copyInput(input)
            val result = TripCopy.plan(trip) { "new${++next}" }
            val names = TripCopy.namesWithReferences(trip, result).map { json("id" to it.id, "sourceID" to it.sourceID, "name" to it.name) }
            JsonObject(encode(result) + json("namesWithReferences" to names))
        }

    @Test
    fun `every trip hub vector`() = check("TripHubVectors.json", 13) { encode(TripHub.make(hubInput(it))) }

    @Test
    fun `every booking change vector`() = check("BookingChangeVectors.json", 27) { encode(BookingChange.compare(changeInput(it))) }

    @Test
    fun `every booking plan vector`() =
        check("BookingPlanVectors.json", 25) { case ->
            val input = planInput(case.obj("compare")!!)
            val comparison = BookingPlan.compare(input)
            val accept = case["accept"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
            val later = case.obj("edited")?.let { input.copy(plan = bookedPlan(it)) } ?: input
            json(
                "compare" to json("result" to encode(comparison.result), "unplacedNumber" to comparison.unplacedNumber),
                "edit" to encode(BookingPlan.accept(comparison.result.changes.filter { it.field in accept }, later)),
                "stored" to StoredCancelBy.parse(case.text("stored"))?.text,
            )
        }

    @Test
    fun `what a confirmation said is read back as it was written`() {
        val said =
            VectorCases.read("BookingPlanVectors.json").mapNotNull { case ->
                case
                    .obj("input")!!
                    .obj("compare")!!
                    .obj("said")
                    ?.let { BookingSaid(facts(it), 1_800_000_000) }
            }
        assertTrue(said.isNotEmpty())
        said.forEach { assertEquals(it, BookingSaid.parse(it.text)) }
        listOf(null, "", "{}", "[1]", "{\"facts\":1}").forEach { assertEquals(null, BookingSaid.parse(it)) }
    }

    private fun JsonObject.int(key: String) = this[key]?.jsonPrimitive?.intOrNull

    private fun JsonObject.long(key: String) = this[key]?.jsonPrimitive?.longOrNull

    private fun JsonObject.flag(key: String) = this[key]?.jsonPrimitive?.booleanOrNull

    private fun JsonObject.strings(key: String) = getValue(key).jsonArray.map { it.jsonPrimitive.content }

    // Trip copy.

    private fun copyPlace(o: JsonObject?) =
        o?.let {
            TripCopyPlace(
                it.text("name")!!,
                it.text("address"),
                it["latitude"]?.jsonPrimitive?.doubleOrNull,
                it["longitude"]?.jsonPrimitive?.doubleOrNull,
                it.text("zone"),
                it.text("providerID"),
            )
        }

    internal fun copyInput(o: JsonObject) =
        TripCopyInput(
            rootID = o.text("rootID")!!,
            newStartDay = o.text("newStartDay")!!,
            deviceZone = o.text("deviceZone")!!,
            now = o.getValue("now").jsonPrimitive.long,
            parts = o.strings("parts"),
            lists = o.objects("lists").map(::copyList),
            members = o.int("members") ?: 0,
            bills = o.int("bills") ?: 0,
        )

    private fun copyList(o: JsonObject) =
        TripCopyList(
            id = o.text("id")!!,
            name = o.text("name")!!,
            parentID = o.text("parentID"),
            emoji = o.text("emoji"),
            type = o.text("type"),
            itinerary = o.flag("itinerary") ?: false,
            order = o.int("order"),
            place = copyPlace(o.obj("place")),
            firstDay = o.text("firstDay"),
            lastDay = o.text("lastDay"),
            budgetMinor = o.long("budgetMinor"),
            currency = o.text("currency"),
            items = o.objects("items").map(::copyItem),
        )

    private fun copyItem(o: JsonObject) =
        TripCopyItem(
            id = o.text("id")!!,
            name = o.text("name")!!,
            emoji = o.text("emoji"),
            quantity = o["quantity"]?.jsonPrimitive?.doubleOrNull,
            unit = o.text("unit"),
            category = o.text("category"),
            notes = o.text("notes"),
            link = o.text("link"),
            day = o.text("day"),
            start = o.long("start"),
            end = o.long("end"),
            durationMinutes = o.int("durationMinutes"),
            travelModeToNext = o.text("travelModeToNext"),
            place = copyPlace(o.obj("place")),
            sortOrder = o.int("sortOrder"),
            due = o.long("due"),
            bookingRef = o.text("bookingRef"),
            costMinor = o.long("costMinor"),
            attachments = o.int("attachments") ?: 0,
            assigned = o.flag("assigned") ?: false,
            ticked = o.flag("ticked") ?: false,
            crossedOut = o.flag("crossedOut") ?: false,
            votes = o.int("votes") ?: 0,
        )

    internal fun encode(r: TripCopyResult) =
        json(
            "status" to r.status,
            "refusal" to r.refusal,
            "dayShift" to r.dayShift,
            "firstDay" to r.firstDay,
            "lastDay" to r.lastDay,
            "lists" to r.lists.map(::encode),
            "counts" to
                json(
                    "lists" to r.counts.lists,
                    "plans" to r.counts.plans,
                    "places" to r.counts.places,
                    "listItems" to r.counts.listItems,
                    "notes" to r.counts.notes,
                    "budgets" to r.counts.budgets,
                    "reminders" to r.counts.reminders,
                ),
            "leftOut" to r.leftOut.map { json("what" to it.what, "why" to it.why, "count" to it.count) },
        )

    internal fun encode(p: TripCopyPlace): JsonObject =
        json(
            "name" to p.name,
            "address" to p.address,
            "latitude" to p.latitude,
            "longitude" to p.longitude,
            "zone" to p.zone,
            "providerID" to p.providerID,
        )

    internal fun encode(l: TripCopyListDraft) =
        json(
            "id" to l.id,
            "sourceID" to l.sourceID,
            "parentID" to l.parentID,
            "name" to l.name,
            "emoji" to l.emoji,
            "type" to l.type,
            "itinerary" to l.itinerary,
            "order" to l.order,
            "place" to l.place?.let(::encode),
            "firstDay" to l.firstDay,
            "lastDay" to l.lastDay,
            "budgetMinor" to l.budgetMinor,
            "currency" to l.currency,
            "items" to l.items.map(::encode),
        )

    internal fun encode(i: TripCopyItemDraft) =
        json(
            "id" to i.id,
            "sourceID" to i.sourceID,
            "kind" to i.kind,
            "name" to i.name,
            "emoji" to i.emoji,
            "quantity" to i.quantity,
            "unit" to i.unit,
            "category" to i.category,
            "notes" to i.notes,
            "link" to i.link,
            "day" to i.day,
            "start" to i.start,
            "end" to i.end,
            "durationMinutes" to i.durationMinutes,
            "travelModeToNext" to i.travelModeToNext,
            "place" to i.place?.let(::encode),
            "sortOrder" to i.sortOrder,
            "due" to i.due,
        )

    // Trip hub.

    private fun money(o: JsonObject) = TripHubMoney(o.long("minor"), o.text("currency"))

    internal fun hubInput(o: JsonObject) =
        TripHubInput(
            today = o.text("today")!!,
            now = o.getValue("now").jsonPrimitive.long,
            startDay = o.text("startDay"),
            endDay = o.text("endDay"),
            plans = o.objects("plans").map(::hubPlan),
            clashes =
                o.objects("clashes").map {
                    TripHubClash(it.text("planID")!!, it.text("day")!!, it.text("planName")!!, it.text("otherName")!!)
                },
            packing = o.obj("packing")?.let { TripHubPacking(it.int("left")!!, it.int("total")!!) },
            budgets = o.objects("budgets").map(::money),
            bills = o.objects("bills").map(::money),
        )

    private fun hubPlan(o: JsonObject) =
        TripHubPlan(
            id = o.text("id")!!,
            name = o.text("name")!!,
            day = o.text("day"),
            start = o.long("start"),
            booking = o.flag("booking") ?: false,
            bookingRef = o.text("bookingRef"),
            hasPlace = o.flag("hasPlace"),
            confirmed = o.flag("confirmed"),
            done = o.flag("done") ?: false,
            cancelled = o.flag("cancelled") ?: false,
            cancelBy = o.text("cancelBy"),
            costMinor = o.long("costMinor"),
            currency = o.text("currency"),
        )

    internal fun encode(r: TripHubResult) =
        json(
            "phase" to r.phase,
            "daysToGo" to r.daysToGo,
            "dayNumber" to r.dayNumber,
            "dayCount" to r.dayCount,
            "next" to r.next?.let { json("kind" to it.kind, "reason" to it.reason, "planID" to it.planID) },
            "bookings" to r.bookings.map { json("planID" to it.planID, "name" to it.name, "day" to it.day, "missing" to it.missing) },
            "moreBookings" to r.moreBookings,
            "deadlines" to
                r.deadlines.map {
                    json(
                        "planID" to it.planID,
                        "name" to it.name,
                        "cancelBy" to it.cancelBy,
                        "daysLeft" to it.daysLeft,
                        "level" to it.level,
                    )
                },
            "moreDeadlines" to r.moreDeadlines,
            "overlaps" to
                r.overlaps.map {
                    json("planID" to it.planID, "day" to it.day, "planName" to it.planName, "otherName" to it.otherName)
                },
            "moreOverlaps" to r.moreOverlaps,
            "packingLeft" to r.packingLeft,
            "spending" to
                r.spending.map {
                    json(
                        "currency" to it.currency,
                        "budgetMinor" to it.budgetMinor,
                        "bookedMinor" to it.bookedMinor,
                        "billedMinor" to it.billedMinor,
                        "leftAtMostMinor" to it.leftAtMostMinor,
                        "over" to it.over,
                    )
                },
            "unknownAmounts" to r.unknownAmounts,
        )

    // Booking change.

    internal fun facts(o: JsonObject) =
        BookingFacts(
            type = o.text("type"),
            provider = o.text("provider"),
            reference = o.text("reference"),
            number = o.text("number"),
            title = o.text("title"),
            startDate = o.text("startDate"),
            startTime = o.text("startTime"),
            startZone = o.text("startZone"),
            endDate = o.text("endDate"),
            endTime = o.text("endTime"),
            endZone = o.text("endZone"),
            place = o.text("place"),
            costMinor = o.long("costMinor"),
            currency = o.text("currency"),
            cancelBy = o.text("cancelBy"),
        )

    internal fun changeInput(o: JsonObject) =
        BookingChangeInput(
            existing = facts(o.obj("existing")!!),
            captured = facts(o.obj("captured")!!),
            lastSaid = o.obj("lastSaid")?.let(::facts),
            existingAt = o.long("existingAt"),
            capturedAt = o.long("capturedAt"),
            cancelled = o.flag("cancelled") ?: false,
            cancels = o.flag("cancels") ?: false,
        )

    internal fun encode(r: BookingChangeResult) =
        json(
            "verdict" to r.verdict,
            "reasons" to r.reasons,
            "changes" to r.changes.map { json("field" to it.field, "old" to it.old, "new" to it.new, "byHand" to it.byHand) },
            "ask" to r.ask,
        )

    // Booking plan.

    private fun bookedPlan(o: JsonObject) =
        BookedPlan(
            name = o.text("name")!!,
            day = o.text("day"),
            start = o.long("start"),
            end = o.long("end"),
            endDay = o.text("endDay"),
            endIsOwnPlan = o.flag("endIsOwnPlan") ?: false,
            hasNotes = o.flag("hasNotes") ?: false,
            place = o.text("place"),
            bookingRef = o.text("bookingRef"),
            costMinor = o.long("costMinor"),
            currency = o.text("currency"),
            cancelBy = o.text("cancelBy"),
        )

    internal fun planInput(o: JsonObject) =
        BookingPlanInput(
            plan = bookedPlan(o.obj("plan")!!),
            zone = o.text("zone")!!,
            captured = facts(o.obj("captured")!!),
            said = o.obj("said")?.let(::facts),
            saidAt = o.long("saidAt"),
            capturedAt = o.long("capturedAt"),
            cancelled = o.flag("cancelled") ?: false,
            cancels = o.flag("cancels") ?: false,
            zoneAssumed = o.flag("zoneAssumed") ?: false,
        )

    private fun encode(e: BookingEdit) =
        json(
            "plan" to
                json(
                    "name" to e.plan.name,
                    "day" to e.plan.day,
                    "start" to e.plan.start,
                    "end" to e.plan.end,
                    "endDay" to e.plan.endDay,
                    "endIsOwnPlan" to e.plan.endIsOwnPlan,
                    "hasNotes" to e.plan.hasNotes,
                    "place" to e.plan.place,
                    "bookingRef" to e.plan.bookingRef,
                    "costMinor" to e.plan.costMinor,
                    "currency" to e.plan.currency,
                    "cancelBy" to e.plan.cancelBy,
                ),
            "applied" to e.applied,
            "already" to e.already,
            "kept" to e.kept,
            "cleared" to e.cleared,
        )
}
