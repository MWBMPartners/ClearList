package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.featureslogic.VectorCases.obj
import com.mwbm.clearlist.core.featureslogic.VectorCases.objects
import com.mwbm.clearlist.core.featureslogic.VectorCases.text
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * ios/ClearlistTests/InboxLearnedVectors.json, CancelByReminderVectors.json, TripTravelVectors.json and
 * InboxBookingVectors.json (ClearList V2 G8 and G1), as iOS's InboxAndTravelVectorsTests runs them.
 */
class InboxAndTravelVectorsTest {
    private val booking = TripToolsVectorsTest()

    private fun JsonObject.strings(key: String) = this[key]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()

    private fun rule(o: JsonObject): DestinationRule {
        val choice = o.obj("choice")!!
        return DestinationRule(
            o.text("key")!!,
            o.text("by")!!,
            Destination(choice.getValue("calendar").jsonPrimitive.booleanOrNull == true, choice.text("kind"), choice.text("id")),
            o.getValue("count").jsonPrimitive.int,
        )
    }

    @Test
    fun `the words a suggestion rests on`() {
        val cases = VectorCases.read("InboxLearnedVectors.json", "basis")
        assertTrue(cases.size >= 20)
        for (case in cases) {
            val o = case.obj("input")!!
            val input =
                InboxBasisInput(
                    reason = o.text("reason")!!,
                    by = o.text("by"),
                    field = o.text("field"),
                    title = o.text("title"),
                    place = o.text("place"),
                    sender = o.text("sender"),
                    date = o.text("date"),
                    time = o.text("time"),
                    ruleLabel = o.text("ruleLabel"),
                    quotes = o.obj("quotes")?.let { quotes -> quotes.keys.associateWith { quotes.text(it)!! } },
                )
            assertEquals(case.text("words"), InboxBasisText.words(input), case.text("name"))
        }
    }

    @Test
    fun `the weekly card`() {
        val cases = VectorCases.read("InboxLearnedVectors.json", "card")
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val rules = case.objects("rules").map(::rule)
            val seen = case.obj("seen")!!
            val today = case.getValue("today").jsonPrimitive.int
            val news =
                InboxLearnedCard.news(
                    rules,
                    InboxLearnedSeen(seen["dismissed"]?.jsonPrimitive?.intOrNull, seen.strings("told")),
                    today,
                )
            assertEquals(case.strings("news"), news.map(InboxLearnedCard::signature), case.text("name"))
            val dismissed = InboxLearnedCard.dismissing(rules, today)
            assertTrue(InboxLearnedCard.news(rules, dismissed, today + InboxLearnedCard.DAYS).isEmpty(), case.text("name"))
        }
    }

    @Test
    fun `what a rule is about`() {
        // The words are the screens' (strings.xml); here the parts they are made from.
        for (case in VectorCases.read("InboxLearnedVectors.json", "scope")) {
            val scope = InboxLearnedScope.of(case.text("key")!!)!!
            val words =
                scope.type.replaceFirstChar(Char::uppercase) +
                    scope.provider?.let { " from " + it.replaceFirstChar(Char::uppercase) }.orEmpty()
            assertEquals(case.text("text"), words)
        }
    }

    @Test
    fun `the cancel-by reminder`() {
        val cases = VectorCases.read("CancelByReminderVectors.json")
        assertTrue(cases.size >= 12)
        for (case in cases) {
            val answer = CancelByReminder.fireAt(case.text("stored"), case.getValue("now").jsonPrimitive.long)
            assertEquals(case["fireAt"]?.jsonPrimitive?.longOrNull, answer, case.text("name"))
        }
    }

    @Test
    fun `getting there`() {
        val cases = VectorCases.read("TripTravelVectors.json")
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val o = case.obj("input")!!
            val input =
                TripTravelInput(
                    o.text("today")!!,
                    o.objects("stops").map { TripTravelStop(it.text("name")!!, it.text("place"), it.text("first"), it.text("last")) },
                    o.objects("plans").map {
                        TripTravelPlan(
                            it.text("id")!!,
                            it.text("name")!!,
                            it.text("kind"),
                            it.text("day"),
                            it["start"]?.jsonPrimitive?.longOrNull,
                            it.text("endDay"),
                            it["end"]?.jsonPrimitive?.longOrNull,
                            it["cancelled"]?.jsonPrimitive?.booleanOrNull == true,
                        )
                    },
                )
            val result = case.obj("result")!!
            val expected =
                TripTravelResult(
                    result.objects("legs").map { TripTravelLeg(it.text("from")!!, it.text("to")!!, it.text("day")!!) },
                    result.objects("early").map {
                        TripEarlyArrival(
                            it.text("arrivalID")!!,
                            it.text("arrivalName")!!,
                            it.text("stayID")!!,
                            it.text("stayName")!!,
                            it.text("day")!!,
                            it.getValue("arrival").jsonPrimitive.long,
                            it.getValue("checkIn").jsonPrimitive.long,
                        )
                    },
                )
            assertEquals(expected, TripTravel.make(input), case.text("name"))
        }
    }

    @Test
    fun `what a booking adds to its plan`() {
        val cases = VectorCases.read("InboxBookingVectors.json", "stamp")
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val stamp =
                InboxBooking.stamp(
                    case.text("planID")!!,
                    case.getValue("isFirst").jsonPrimitive.booleanOrNull == true,
                    case.objects("facts").map { it.text("plan") to booking.facts(it.obj("facts")!!) },
                    case.text("cancelBy"),
                    case.getValue("zoneAssumed").jsonPrimitive.booleanOrNull == true,
                    case["sentAt"]?.jsonPrimitive?.longOrNull,
                )
            val expected = case.obj("stamp")!!
            val said = expected.obj("said")?.let { BookingSaid(booking.facts(it.obj("facts")!!), it["sentAt"]?.jsonPrimitive?.longOrNull) }
            assertEquals(InboxBooking.Stamp(expected.text("cancelBy"), said), stamp, case.text("name"))
        }
    }

    @Test
    fun `what reviewing an action asks, adds and closes`() {
        val cases = VectorCases.read("InboxBookingVectors.json", "review")
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val review =
                InboxBooking.review(
                    case.flag("adds"),
                    case.flag("cancels"),
                    case.texts("messages"),
                    case.objects("pairs").map {
                        InboxBooking.Pairing(it.text("message"), it.text("plan")!!, booking.planInput(it.obj("input")!!))
                    },
                    case.obj("answers")!!.mapValues { it.value.jsonPrimitive.booleanOrNull == true },
                )
            val expected = case.obj("review")!!
            assertEquals(
                InboxBooking.Review(
                    expected["next"]?.jsonPrimitive?.intOrNull,
                    expected.texts("open"),
                    expected.texts("add"),
                    expected.flag("holdsConfirm"),
                    expected.text("closes"),
                ),
                review,
                case.text("name"),
            )
        }
    }

    @Test
    fun `only the new plans of a message`() {
        for (case in VectorCases.read("InboxBookingVectors.json", "narrowed")) {
            assertEquals(case.obj("narrowed"), InboxBooking.narrowed(case.obj("payload")!!, case.texts("ids")), case.text("name"))
        }
        for (case in VectorCases.read("InboxBookingVectors.json", "isNarrowed")) {
            assertEquals(
                case.flag("isNarrowed"),
                InboxBooking.isNarrowed(case.texts("planIDs"), case.texts("described")),
                case.text("name"),
            )
        }
    }

    @Test
    fun `when what was said is kept on the plan`() {
        val cases = VectorCases.read("InboxBookingVectors.json", "remembers")
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val result = case.obj("result")!!
            val changes =
                result.objects("changes").map {
                    BookingFieldChange(it.text("field")!!, it.text("old"), it.text("new")!!, it.text("byHand")!!)
                }
            assertEquals(
                case.flag("remembers"),
                InboxBooking.remembers(
                    case.text("plan")!!,
                    BookingChangeResult(result.text("verdict")!!, result.texts("reasons"), changes, result.flag("ask")),
                    case.obj("answers")!!.mapValues { it.value.jsonPrimitive.booleanOrNull == true },
                ),
                case.text("name"),
            )
        }
    }

    private fun JsonObject.flag(key: String): Boolean = getValue(key).jsonPrimitive.booleanOrNull == true

    private fun JsonObject.texts(key: String): List<String> = getValue(key).jsonArray.map { it.jsonPrimitive.content }
}
