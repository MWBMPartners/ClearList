package com.mwbm.clearlist.core.database.inbox

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.CaptureLocationStore
import com.mwbm.clearlist.core.data.FakePhoneCalendar
import com.mwbm.clearlist.core.data.PhoneEvent
import com.mwbm.clearlist.core.data.inbox.InboxApplier
import com.mwbm.clearlist.core.data.inbox.InboxCalendarAdditions
import com.mwbm.clearlist.core.data.inbox.InboxCalendarUndo
import com.mwbm.clearlist.core.data.inbox.InboxChoiceJournal
import com.mwbm.clearlist.core.data.inbox.InboxChoiceOutcome
import com.mwbm.clearlist.core.data.inbox.InboxChoiceProblem
import com.mwbm.clearlist.core.data.inbox.InboxDecision
import com.mwbm.clearlist.core.data.inbox.InboxDecisionOutcome
import com.mwbm.clearlist.core.data.inbox.InboxDetails
import com.mwbm.clearlist.core.data.inbox.InboxFiledNote
import com.mwbm.clearlist.core.data.inbox.InboxFiledPlace
import com.mwbm.clearlist.core.data.inbox.InboxHomes
import com.mwbm.clearlist.core.data.inbox.InboxLearningStore
import com.mwbm.clearlist.core.data.inbox.InboxPayloads
import com.mwbm.clearlist.core.data.inbox.InboxPlaces
import com.mwbm.clearlist.core.data.inbox.InboxReason
import com.mwbm.clearlist.core.data.inbox.InboxReasons
import com.mwbm.clearlist.core.data.inbox.InboxStore
import com.mwbm.clearlist.core.data.inbox.applyKind
import com.mwbm.clearlist.core.data.inbox.handedBack
import com.mwbm.clearlist.core.data.inbox.inApplyShape
import com.mwbm.clearlist.core.data.inbox.places
import com.mwbm.clearlist.core.data.inbox.plansPayload
import com.mwbm.clearlist.core.data.inbox.takesDestination
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationSuggestion
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.ItemIconLibrary
import com.mwbm.clearlist.core.featureslogic.PlaceMatch
import com.mwbm.clearlist.core.featureslogic.StoredCancelBy
import com.mwbm.clearlist.core.featureslogic.ThingKinds
import com.mwbm.clearlist.core.featureslogic.bookingSaid
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ProjectLayout
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.core.network.inbox.InboxApi
import com.mwbm.clearlist.core.network.inbox.InboxAutonomy
import com.mwbm.clearlist.core.network.inbox.InboxStateReply
import com.mwbm.clearlist.core.network.inbox.InboxTransport
import com.mwbm.clearlist.testing.iossources.IosSources
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlin.io.path.createTempDirectory

/**
 * Choosing where a Smart Inbox item is saved (ClearList V2; API_CONTRACT §15): iOS `InboxDestinationTests`
 * (ClearlistTests/InboxDestinationTests.swift), under the same names, against a fake of the choice RPCs, over an in-memory
 * Room database. Nothing touches the network.
 */
@RunWith(AndroidJUnit4::class)
class InboxDestinationTest {
    private val phones = mutableListOf<InboxPhone>()
    private val roots = mutableListOf<File>()
    private val kinds by lazy {
        fun asset(name: String) = IosSources.read("../android/core/designsystem/src/main/assets/$name")
        ThingKinds(asset("kinds.txt"), ItemIconLibrary(asset("item-icons.txt")))
    }

    @After
    fun close() {
        phones.forEach { it.db.close() }
        roots.forEach { it.deleteRecursively() }
    }

    /** The choice RPCs in memory: one item per action, with the states, claims and answers of §15. */
    internal class ChoiceServer : InboxTransport {
        class Row(
            val kind: String,
            var payload: JsonObject,
            var apply: JsonObject? = null,
            val details: JsonObject? = null,
            var match: JsonObject? = null,
        ) {
            val id: UUID = UUID.randomUUID()
            val importId: UUID = UUID.randomUUID()
            var state = "proposed"
            var version = 1
            var claimDevice: UUID? = null
            var destination: JsonObject? = null
            var askedAgain: JsonObject? = null
            var applied: JsonObject? = null
            var outcome: String? = null
            var undoId: UUID? = null
        }

        val rows = LinkedHashMap<String, Row>()
        var destinationsOn = true
        var missing = false
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val failures = HashMap<String, Throwable>()
        var onCall: (suspend (String) -> Unit)? = null

        /** A server with §15.7; without it the call is `404 PGRST202`. */
        var reviews = true

        /** A correction is approved and then claimed and applied by the device, not only closed. */
        var applies = false
        var levels = """[{"type":"travel","level":null,"can_file":true}]"""

        fun count(name: String) = calls.count { it.first == name }

        fun body(name: String): JsonObject? = calls.lastOrNull { it.first == name }?.second

        fun add(
            kind: String,
            payload: JsonObject,
            apply: JsonObject? = null,
            details: JsonObject? = null,
            match: JsonObject? = null,
        ): Row = Row(kind, payload, apply, details, match).also { rows[it.id.toString()] = it }

        private fun choseTrip(r: Row) = (r.destination?.get("kind") as? JsonPrimitive)?.contentOrNull in listOf("trip", "newTrip")

        /** When each row last changed, one second after another. */
        private val stamps = HashMap<UUID, Pair<String, Int>>()

        private fun updated(r: Row): String {
            val version = "${r.state} ${r.version}"
            if (stamps[r.id]?.first != version) stamps[r.id] = version to (stamps.values.maxOfOrNull { it.second } ?: 0) + 1
            return Instant.parse("2026-12-18T09:20:00Z").plusSeconds(stamps.getValue(r.id).second.toLong()).toString()
        }

        private fun action(r: Row): JsonObject =
            obj(
                "updated_at" to text(updated(r)),
                "match" to (r.match ?: JsonNull),
                "id" to text(r.id.toString()),
                "import_id" to text(r.importId.toString()),
                "kind" to text(r.kind),
                "payload" to r.payload,
                "state" to text(r.state),
                "version" to number(r.version),
                "claim_device" to (r.claimDevice?.let { text(it.toString()) } ?: JsonNull),
                "applied_ids" to (r.applied ?: JsonNull),
                // As the server: once a trip is chosen, what to file is the action's own kind (with the trip's id).
                "apply" to (r.apply?.takeUnless { choseTrip(r) } ?: obj("kind" to text(r.kind), "payload" to r.payload)),
                "undo_id" to (r.undoId?.let { text(it.toString()) } ?: JsonNull),
                "destination" to
                    (r.destination?.let { JsonObject(it + ("calendar_outcome" to (r.outcome?.let(::text) ?: JsonNull))) } ?: JsonNull),
                "asked_again" to (r.askedAgain ?: JsonNull),
                "new_field" to obj("x" to number(1)),
            )

        private fun item(r: Row): JsonObject =
            obj(
                "id" to text(r.importId.toString()),
                "status" to text(mapOf("proposed" to "needs_review", "applying" to "ready", "applied" to "filed")[r.state] ?: r.state),
                "kind" to text("text"),
                "channel" to text("ios_share"),
                "captured_at" to text("2026-12-18T09:30:00Z"),
                "details" to (r.details ?: JsonNull),
                "booking" to JsonNull,
            )

        private fun answer(r: Row) =
            HttpResponse(200, obj("action" to action(r), "import" to item(r), "unresolved" to number(0)).toString())

        private fun refuse(hint: String) = HttpResponse(400, obj("code" to text("P0001"), "hint" to text(hint)).toString())

        private fun page(vararg extra: Pair<String, JsonElement>) =
            HttpResponse(
                200,
                JsonObject(
                    obj(
                        "cursor" to text("1"),
                        "more" to JsonPrimitive(false),
                        "unresolved" to number(0),
                        "counts" to obj(),
                        "imports" to JsonArray(rows.values.map(::item)),
                        "actions" to JsonArray(rows.values.map(::action)),
                    ) + extra.toMap(),
                ).toString(),
            )

        fun askAgain(
            r: Row,
            reason: String,
        ) {
            r.askedAgain = JsonObject(r.destination.orEmpty() + ("reason" to text(reason)))
            r.destination = null
            r.state = "proposed"
            r.claimDevice = null
            r.version += 1
        }

        override suspend fun rpc(
            name: String,
            body: JsonObject,
        ): HttpResponse {
            calls += name to body
            onCall?.invoke(name)
            failures.remove(name)?.let { throw it }

            fun string(key: String) = (body[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

            val row = string("p_action")?.let { rows[it.lowercase()] }
            val device = string("p_device")?.let(UUID::fromString)
            val missingReply = HttpResponse(404, """{"code":"PGRST202"}""")
            return when (name) {
                "inbox_state_v2" ->
                    if (missing) missingReply else page("v" to number(2), "destinations" to JsonPrimitive(destinationsOn))
                "inbox_state" -> page()
                "inbox_autonomy" -> HttpResponse(200, levels)
                "inbox_choose" -> {
                    if (row == null) return refuse("not_found")
                    if (row.claimDevice == device && row.state in listOf("applying", "applied")) return answer(row)
                    if (row.version != (body["p_version"] as JsonPrimitive).intOrNull) return refuse("stale_version")
                    // As the server: a choice with corrections is a `correct` of the action, then the choice.
                    (body["p_payload"] as? JsonObject)?.let {
                        row.payload = it
                        row.apply = null
                    }
                    row.destination =
                        JsonObject(
                            body.getValue("p_destination").jsonObject +
                                mapOf("shared" to JsonPrimitive(false), "checked" to JsonPrimitive(false)),
                        )
                    row.askedAgain = null
                    row.state = "applying"
                    row.claimDevice = device
                    row.version += 1
                    answer(row)
                }
                "inbox_resume" -> {
                    if (row?.state != "applying") return refuse("not_chosen")
                    row.claimDevice = device
                    answer(row)
                }
                "inbox_release" -> {
                    if (row == null) return refuse("not_found")
                    askAgain(row, string("p_reason")!!)
                    answer(row)
                }
                "inbox_ack_choice" -> {
                    val destination = row?.destination ?: return refuse("not_chosen")
                    val calendar = string("p_calendar")
                    if (calendar == "cancelled" && destination["kind"].let { it == null || it is JsonNull }) {
                        askAgain(row, "cancelled")
                        return answer(row)
                    }
                    row.state = "applied"
                    (body["p_applied"] as? JsonObject)?.let { row.applied = it }
                    if (calendar != null) row.outcome = calendar
                    row.claimDevice = null
                    row.version += 1
                    answer(row)
                }
                "inbox_claim_apply" -> {
                    if (row == null || !applies) return missingReply
                    row.state = "applying"
                    row.claimDevice = device
                    row.version += 1
                    answer(row)
                }
                "inbox_ack_applied" -> {
                    if (row == null || !applies) return missingReply
                    row.state = "applied"
                    row.applied = body["p_applied"] as? JsonObject
                    row.claimDevice = null
                    row.version += 1
                    answer(row)
                }
                "inbox_mark_reviewed", "inbox_decide" -> {
                    if (name == "inbox_mark_reviewed" && !reviews) return missingReply
                    if (row == null) return refuse("not_found")
                    if (row.version != (body["p_version"] as JsonPrimitive).intOrNull) return refuse("stale_version")
                    val corrected = body["p_payload"] as? JsonObject
                    val decision = string("p_decision")
                    if (applies && (decision == "confirm" || (decision == "correct" && corrected != null))) {
                        corrected?.let {
                            row.payload = it
                            row.apply = null
                        }
                        row.state = "approved"
                    } else {
                        row.state = "dismissed"
                    }
                    row.version += 1
                    answer(row)
                }
                "inbox_undo" -> {
                    if (row?.state != "applied") return refuse("invalid_state")
                    row.state = "undone"
                    row.undoId = UUID.randomUUID()
                    row.version += 1
                    answer(row)
                }
                else -> missingReply
            }
        }
    }

    internal inner class Rig(
        val scope: TestScope,
    ) {
        val phone = InboxPhone(scope).also { phones += it }
        val server = ChoiceServer()
        var v2 = true
        private val cache = createTempDirectory("inbox-cache").toFile().also { roots += it }
        lateinit var store: InboxStore
        lateinit var applier: InboxApplier
        val calendar = FakePhoneCalendar()
        val additions = InboxCalendarAdditions(calendar, phone.prefs) {}

        init {
            relaunch()
        }

        /** A new applier and store over the same data, as after the app is killed. */
        fun relaunch() {
            applier =
                InboxApplier(
                    InboxApi(server),
                    { phone.account },
                    { phone.device },
                    phone.lists,
                    phone.repository,
                    phone.receipts,
                    phone.recipes,
                    phone.markers,
                    phone.prefs,
                    phone.bills,
                    zone = { phone.zone },
                    clock = { phone.now },
                )
            store =
                InboxStore(
                    InboxApi(server),
                    { phone.account },
                    applier,
                    { null },
                    cache,
                    phone.prefs,
                    destinations = { v2 },
                    clock = { phone.now },
                    zone = { phone.zone },
                    calendar = additions,
                    kinds = { kinds },
                )
        }

        fun action(id: UUID): InboxActionRow =
            store.state.value.rows
                .flatMap { it.actions }
                .first { it.id == id.toString() }

        suspend fun list(
            name: String,
            shape: (ClearList) -> ClearList = { it },
        ): ClearList {
            val list = shape(ClearList(name = name, backupAccountScope = ALICE, createdAt = phone.now, updatedAt = phone.now))
            phone.lists.insertList(list, emptyList())
            return list
        }

        val learned get() = InboxLearningStore(phone.prefs, ALICE).state

        suspend fun itemsOf(list: ClearList) = phone.itemsOf(list)

        suspend fun items() = phone.allItems()
    }

    private class Concert {
        val plan: UUID = UUID.randomUUID()
        val trip: UUID = UUID.randomUUID()
        private val booking =
            obj(
                "kind" to text("event"),
                "title" to text("The Lanterns"),
                "starts_at" to text("2027-03-12T19:30:00+00:00"),
                "place" to text("Town Hall"),
                "reference" to text("LN-204"),
            )
        val payload =
            obj(
                "new_ids" to obj("plans" to array(text(plan.toString())), "trip" to text(trip.toString())),
                "new_trip" to obj("title" to text("Leeds")),
                "plans" to array(booking),
            )
        val apply =
            obj(
                "kind" to text("event.create"),
                "payload" to obj("new_ids" to obj("events" to array(text(plan.toString()))), "events" to array(booking)),
            )
        private val details =
            Json
                .parseToJsonElement(
                    """
                    {"type":"event","subtype":"concert","provider":"ticketmaster","provider_claimed":false,"colour":"new",
                     "shape":{"input":{"type":"concert","title":"The Lanterns","start":{"date":"2027-03-12","time":"19:30","zone":"Europe/London"}},
                              "result":{"decision":"event","reason":"shortItem","problems":[]}},
                     "facts":[{"plan":"$plan","type":"concert","title":"The Lanterns","startDate":"2027-03-12","startTime":"19:30","startZone":"Europe/London"}]}
                    """,
                ).jsonObject

        fun add(server: ChoiceServer): UUID = server.add("trip.add_plans", payload, apply, details).id
    }

    private fun place(
        list: ClearList,
        kind: String,
        calendar: Boolean = false,
    ) = Destination(calendar, kind, list.id.toString())

    private fun key(id: UUID) = id.toString()

    private fun done(outcome: InboxChoiceOutcome): InboxChoiceOutcome.Done = assertIs(outcome)

    private fun askedAgain(reason: String) = InboxChoiceOutcome.Refused(InboxChoiceProblem.AskedAgain(reason))

    // MARK: Receipts and recipes are saved by themselves

    private fun receipt() =
        obj(
            "new_ids" to obj("receipt" to text(UUID.randomUUID().toString()), "items" to array(text(UUID.randomUUID().toString()))),
            "merchant" to text("Corner Shop"),
            "purchased_on" to text("2026-12-01"),
            "currency" to text("GBP"),
            "total_minor" to number(350),
            "items" to array(obj("name" to text("Milk"), "total_minor" to number(350))),
        )

    private val recipe =
        obj(
            "new_ids" to obj("recipe" to text(UUID.randomUUID().toString())),
            "title" to text("Leek pie"),
            "ingredients" to array(text("3 leeks")),
            "steps" to array(text("Bake it.")),
        )

    private fun match(json: String) = Json.parseToJsonElement(json).jsonObject

    private fun ChoiceServer.state(id: UUID) = rows.getValue(id.toString()).state

    @Test
    fun receiptsAndRecipesAreSavedWithoutATapAndNothingElseIs() =
        runTest {
            val rig = Rig(this)
            rig.server.applies = true
            // What the server says of nearly everything it can't file itself is no reason to ask.
            val paid =
                rig.server
                    .add(
                        "receipt.create",
                        receipt(),
                        match = match("""{"policy_reasons":["low_evidence","not_opted_in"],"field_flags":[]}"""),
                    ).id
            val pie =
                rig.server
                    .add("recipe.create", recipe, match = match("""{"policy_reasons":["no_action"],"field_flags":[],"show_both":true}"""))
                    .id
            val link =
                rig.server
                    .add(
                        "list.add_link",
                        obj(
                            "new_ids" to obj("item" to text(UUID.randomUUID().toString())),
                            "url" to text("https://example.com/a"),
                            "title" to text("A page"),
                        ),
                    ).id
            rig.store.refresh()

            assertEquals(listOf("applied", "applied", "proposed"), listOf(paid, pie, link).map { rig.server.state(it) })
            assertEquals(listOf("Corner Shop"), rig.phone.allReceipts().map { it.storeName })
            assertEquals(listOf("Leek pie"), rig.phone.allRecipes().map { it.name })
            val place =
                rig.store.state.value.filed
                    ?.place
            assertTrue(place == InboxFiledPlace.Receipts || place == InboxFiledPlace.Recipes)
            // They are listed as filed without asking, and Undo leaves them undone.
            val actions =
                rig.store.state.value.rows
                    .flatMap { it.actions }
            val byItself = actions.filter { it.policy == JsonPrimitive("auto") }.map { it.id }
            assertEquals(setOf(paid.toString(), pie.toString()), byItself.toSet())
            rig.store.undo(rig.action(paid))
            rig.store.refresh()
            assertEquals("undone", rig.server.state(paid))
            assertTrue(rig.phone.allReceipts().isEmpty())
        }

    @Test
    fun aReceiptAPersonShouldLookAtFirstWaits() =
        runTest {
            val rig = Rig(this)
            rig.server.applies = true
            val ids =
                listOf(
                    """{"policy_reasons":["possible_duplicate"]}""",
                    """{"policy_reasons":["validation_failed"],"field_flags":["total_minor"]}""",
                    """{"possible_amendment":true}""",
                    """{"policy_reasons":["rule_dismiss"]}""",
                ).map { rig.server.add("receipt.create", receipt(), match = match(it)).id }
            rig.store.refresh()

            assertEquals(List(ids.size) { "proposed" }, ids.map { rig.server.state(it) })
            assertEquals(0, rig.server.count("inbox_decide"))
        }

    /** "Always ask" is kept to, also while the levels can't be read, and with ClearList V2 off nothing changes. */
    @Test
    fun receiptsWaitWhereThePersonSaysSo() =
        runTest {
            val rig = Rig(this)
            rig.server.applies = true
            val id = rig.server.add("receipt.create", receipt()).id
            rig.server.levels = """[{"type":"receipt","level":"ask","can_file":true}]"""
            rig.store.refresh()
            rig.server.levels = "[]"
            rig.server.failures["inbox_autonomy"] = IOException("offline")
            rig.store.refresh()
            rig.v2 = false
            rig.store.refresh()
            assertEquals("proposed", rig.server.state(id))
            assertEquals(0, rig.server.count("inbox_decide"))
            rig.v2 = true
            // Offline when it is confirmed, it is saved the next time.
            rig.server.failures["inbox_decide"] = IOException("offline")
            rig.store.refresh()
            assertEquals("proposed", rig.server.state(id))
            rig.store.refresh()
            assertEquals("applied", rig.server.state(id))
        }

    /** A refresh that is refused something reads again by asking itself to: it never waits for itself. */
    @Test
    fun aRefusalDuringARefreshDoesNotHangTheInbox() =
        runTest {
            val rig = Rig(this)
            rig.server.applies = true
            val row = rig.server.add("receipt.create", receipt())
            rig.server.onCall = { if (it == "inbox_autonomy") row.version += 1 }
            rig.store.refresh()
            assertEquals("proposed", row.state)
            rig.server.onCall = null
            rig.store.refresh()
            assertEquals("applied", row.state)
        }

    // MARK: Bookings and the filed notice (V2 G8, G1)

    private fun hotelDetails(
        plan: UUID,
        start: String,
    ) = Json
        .parseToJsonElement(
            """
            {"type":"travel","cancel_by":"2027-03-01 18:00 Europe/Lisbon",
             "facts":[{"plan":"$plan","type":"hotel","title":"Hotel Avenida","startDate":"$start","reference":"HTL-99"}]}
            """,
        ).jsonObject

    @Test
    fun aPlanFiledFromTheInboxKeepsItsCancelByAndWhatWasSaidAndIsAnnounced() =
        runTest {
            val rig = Rig(this)
            val fixture = tripAction(listOf(hotelPlan))
            val details = hotelDetails(fixture.planIds[0], "2026-12-20")
            val id = rig.server.add("trip.add_plans", fixture.payload, details = details).id
            rig.store.refresh()
            done(rig.store.choose(rig.action(id), Destination(false, "newTrip")))

            val plan = rig.items().first { it.id == fixture.planIds[0] }
            assertEquals("2027-03-01", StoredCancelBy.parse(plan.cancelByText)?.by?.date)
            assertEquals("HTL-99", plan.bookingSaid?.facts?.reference)
            val notice = assertNotNull(rig.store.state.value.filed)
            assertEquals(InboxFiledPlace.Named("Lisbon"), notice.place)
            assertTrue(notice.canUndo)

            rig.store.undoFiled()
            assertEquals(
                InboxFiledNote.Undone,
                rig.store.state.value.filed
                    ?.note,
            )
            rig.store.dismissFiled()
            assertNull(rig.store.state.value.filed)
        }

    @Test
    fun aReviewedBookingIsClosedAsReviewedAndOnlyAServerWithoutTheCallGetsDismiss() =
        runTest {
            val rig = Rig(this)
            val first = rig.server.add("trip.update_plans", linkPayload()).id
            val second = rig.server.add("trip.update_plans", linkPayload()).id
            val third = rig.server.add("trip.cancel_plans", linkPayload()).id
            rig.store.refresh()

            assertIs<InboxDecisionOutcome.Done>(rig.store.decide(rig.action(first), InboxDecision.Reviewed))
            assertEquals(1, rig.server.count("inbox_mark_reviewed"))
            assertEquals(0, rig.server.count("inbox_decide"))

            // Another refusal is not a reason to dismiss.
            val moved = rig.action(second).copy(version = 9)
            assertEquals(InboxDecisionOutcome.Stale, rig.store.decide(moved, InboxDecision.Reviewed))
            assertEquals(0, rig.server.count("inbox_decide"))

            rig.server.reviews = false
            assertIs<InboxDecisionOutcome.Done>(rig.store.decide(rig.action(third), InboxDecision.Reviewed))
            assertEquals("dismiss", (rig.server.body("inbox_decide")!!["p_decision"] as JsonPrimitive).contentOrNull)
        }

    @Test
    fun aChangedBookingIsOfferedAndNothingIsReplaced() =
        runTest {
            val rig = Rig(this)
            val trip = rig.phone.makeTrip("Lisbon", "Lisbon", "2026-12-20", "2026-12-23", plan = "Hotel Avenida" to "HTL-99")
            val fixture = tripAction(listOf(hotelPlan))
            val details = hotelDetails(fixture.planIds[0], "2026-12-21")
            val id = rig.server.add("trip.add_plans", fixture.payload, details = details).id
            rig.store.refresh()

            val request = assertNotNull(rig.store.bookingRequest(rig.action(id)))
            assertEquals(trip.id, request.rootId)
            assertEquals("2026-12-21", request.captured.startDate)
            assertFalse(request.cancels)
            assertNull(
                rig.phone
                    .itemsOf(trip)
                    .single()
                    .cancelByText,
            )

            rig.v2 = false
            assertNull(rig.store.bookingRequest(rig.action(id)))
        }

    @Test
    fun whileAChangeIsUnansweredTheOthersStayOpenAndConfirmingAddsOnlyWhatIsNotOnTheTrip() =
        runTest {
            val rig = Rig(this)
            rig.phone.makeTrip("Lisbon", "Lisbon", "2026-12-20", "2026-12-23", plan = "Hotel Avenida" to "HTL-99")
            val fixture = tripAction(listOf(hotelPlan, flightPlan))
            val id = rig.server.add("trip.add_plans", fixture.payload, details = hotelAndFlight(fixture.planIds)).id
            rig.store.refresh()

            val asked = assertNotNull(rig.store.bookingReview(rig.action(id)))
            assertNotNull(asked.request)
            assertTrue(asked.review.holdsConfirm)
            assertNull(asked.review.closes)

            for (part in asked.review.open) rig.store.answerBooking("$id", part, false)
            val left = assertNotNull(rig.store.bookingReview(rig.action(id)))
            assertNull(left.request)
            assertFalse(left.review.holdsConfirm)
            assertNull(left.review.closes)
            assertEquals(listOf(fixture.planIds[1].toString()), left.review.add)

            rig.store.decide(rig.action(id), InboxDecision.Confirm)
            val body = assertNotNull(rig.server.body("inbox_decide"))
            assertEquals("correct", (body["p_decision"] as JsonPrimitive).contentOrNull)
            val sent = body.getValue("p_payload").jsonObject
            assertEquals(1, sent.getValue("plans").jsonArray.size)
            assertEquals(flightPlan, sent.getValue("plans").jsonArray.single())
        }

    @Test
    fun dismissingAfterAnAcceptedPartClosesTheActionAsReviewed() =
        runTest {
            val rig = Rig(this)
            rig.phone.makeTrip("Lisbon", "Lisbon", "2026-12-20", "2026-12-23", plan = "Hotel Avenida" to "HTL-99")
            val fixture = tripAction(listOf(hotelPlan, flightPlan))
            val id = rig.server.add("trip.add_plans", fixture.payload, details = hotelAndFlight(fixture.planIds)).id
            rig.store.refresh()
            val part = assertNotNull(rig.store.bookingReview(rig.action(id))).review.open.first()
            rig.store.answerBooking("$id", part, true)
            // Answered once: asking again, or answering the other way, changes nothing.
            rig.store.answerBooking("$id", part, false)
            assertEquals(true, rig.store.bookingAnswers("$id")[part])
            assertFalse(part in assertNotNull(rig.store.bookingReview(rig.action(id))).review.open)

            rig.store.decide(rig.action(id), InboxDecision.Dismiss)
            assertEquals(1, rig.server.count("inbox_mark_reviewed"))
            assertEquals(0, rig.server.count("inbox_decide"))
            assertTrue(rig.store.bookingAnswers("$id").isEmpty())
        }

    @Test
    fun `the booking's price is written to the new plan and Undo takes it back`() =
        runTest {
            val rig = Rig(this)
            rig.server.applies = true
            val trip = rig.phone.makeTrip("Lisbon", "Lisbon", "2026-12-20", "2026-12-23", plan = "Hotel Avenida" to "HTL-99")
            val fixture = tripAction(listOf(hotelPlan, flightPlan))
            val id = rig.server.add("trip.add_plans", fixture.payload, details = hotelAndFlight(fixture.planIds)).id
            rig.store.refresh()
            for (part in assertNotNull(rig.store.bookingReview(rig.action(id))).review.open) rig.store.answerBooking("$id", part, false)

            rig.store.decide(rig.action(id), InboxDecision.Confirm)

            val added = rig.itemsOf(trip).single { it.name == "BA 501 to Lisbon" }
            assertEquals(12450L, added.costMinor)
            assertEquals("EUR", added.currency)
            assertNull(rig.itemsOf(trip).single { it.name == "Hotel Avenida" }.costMinor)

            rig.store.undo(rig.action(id))

            assertEquals(listOf("Hotel Avenida"), rig.itemsOf(trip).map { it.name })
        }

    /** Both ways of filing: confirming (the device applies the correction) and choosing the trip. */
    @Test
    fun undoingAfterOnlyTheNewPlanWasAddedByConfirmingRemovesJustThat() = undoAfterNewPlansOnly(chosen = false)

    @Test
    fun undoingAfterOnlyTheNewPlanWasAddedByChoosingRemovesJustThat() = undoAfterNewPlansOnly(chosen = true)

    private fun undoAfterNewPlansOnly(chosen: Boolean) =
        runTest {
            val rig = Rig(this)
            rig.server.applies = true
            val trip = rig.phone.makeTrip("Lisbon", "Lisbon", "2026-12-20", "2026-12-23", plan = "Hotel Avenida" to "HTL-99")
            // The flight shares the stay's reference: it is added all the same, and Undo still knows it from the stay.
            val shared = JsonObject(flightPlan + ("reference" to JsonPrimitive("HTL-99")))
            val fixture = tripAction(listOf(hotelPlan, shared))
            val id = rig.server.add("trip.add_plans", fixture.payload, details = hotelAndFlight(fixture.planIds, "HTL-99")).id

            rig.store.refresh()
            // An accepted change, as the sheet records and writes it.
            // The stay has a day, the one the flight is on: the flight must not be taken for the stay.
            rig.phone.lists.edit(trip.key) { saveItem(rig.itemsOf(trip).single().copy(dayDate = "2026-12-20")) }
            val stay = rig.itemsOf(trip).single()
            val part = assertNotNull(rig.store.bookingReview(rig.action(id))).review.open.first()
            rig.store.answerBooking("$id", part, true)
            rig.phone.lists.edit(trip.key) { saveItem(stay.copy(notes = "changed as accepted")) }

            if (chosen) {
                done(rig.store.choose(rig.action(id), Destination(false, "trip", trip.id.toString())))
            } else {
                rig.store.decide(rig.action(id), InboxDecision.Confirm)
            }
            assertEquals("applied", rig.action(id).state)
            assertEquals(setOf("Hotel Avenida", "BA 501 to Lisbon"), rig.itemsOf(trip).map { it.name }.toSet())

            repeat(2) {
                rig.store.undo(rig.action(id))
                val left = rig.itemsOf(trip).single()
                assertEquals("Hotel Avenida", left.name)
                assertEquals("changed as accepted", left.notes)
                assertEquals(1, rig.items().size)
            }
        }

    private fun hotelAndFlight(
        plans: List<UUID>,
        flightReference: String = "QX7RTZ",
    ) = Json
        .parseToJsonElement(
            """
                {"type":"travel","facts":[
                  {"plan":"${plans[0]}","type":"hotel","title":"Hotel Avenida","startDate":"2026-12-21","reference":"HTL-99"},
                  {"plan":"${plans[1]}","type":"flight","title":"BA 501","number":"BA501","startDate":"2026-12-20","reference":"$flightReference",
                   "costMinor":12450,"currency":"EUR"}]}
                """,
        ).jsonObject

    // MARK: Reading

    @Test
    fun unknownTypesKindsAndFieldsDoNotBreakAPage() {
        val json =
            """
            {"cursor":"9","more":false,"unresolved":1,"destinations":true,"v":2,"extra":[1],
             "imports":[{"id":"11111111-0000-4000-8000-000000000001","status":"needs_review","details":{"type":"hologram","subtype":"zeppelin","shape":"oops","facts":[5,{"plan":"a","type":"x"}]}},
                        {"id":"11111111-0000-4000-8000-000000000002","status":"filed","details":null}],
             "actions":[{"id":"11111111-0000-4000-8000-0000000000a1","import_id":"11111111-0000-4000-8000-000000000001","kind":"trip.teleport",
                         "payload":{},"state":"proposed","version":1,"destination":{"calendar":false,"kind":"hangar","id":null},"apply":"?"}]}
            """
        val reply = Json { ignoreUnknownKeys = true }.decodeFromString(InboxStateReply.serializer(), json)
        assertTrue(reply.destinations)
        assertEquals(2, reply.imports.size)
        val details = assertNotNull(InboxDetails.of(reply.imports[0].details))
        assertEquals("hologram", details.type)
        assertNull(details.shapeInput)
        assertEquals(1, details.facts.size)
        assertNull(InboxDetails.of(reply.imports[1].details))
        assertEquals("trip.teleport", reply.actions[0].applyKind)
        assertFalse(reply.actions[0].takesDestination)
    }

    @Test
    fun eventCreateReadsAsPlansAndACorrectionGoesBackAsEvents() {
        val concert = Concert()
        val row =
            InboxActionRow(
                id = UUID.randomUUID().toString(),
                importId = UUID.randomUUID().toString(),
                kind = "trip.add_plans",
                state = "proposed",
                version = 1,
                apply = concert.apply,
            )
        val parsed = InboxPayloads.trip(row.plansPayload)
        assertEquals(listOf(concert.plan), parsed.planIds)
        assertNull(parsed.tripId)
        assertEquals("The Lanterns", parsed.plans[0].title)
        val corrected = row.inApplyShape(concert.payload).jsonObject
        assertEquals(1, corrected.getValue("events").jsonArray.size)
        assertNull(corrected["plans"])
        assertNull(corrected["new_trip"])
        assertTrue("events" in corrected.getValue("new_ids").jsonObject)
        assertFalse("trip" in corrected.getValue("new_ids").jsonObject)
    }

    @Test
    fun aServerWithoutTheCallFallsBackAndTheSwitchOffNeverAsks() =
        runTest {
            val rig = Rig(this)
            rig.server.missing = true
            Concert().add(rig.server)
            rig.store.refresh()
            rig.store.refresh()
            assertEquals(1, rig.server.count("inbox_state_v2"))
            assertEquals(2, rig.server.count("inbox_state"))
            assertFalse(rig.store.state.value.canChoose)
            assertEquals(1, rig.store.state.value.rows.size)

            val off = Rig(this)
            off.v2 = false
            Concert().add(off.server)
            off.store.refresh()
            assertEquals(0, off.server.count("inbox_state_v2"))
            assertEquals(0, off.server.count("inbox_autonomy"))
            assertFalse(off.store.state.value.canChoose)
        }

    @Test
    fun theServersFlagOffOffersNoChoosing() =
        runTest {
            val rig = Rig(this)
            rig.server.destinationsOn = false
            Concert().add(rig.server)
            rig.store.refresh()
            assertFalse(rig.store.state.value.canChoose)
            assertEquals(0, rig.server.count("inbox_autonomy"))
        }

    // MARK: Suggestion

    @Test
    fun aShortEventSuggestsTheCalendarAndAnEarlierBookingsTripComesFirst() =
        runTest {
            val rig = Rig(this)
            val concert = Concert()
            val id = concert.add(rig.server)
            rig.store.refresh()
            var model = rig.store.choiceModel(rig.action(id))
            assertEquals("dated", model.suggestion?.reason)
            assertNull(model.suggestion?.kind)
            assertTrue(model.suggestion!!.calendar && model.preselect)

            rig.phone.makeTrip("Leeds", "Leeds", "2027-03-11", "2027-03-14") { it.copy(id = concert.trip) }
            model = rig.store.choiceModel(rig.action(id))
            assertEquals(key(concert.trip), model.suggestion?.id)
            assertTrue(model.suggestion!!.calendar)
        }

    @Test
    fun alwaysAskPreselectsNothing() =
        runTest {
            val rig = Rig(this)
            rig.server.levels = """[{"type":"event","level":"ask","can_file":false}]"""
            val id = Concert().add(rig.server)
            rig.store.refresh()
            val model = rig.store.choiceModel(rig.action(id))
            assertEquals("ask", rig.store.state.value.levels["event"])
            assertNull(model.suggestion)
            assertFalse(model.preselect)
            assertTrue(model.suggestions.isNotEmpty())
        }

    @Test
    fun theReasonShownIsTheFirstThatApplies() {
        val learned = DestinationSuggestion(calendar = true, reason = "learned", count = 3, by = "sender")
        val dated = DestinationSuggestion(calendar = true, reason = "dated")

        fun match(origin: String) = obj("rule" to obj("origin" to text(origin)))

        fun said(
            match: JsonObject?,
            suggestion: DestinationSuggestion,
        ) = InboxReasons.one(match, "Rule", suggestion, null)

        val rule = InboxReason.Rule("Rule")
        assertEquals(rule, said(match("explicit"), learned))
        assertEquals(InboxReason.Suggestion(learned, null), said(match("learned"), learned))
        assertEquals(rule, said(match("learned"), dated))
        assertEquals(InboxReason.Suggestion(dated, null), said(null, dated))
    }

    // MARK: Filing

    @Test
    fun aListGetsTheBookingWithItsDayAndTimeInTheNotes() =
        runTest {
            val rig = Rig(this)
            val list = rig.list("Days Out")
            val concert = Concert()
            val id = concert.add(rig.server)
            rig.store.refresh()
            val outcome = rig.store.choose(rig.action(id), place(list, "list"))
            assertEquals(InboxChoiceOutcome.Done(), outcome)
            val item = rig.itemsOf(list).single()
            assertEquals(concert.plan, item.id)
            assertEquals("The Lanterns", item.name)
            assertTrue(item.notes, item.notes.orEmpty().contains("12 Mar 2027 at"))
            assertEquals("LN-204", item.bookingRef)
            val row = rig.server.rows.getValue(key(id))
            assertEquals("applied", row.state)
            assertEquals(setOf(key(concert.plan)), row.applied?.keys)
            assertEquals("no trip was made on the side", 1, rig.phone.allLists().size)
        }

    @Test
    fun aGroupTakesItsMostRecentListOrTheOnePicked() =
        runTest {
            val rig = Rig(this)
            val group = rig.list("Home") { it.copy(layout = GroupLayout.GROUP) }
            val old = rig.list("Old") { it.copy(groupId = group.id, updatedAt = it.updatedAt.minusSeconds(86_400)) }
            val new = rig.list("New") { it.copy(groupId = group.id) }
            val first = Concert()
            val second = Concert()
            val a = first.add(rig.server)
            rig.store.refresh()
            rig.store.choose(rig.action(a), place(group, "group"))
            assertEquals(listOf(first.plan), rig.itemsOf(new).map { it.id })
            val b = second.add(rig.server)
            rig.store.refresh()
            rig.store.choose(rig.action(b), place(group, "group"), inGroup = old.id)
            assertEquals(listOf(second.plan), rig.itemsOf(old).map { it.id })
        }

    @Test
    fun aProjectATripAndANewTripEachTakeThePlan() =
        runTest {
            val rig = Rig(this)
            val project = rig.list("Party") { it.copy(layout = ProjectLayout.PROJECT) }
            val trip = rig.phone.makeTrip("Leeds", "Leeds", "2027-03-11", "2027-03-14")
            val concerts = listOf(Concert(), Concert(), Concert())
            val ids = concerts.map { it.add(rig.server) }
            rig.store.refresh()
            rig.store.choose(rig.action(ids[0]), place(project, "project"))
            assertEquals(listOf(concerts[0].plan), rig.itemsOf(project).map { it.id })
            rig.store.choose(rig.action(ids[1]), place(trip, "trip"))
            assertTrue(rig.itemsOf(trip).any { it.id == concerts[1].plan })
            assertEquals(
                "no trip id for an existing trip",
                setOf(key(concerts[1].plan)),
                rig.server.rows
                    .getValue(key(ids[1]))
                    .applied
                    ?.keys,
            )
            rig.store.choose(rig.action(ids[2]), Destination(false, "newTrip"))
            val made = rig.phone.allLists().single { it.id == concerts[2].trip }
            assertEquals("Leeds", made.name)
            assertTrue(rig.itemsOf(made).any { it.id == concerts[2].plan })
            assertEquals(
                setOf(key(concerts[2].trip), key(concerts[2].plan)),
                rig.server.rows
                    .getValue(key(ids[2]))
                    .applied
                    ?.keys,
            )
        }

    @Test
    fun theCalendarAloneFilesNothingUntilTheCalendarOpens() =
        runTest {
            val rig = Rig(this)
            val id = Concert().add(rig.server)
            rig.store.refresh()
            val draft = done(rig.store.choose(rig.action(id), Destination(true))).calendar.single()
            assertEquals("The Lanterns", draft.title)
            assertFalse(draft.allDay)
            assertEquals("Europe/London", draft.startZone)
            assertEquals("Town Hall", draft.location)
            assertTrue(rig.items().isEmpty())
            assertEquals(0, rig.server.count("inbox_ack_choice"))
            assertTrue(rig.learned.entries.isEmpty())
            rig.store.calendarFinished(key(id), opened = true)
            val ack = rig.server.body("inbox_ack_choice")!!
            // Android only ever knows that the calendar was opened.
            assertEquals(JsonPrimitive("opened"), ack["p_calendar"])
            assertTrue(ack["p_applied"].let { it == null || it is JsonNull })
            assertTrue(rig.learned.entries.isNotEmpty())
        }

    /** A booking saved to the calendar alone, with the one event the calendar app then made. */
    private suspend fun TestScope.addedToCalendar(): Pair<Rig, UUID> {
        val rig = Rig(this)
        val id = Concert().add(rig.server)
        rig.store.refresh()
        val draft = done(rig.store.choose(rig.action(id), Destination(true))).calendar.single()
        rig.store.calendarFinished(key(id), opened = true)
        rig.calendar.events += PhoneEvent(1, "Someone else's", draft.androidBegin, draft.androidEnd, false)
        rig.calendar.events += PhoneEvent(2, draft.title, draft.androidBegin, draft.androidEnd, false)
        rig.additions.identify(ALICE, key(id), 0, draft, latestBefore = 1)
        return rig to id
    }

    @Test
    fun undoAlsoTakesBackTheOneEventAdded() =
        runTest {
            val (rig, id) = addedToCalendar()
            rig.store.undo(rig.action(id))
            assertEquals(listOf(2L), rig.calendar.removed)
            assertEquals(listOf<InboxCalendarUndo>(InboxCalendarUndo.Removed), rig.store.state.value.calendarNotes[key(id)])
            assertNull(rig.store.state.value.calendarAsk)
        }

    @Test
    fun undoSaysAnEntryStaysThatThisPhoneNeverFound() =
        runTest {
            val rig = Rig(this)
            rig.calendar.revoked = true
            val id = Concert().add(rig.server)
            rig.store.refresh()
            rig.store.choose(rig.action(id), Destination(true))
            rig.store.calendarFinished(key(id), opened = true)
            rig.store.undo(rig.action(id))
            assertEquals(listOf<InboxCalendarUndo>(InboxCalendarUndo.Stays), rig.store.state.value.calendarNotes[key(id)])
            assertNull(rig.store.state.value.calendarAsk)
        }

    @Test
    fun undoSaysNothingOfACalendarThatWasTurnedDown() =
        runTest {
            val rig = Rig(this)
            val list = rig.list("Days Out")
            val id = Concert().add(rig.server)
            rig.store.refresh()
            rig.store.choose(rig.action(id), place(list, "list", calendar = true))
            rig.store.calendarFinished(key(id), opened = false)
            rig.store.undo(rig.action(id))
            assertNull(rig.store.state.value.calendarNotes[key(id)])
            assertTrue(rig.items().isEmpty())
        }

    @Test
    fun undoAsksAboutAChangedEvent() =
        runTest {
            val (rig, id) = addedToCalendar()
            rig.calendar.events[1] = rig.calendar.events[1].copy(title = "Moved")
            rig.store.undo(rig.action(id))
            assertTrue(rig.calendar.removed.isEmpty())
            assertEquals(
                listOf("Moved"),
                rig.store.state.value.calendarAsk
                    ?.titles,
            )
            rig.store.answerCalendarAsk(remove = true)
            assertEquals(listOf(2L), rig.calendar.removed)
            assertNull(rig.store.state.value.calendarAsk)
            assertTrue(rig.additions.added(ALICE, key(id)).isEmpty())
        }

    @Test
    fun consentWithdrawnAndSigningOutDropWhatWasKeptOfTheCalendar() =
        runTest {
            val (rig, id) = addedToCalendar()
            rig.store.forgetCalendarAdditions()
            assertTrue(rig.additions.added(ALICE, key(id)).isEmpty())
            val (other, again) = addedToCalendar()
            other.store.forget(ALICE)
            assertTrue(other.additions.added(ALICE, key(again)).isEmpty())
            // Nothing in the calendar itself is touched.
            assertTrue(other.calendar.removed.isEmpty())
        }

    @Test
    fun cancellingTheCalendarAloneAsksAgain() =
        runTest {
            val rig = Rig(this)
            val id = Concert().add(rig.server)
            rig.store.refresh()
            rig.store.choose(rig.action(id), Destination(true))
            rig.store.calendarFinished(key(id), opened = false)
            assertEquals("proposed", rig.action(id).state)
            assertEquals("cancelled", rig.action(id).handedBack?.reason)
            assertTrue(rig.items().isEmpty())
            assertTrue(rig.learned.entries.isEmpty())
        }

    @Test
    fun theCalendarAndAListFileTheListFirstThenTellTheCalendar() =
        runTest {
            val rig = Rig(this)
            val list = rig.list("Days Out")
            val id = Concert().add(rig.server)
            rig.store.refresh()
            val drafts = done(rig.store.choose(rig.action(id), place(list, "list", calendar = true))).calendar
            assertEquals(1, drafts.size)
            assertEquals(1, rig.itemsOf(list).size)
            assertTrue(
                rig.server
                    .body("inbox_ack_choice")
                    ?.get("p_calendar")
                    .let { it == null || it is JsonNull },
            )
            rig.store.calendarFinished(key(id), opened = false)
            val row = rig.server.rows.getValue(key(id))
            assertEquals("applied", row.state)
            assertEquals("cancelled", row.outcome)
            assertEquals(1, rig.itemsOf(list).size)
        }

    @Test
    fun aBookingWithNoPrintedTimeIsAllDay() =
        runTest {
            val rig = Rig(this)
            val plan = UUID.randomUUID()
            val row =
                rig.server.add(
                    "trip.add_plans",
                    obj(
                        "new_ids" to obj("plans" to array(text(plan.toString()))),
                        "plans" to array(obj("kind" to text("event"), "title" to text("Fete"), "start_date" to text("2027-06-05"))),
                    ),
                )
            rig.store.refresh()
            val draft = rig.store.calendarDrafts(rig.action(row.id)).single()
            assertTrue(draft.allDay)
            assertEquals("2027-06-05", draft.startDate)
            assertEquals("2027-06-05", draft.lastDate)
        }

    @Test
    fun linksAndShoppingGoWhereChosen() =
        runTest {
            val rig = Rig(this)
            val list = rig.list("Reading")
            val item = UUID.randomUUID()
            val milk = UUID.randomUUID()
            val link =
                rig.server.add(
                    "list.add_link",
                    obj(
                        "new_ids" to obj("item" to text(item.toString())),
                        "url" to text("https://example.com/a"),
                        "title" to text("A page"),
                    ),
                )
            val shop =
                rig.server.add(
                    "list.add_items",
                    obj("new_ids" to obj("items" to array(text(milk.toString()))), "items" to array(obj("name" to text("Milk")))),
                )
            rig.store.refresh()
            rig.store.choose(rig.action(link.id), place(list, "list"))
            rig.store.choose(rig.action(shop.id), place(list, "list"))
            assertEquals(setOf(item, milk), rig.itemsOf(list).map { it.id }.toSet())
        }

    // MARK: Refusals

    @Test
    fun aPlaceThatCannotTakeItSaysWhy() =
        runTest {
            val rig = Rig(this)
            val archived = rig.list("Old") { it.copy(isArchived = true) }
            val locked = rig.list("Locked")
            val trip = rig.phone.makeTrip("Rome", null, "2027-03-01", "2027-03-02")
            val theirs = rig.list("Theirs") { it.copy(backupAccountScope = BOB) }
            val places =
                InboxPlaces(rig.phone.allLists(), ALICE, { it.id != locked.id }, rig.phone.zone)

            fun why(destination: Destination) = (places.target(destination) as? InboxPlaces.Target.Unavailable)?.reason

            assertEquals("gone", why(Destination(false, "list", UUID.randomUUID().toString())))
            assertEquals("gone", why(place(theirs, "list")))
            assertEquals("archived", why(place(archived, "list")))
            assertEquals("view_only", why(place(locked, "list")))
            assertEquals("wrong_kind", why(place(trip, "list")))
        }

    @Test
    fun aTargetThatWentAfterChoosingIsReleasedWithItsReason() =
        runTest {
            val rig = Rig(this)
            val list = rig.list("Days Out")
            val id = Concert().add(rig.server)
            rig.store.refresh()
            rig.server.onCall = { name ->
                if (name == "inbox_choose") rig.phone.lists.edit(list.key) { saveList(it.copy(isArchived = true)) }
            }
            val outcome = rig.store.choose(rig.action(id), place(list, "list"))
            assertEquals(JsonPrimitive("archived"), rig.server.body("inbox_release")?.get("p_reason"))
            assertEquals(askedAgain("archived"), outcome)
            assertTrue(rig.items().isEmpty())
            assertEquals("archived", rig.action(id).handedBack?.reason)
        }

    @Test
    fun aTargetAlreadyBadIsNeverClaimed() =
        runTest {
            val rig = Rig(this)
            val list = rig.list("Old") { it.copy(isArchived = true) }
            val id = Concert().add(rig.server)
            rig.store.refresh()
            val outcome = rig.store.choose(rig.action(id), place(list, "list"))
            assertEquals(askedAgain("archived"), outcome)
            assertEquals(0, rig.server.count("inbox_choose"))
        }

    // MARK: Exactly once

    @Test
    fun aDoubleTapChoosesOnce() =
        runTest {
            val rig = Rig(this)
            val list = rig.list("Days Out")
            val id = Concert().add(rig.server)
            rig.store.refresh()
            val action = rig.action(id)
            rig.server.onCall = { yield() }
            val first = async { rig.store.choose(action, place(list, "list")) }
            val second = async { rig.store.choose(action, place(list, "list")) }
            first.await()
            second.await()
            assertEquals(1, rig.server.count("inbox_choose"))
            assertEquals(1, rig.itemsOf(list).size)
        }

    @Test
    fun aKillBetweenFilingAndAcknowledgingFilesOnce() =
        runTest {
            val rig = Rig(this)
            val list = rig.list("Days Out")
            val id = Concert().add(rig.server)
            rig.store.refresh()
            rig.server.failures["inbox_ack_choice"] = IOException("offline")
            rig.store.choose(rig.action(id), place(list, "list"))
            assertEquals(1, rig.itemsOf(list).size)
            assertEquals(
                "applying",
                rig.server.rows
                    .getValue(key(id))
                    .state,
            )
            rig.relaunch()
            rig.store.refresh()
            rig.store.refresh()
            assertEquals(1, rig.itemsOf(list).size)
            assertEquals(
                "applied",
                rig.server.rows
                    .getValue(key(id))
                    .state,
            )
            assertEquals(
                1,
                rig.server.rows
                    .getValue(key(id))
                    .applied
                    ?.size,
            )
        }

    @Test
    fun aKillBetweenChoosingAndFilingFinishesOnTheNextRefresh() =
        runTest {
            val rig = Rig(this)
            val list = rig.list("Days Out")
            val id = Concert().add(rig.server)
            val row = rig.server.rows.getValue(key(id))
            row.state = "applying"
            row.claimDevice = rig.phone.device
            row.destination = obj("calendar" to JsonPrimitive(false), "kind" to text("list"), "id" to text(list.id.toString()))
            rig.store.refresh()
            assertEquals(1, rig.server.count("inbox_resume"))
            assertEquals(1, rig.itemsOf(list).size)
            assertEquals("applied", row.state)
            assertEquals(0, rig.server.count("inbox_claim_apply"))
        }

    @Test
    fun aChosenActionNeverGoesDownTheOlderPath() =
        runTest {
            val rig = Rig(this)
            rig.v2 = false
            val id = Concert().add(rig.server)
            val row = rig.server.rows.getValue(key(id))
            row.state = "applying"
            row.claimDevice = rig.phone.device
            row.destination = obj("calendar" to JsonPrimitive(true), "kind" to JsonNull, "id" to JsonNull)
            rig.store.refresh()
            assertTrue(rig.items().isEmpty())
            assertTrue(rig.phone.allLists().isEmpty())
            assertEquals(0, rig.server.count("inbox_claim_apply"))
            assertEquals(0, rig.server.count("inbox_ack_applied"))
        }

    /** The choice never reached the server, and the item was approved some other way: it is not left waiting for ever. */
    @Test
    fun aChoiceThatNeverLandedDoesNotHoldBackAnApprovedItem() =
        runTest {
            val rig = Rig(this)
            val id = Concert().add(rig.server)
            val journal = InboxChoiceJournal(rig.phone.prefs, ALICE)
            journal.update(id) { it.copy(list = UUID.randomUUID().toString()) }
            rig.server.rows
                .getValue(key(id))
                .state = "approved"
            rig.store.refresh()
            assertNull(journal.entry(id))
            assertEquals(1, rig.server.count("inbox_claim_apply"))
        }

    @Test
    fun aChoiceStillOwedToTheServerIsLeftToIt() =
        runTest {
            val rig = Rig(this)
            val id = Concert().add(rig.server)
            rig.server.failures["inbox_ack_choice"] = IOException("offline")
            InboxChoiceJournal(rig.phone.prefs, ALICE).update(id) { it.copy(applied = emptyMap(), unsent = true) }
            rig.server.rows
                .getValue(key(id))
                .state = "approved"
            rig.store.refresh()
            assertTrue(rig.items().isEmpty())
            assertEquals(0, rig.server.count("inbox_claim_apply"))
        }

    @Test
    fun anotherDevicesClaimIsRespected() =
        runTest {
            val rig = Rig(this)
            val list = rig.list("Days Out")
            val id = Concert().add(rig.server)
            val row = rig.server.rows.getValue(key(id))
            row.state = "applying"
            row.claimDevice = UUID.randomUUID()
            row.destination = obj("calendar" to JsonPrimitive(false), "kind" to text("list"), "id" to text(list.id.toString()))
            rig.store.refresh()
            assertTrue(rig.items().isEmpty())
            assertEquals(0, rig.server.count("inbox_resume"))
            assertEquals(0, rig.server.count("inbox_ack_choice"))
        }

    @Test
    fun anAccountThatChangesDuringTheChoiceFilesNothing() =
        runTest {
            val rig = Rig(this)
            val list = rig.list("Days Out")
            val id = Concert().add(rig.server)
            rig.store.refresh()
            val action = rig.action(id)
            rig.server.onCall = { name -> if (name == "inbox_choose") rig.phone.account = BOB }
            rig.store.choose(action, place(list, "list"))
            assertTrue(rig.items().isEmpty())
            assertEquals(0, rig.server.count("inbox_ack_choice"))
            assertTrue(rig.learned.entries.isEmpty())
        }

    // MARK: Learning

    @Test
    fun threeChoicesAreSuggestedFirstAndUndoOrSignOutForgetThem() =
        runTest {
            val rig = Rig(this)
            val list = rig.list("Days Out")
            var last = UUID.randomUUID()
            repeat(3) {
                last = Concert().add(rig.server)
                rig.store.refresh()
                rig.store.choose(rig.action(last), place(list, "list"))
            }
            val next = Concert().add(rig.server)
            rig.store.refresh()

            suspend fun suggested() = rig.store.choiceModel(rig.action(next)).suggestion
            assertEquals("learned", suggested()?.reason)
            assertEquals(list.id.toString(), suggested()?.id)
            val revision = rig.store.state.value.learningRevision
            assertTrue("each choice moves it, so what is on screen is worked out again", revision >= 3)
            rig.store.undo(rig.action(last))
            assertTrue(rig.store.state.value.learningRevision > revision)
            assertTrue(suggested()?.reason != "learned")
            assertEquals("the undone item went", 2, rig.itemsOf(list).size)
            rig.store.forget(ALICE)
            assertTrue(rig.learned.entries.isEmpty())
            assertTrue(InboxChoiceJournal(rig.phone.prefs, ALICE).actionIds.isEmpty())
        }

    @Test
    fun levelsAreReadLeniently() =
        runTest {
            val server = ChoiceServer()
            server.levels = """[{"type":"travel","level":"auto","can_file":true},{"level":"ask"},{"type":"new","level":null}]"""
            assertEquals(
                listOf(InboxAutonomy("travel", "auto", true), InboxAutonomy("new", null, false)),
                InboxApi(server).autonomy(),
            )
        }

    // item.save and item.set_details (API_CONTRACT §19.5, §19.6).

    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    private fun factsOf(item: ListItem) = (ItemFacts.read(item.factsJson) as ItemFacts.Reading.Facts).facts

    @Test
    fun `a thing to keep is one item in the chosen list, without where it was read from, and Undo removes it`() =
        runTest {
            val rig = Rig(this)
            val list = rig.list("Ideas")
            val item = UUID.randomUUID()
            val row =
                rig.server.add(
                    "item.save",
                    json(
                        """{"new_ids":{"item":"$item"},"title":"Winter lights","note":"By the slipway",
                        "facts":{"v":1,"type":"light trail","source":{"import":"$item","subject":0}}}""",
                    ),
                )
            rig.store.refresh()
            val outcome = rig.store.choose(rig.action(row.id), Destination(false, "list", list.id.toString()))
            assertTrue(outcome is InboxChoiceOutcome.Done)
            val saved = rig.itemsOf(list).single()
            assertEquals(item, saved.id)
            assertEquals("Winter lights" to "By the slipway", saved.name to saved.notes)
            assertEquals("light trail", factsOf(saved).type)
            assertFalse("source" in saved.factsJson.orEmpty())
            assertEquals("applied", row.state)
            rig.store.undo(rig.action(row.id))
            assertEquals(emptyList<ListItem>(), rig.itemsOf(list))
        }

    @Test
    fun `a price on a thing to keep goes to the item's own price, so there is one copy`() =
        runTest {
            val rig = Rig(this)
            val list = rig.list("Ideas")
            val item = UUID.randomUUID()
            val row =
                rig.server.add(
                    "item.save",
                    json(
                        """{"new_ids":{"item":"$item"},"title":"Lamp",
                        "facts":{"v":1,"fields":[{"id":"f1","label":"Price","kind":"money","minor":2450,"currency":"GBP","basis":"printed"}]}}""",
                    ),
                )
            rig.store.refresh()
            rig.store.setHomes(rig.action(row.id), InboxHomes("GBP", priceName = "Price"))
            rig.store.choose(rig.action(row.id), Destination(false, "list", list.id.toString()))
            val saved = rig.itemsOf(list).single()
            assertEquals(24.5, saved.estimatedPrice)
            assertNull(saved.factsJson)
        }

    @Test
    fun `where the photo was taken goes on the item made from it, on this phone`() =
        runTest {
            val rig = Rig(this)
            val list = rig.list("Ideas")
            val item = UUID.randomUUID()
            val row = rig.server.add("item.save", json("""{"new_ids":{"item":"$item"},"title":"Mural","facts":{"v":1}}"""))
            rig.store.refresh()
            val places = CaptureLocationStore(rig.phone.prefs, rig.action(row.id).accountScope)
            val at = rig.phone.now.epochSecond
            places.add(
                CaptureLocationStore.Record("c1", item.toString(), PlaceMatch.Fix(54.5, -3.2, 11.2, at), at),
                rig.phone.now,
            )
            rig.store.choose(rig.action(row.id), Destination(false, "list", list.id.toString()))
            val taken = factsOf(rig.itemsOf(list).single()).places.single()
            assertEquals(listOf("54.50000", "-3.20000", "12"), listOf(taken.lat, taken.lon, taken.accuracy))
        }

    @Test
    fun `accepted details are written in one save and Undo puts the old value back`() =
        runTest {
            val rig = Rig(this)
            val list = rig.list("Home")
            val old = """{"id":"f1","label":"Price","kind":"money","minor":2450,"currency":"GBP","basis":"you"}"""
            val item =
                ListItem(
                    id = UUID.randomUUID(),
                    name = "Tile",
                    createdAt = rig.phone.now,
                    factsJson = """{"v":1,"fields":[$old]}""",
                )
            rig.phone.repository.addItems(list) { _, _ -> listOf(item) }
            val payload =
                """{"new_ids":{},"target":{"item":"${item.id}","checked":true},"parts":[
                {"part":"fields","new":{"id":"f1","label":"Price","kind":"money","minor":2650,"currency":"GBP","basis":"printed"},"old":$old},
                {"part":"summary","new":"Matt sage tile","old":null}]}"""
            val row = rig.server.add("item.set_details", json(payload))
            rig.store.refresh()
            val outcome =
                rig.store.choose(rig.action(row.id), Destination(false, "item", item.id.toString()), payload = json(payload))
            assertTrue(outcome is InboxChoiceOutcome.Done)
            val changed = factsOf(rig.itemsOf(list).single())
            assertEquals(ItemFacts.Value.Money(2650, "GBP"), changed.fields.single().value)
            assertEquals("Matt sage tile", changed.summary)
            assertEquals("applied", row.state)
            rig.store.undo(rig.action(row.id))
            val back = factsOf(rig.itemsOf(list).single())
            assertEquals(ItemFacts.Value.Money(2450, "GBP"), back.fields.single().value)
            assertNull(back.summary)
        }
}
