package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.model.TripLayout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/*
 * The Smart Inbox proactive checks (S2-05) on the same vectors as the server's `_shared/inbox/checks.ts`
 * (`supabase/tests/proactive-check-vectors.json`, read in place from the repository), plus what only the device does: reading its
 * own trips, receipts, recipes and shopping lists into the input. iOS `InboxChecksTests`.
 */

private object ProactiveVectors {
    val root: JsonObject by lazy {
        val start = File(checkNotNull(System.getProperty("user.dir"))).absoluteFile
        val file =
            generateSequence(start) { it.parentFile }
                .map { File(it, "supabase/tests/proactive-check-vectors.json") }
                .firstOrNull { it.isFile }
                ?: error("supabase/tests/proactive-check-vectors.json not found above $start")
        Json.parseToJsonElement(file.readText()).jsonObject
    }

    class Case(
        val name: String,
        val input: InboxCheckInput,
        val expected: List<InboxFinding>,
    )

    private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    private fun JsonElement?.intOrNull(): Int? = (this as? JsonPrimitive)?.takeIf { it !is JsonNull }?.int

    private fun JsonObject.strings(key: String): List<String>? = (this[key] as? JsonArray)?.map { it.jsonPrimitive.content }

    private fun JsonObject.objects(key: String): List<JsonObject>? = (this[key] as? JsonArray)?.map { it.jsonObject }

    fun input(json: JsonObject): InboxCheckInput =
        InboxCheckInput(
            today = json["today"].str()!!,
            trips =
                json.objects("trips")?.map { t ->
                    InboxCheckTrip(
                        t["id"].str()!!,
                        t["title"].str()!!,
                        t["start_date"].str(),
                        t["end_date"].str(),
                        t.objects("plans")!!.map { p ->
                            InboxCheckPlan(
                                p["id"].str()!!,
                                p["kind"].str(),
                                p["title"].str()!!,
                                p["starts_at"].str(),
                                p["ends_at"].str(),
                                p["start_date"].str(),
                                p["end_date"].str(),
                                p["place"].str(),
                            )
                        },
                    )
                },
            receipts =
                json.objects("receipts")?.map { r ->
                    InboxCheckReceipt(
                        r["id"].str()!!,
                        r["merchant"].str()!!,
                        r["date"].str()!!,
                        r["currency"].str()!!,
                        r["total_minor"].intOrNull()!!,
                        r["subtotal_minor"].intOrNull(),
                        r["tax_minor"].intOrNull(),
                        r["extra_minor"].intOrNull(),
                        r.objects("items")?.map { InboxCheckReceipt.Line(it["total_minor"].intOrNull()!!) },
                    )
                },
            recipes =
                json.objects("recipes")?.map { r ->
                    InboxCheckRecipe(r["id"].str()!!, r["title"].str()!!, r.strings("ingredients")!!, r["added_on"].str())
                },
            listItems =
                json.objects("list_items")?.map { i ->
                    InboxCheckListItem(
                        i["name"].str()!!,
                        i["list_id"].str(),
                        i["list_name"].str(),
                        (i["collected"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toBooleanStrictOrNull(),
                    )
                },
        )

    fun finding(json: JsonObject): InboxFinding =
        InboxFinding(
            json["id"].str()!!,
            json["check"].str()!!,
            json["severity"].str()!!,
            json["message"].str()!!,
            json["link"]!!.jsonObject.let { InboxFinding.Link(it["kind"].str()!!, it["id"].str()!!) },
            json.strings("refs")!!,
        )

    val cases: List<Case> by lazy {
        root["cases"]!!.jsonArray.map {
            val c = it.jsonObject
            Case(c["name"].str()!!, input(c["input"]!!.jsonObject), c["expected"]!!.jsonArray.map { f -> finding(f.jsonObject) })
        }
    }

    fun helpers(name: String): List<JsonObject> = root["helpers"]!!.jsonObject[name]!!.jsonArray.map { it.jsonObject }
}

class InboxChecksTest {
    @Test
    fun `shared vector`() {
        assertTrue(ProactiveVectors.cases.size >= 40)
        for (c in ProactiveVectors.cases) assertEquals(c.expected, InboxChecks.run(c.input), c.name)
    }

    @Test
    fun `vectors cover every check and both severities`() {
        val findings = ProactiveVectors.cases.flatMap { it.expected }
        for (name in InboxChecks.checkNames) assertTrue(findings.any { it.check == name }, "a vector for $name")
        assertEquals(setOf("urgent", "digest"), findings.map { it.severity }.toSet())
    }

    @Test
    fun `helper vectors`() {
        for (v in ProactiveVectors.helpers("plan_kind")) {
            assertEquals(
                v["expected"]!!.jsonPrimitive.content,
                InboxChecks.planKind(v["kind"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content, v["title"]!!.jsonPrimitive.content),
            )
        }
        for (v in ProactiveVectors.helpers("money")) {
            assertEquals(
                v["expected"]!!.jsonPrimitive.content,
                InboxChecks.moneyLabel(v["minor"]!!.jsonPrimitive.int, v["currency"]!!.jsonPrimitive.content),
            )
        }
        for (v in ProactiveVectors.helpers("merchant_key")) {
            assertEquals(v["expected"]!!.jsonPrimitive.content, InboxChecks.merchantKey(v["name"]!!.jsonPrimitive.content))
        }
        for (v in ProactiveVectors.helpers("food_words")) {
            assertEquals(
                v["expected"]!!.jsonArray.map { it.jsonPrimitive.content },
                InboxChecks.foodWords(v["text"]!!.jsonPrimitive.content),
                v["text"]!!.jsonPrimitive.content,
            )
        }
        for (v in ProactiveVectors.helpers("duration")) {
            assertEquals(v["expected"]!!.jsonPrimitive.content, InboxChecks.durationLabel(v["minutes"]!!.jsonPrimitive.int))
        }
    }

    @Test
    fun `input order does not change the findings`() {
        for (c in ProactiveVectors.cases) {
            val flipped =
                c.input.copy(
                    trips =
                        c.input.trips
                            ?.reversed()
                            ?.map { it.copy(plans = it.plans.reversed()) },
                    receipts = c.input.receipts?.reversed(),
                    recipes = c.input.recipes?.reversed(),
                )
            assertEquals(c.expected, InboxChecks.run(flipped), c.name)
        }
    }

    @Test
    fun `every message is plain and makes no commitment`() {
        for (f in ProactiveVectors.cases.flatMap { it.expected }) {
            assertTrue(f.message.codePointCount(0, f.message.length) <= 420)
            assertFalse(f.message.lowercase().contains("pantry"))
            assertTrue(!f.message.contains("cannot") && !f.message.contains("could not") && !f.message.contains("..."))
            assertTrue(f.message.endsWith("."))
            assertFalse(f.message.contains("Clearlist"))
            assertTrue(f.refs.contains(f.link.id))
        }
        for (f in ProactiveVectors.cases.filter { it.name.startsWith("recipe:") }.flatMap { it.expected }) {
            assertTrue(f.message.contains("doesn't know what's in your cupboard"))
        }
    }

    @Test
    fun `malformed input gives nothing`() {
        val input =
            InboxCheckInput(
                today = "2026-03-10",
                trips =
                    listOf(
                        InboxCheckTrip(
                            "t",
                            "T",
                            plans =
                                listOf(
                                    InboxCheckPlan("a", title = "A", startsAt = "garbage", endsAt = "2026-03-11T12:00:00Z"),
                                    InboxCheckPlan("b", title = "B", startsAt = "2026-03-11T25:00:00Z", endsAt = "2026-03-11T13:00:00Z"),
                                    InboxCheckPlan("c", title = "C", startDate = "2026-13-40"),
                                ),
                        ),
                    ),
                receipts = listOf(InboxCheckReceipt("r", "X", "nope", "GBP", 1000)),
            )
        assertTrue(InboxChecks.run(input).isEmpty())
        assertTrue(InboxChecks.run(InboxCheckInput(today = "tomorrow")).isEmpty())
    }

    @Test
    fun `a long title is cut`() {
        val long = "x".repeat(500)
        val input =
            InboxCheckInput(
                today = "2026-03-10",
                trips =
                    listOf(
                        InboxCheckTrip(
                            "t",
                            long,
                            plans =
                                listOf(
                                    InboxCheckPlan("a", title = long, startsAt = "2026-03-11T10:00:00Z", endsAt = "2026-03-11T12:00:00Z"),
                                    InboxCheckPlan("b", title = "b", startsAt = "2026-03-11T11:00:00Z", endsAt = "2026-03-11T13:00:00Z"),
                                ),
                        ),
                    ),
            )
        val out = InboxChecks.run(input)
        assertEquals(1, out.size)
        assertTrue(out[0].message.length < 200)
    }

    @Test
    fun `stamps carry the zones offset`() {
        val lisbon = ZoneId.of("Europe/Lisbon")
        val text = InboxCheckInputBuilder.stamp(Instant.ofEpochSecond(1_781_000_000), lisbon)
        val parsed = assertNotNull(InboxChecks.parseStamp(text))
        assertEquals(1_781_000_000L / 60, parsed.instant.toLong())
        assertEquals("1970-01-01T09:00:00+09:00", InboxCheckInputBuilder.stamp(Instant.EPOCH, ZoneId.of("Asia/Tokyo")))
    }
}

/** What only the device does (iOS `InboxChecksDeviceTests`). */
class InboxChecksDeviceTest {
    private val utc = ZoneId.of("UTC")

    /** 2026-03-10T09:00:00Z. */
    private val now = Instant.ofEpochSecond(1_773_133_200)

    private fun trip(name: String) = ClearList(name = name, layout = TripLayout.ITINERARY)

    private fun plan(
        name: String,
        start: String,
        end: String,
    ) = ListItem(
        name = name,
        emoji = "",
        quantity = 1.0,
        unit = "each",
        startAt = InboxPayloads.payloadTimestamp(start),
        endAt = InboxPayloads.payloadTimestamp(end),
        dayDate = start.take(10),
    )

    @Test
    fun `overlapping plans on a trip become an urgent finding`() {
        val trip = trip("Lisbon")
        val items =
            listOf(
                plan("Walking tour", "2026-03-11T10:00:00Z", "2026-03-11T12:00:00Z"),
                plan("Lunch", "2026-03-11T11:30:00Z", "2026-03-11T13:00:00Z"),
            )
        val input = InboxCheckInputBuilder.input(listOf(trip), { items }, emptyList(), emptyList(), now, utc)
        assertEquals("2026-03-10", input.today)
        assertEquals(
            2,
            input.trips
                ?.first()
                ?.plans
                ?.size,
        )
        val findings = InboxChecks.run(input)
        assertEquals(listOf("overlap"), findings.map { it.check })
        assertEquals("urgent", findings.first().severity)
        assertEquals(InboxFinding.Link("trip", trip.id.toString().lowercase()), findings.first().link)
    }

    @Test
    fun `an archived or past trip is left out`() {
        val archived = trip("Old").copy(isArchived = true)
        val past = trip("Last month")
        val items =
            mapOf(
                archived.key to
                    listOf(
                        plan("A", "2026-03-11T10:00:00Z", "2026-03-11T12:00:00Z"),
                        plan("B", "2026-03-11T11:00:00Z", "2026-03-11T13:00:00Z"),
                    ),
                past.key to
                    listOf(
                        plan("A", "2026-02-11T10:00:00Z", "2026-02-11T12:00:00Z"),
                        plan("B", "2026-02-11T11:00:00Z", "2026-02-11T13:00:00Z"),
                    ),
            )
        val input = InboxCheckInputBuilder.input(listOf(archived, past), { items[it].orEmpty() }, emptyList(), emptyList(), now, utc)
        assertTrue(InboxChecks.run(input).isEmpty())
    }

    @Test
    fun `receipts are read in minor units and duplicates found`() {
        val day = Instant.ofEpochSecond(1_773_046_800) // 2026-03-09T09:00:00Z
        val first = Receipt(storeName = "Pret", receiptDate = day, total = 8.45)
        val second = Receipt(storeName = "Pret", receiptDate = day, total = 8.45)
        val input = InboxCheckInputBuilder.input(emptyList(), { emptyList() }, listOf(first, second), emptyList(), now, utc)
        assertEquals(845, input.receipts?.first()?.totalMinor)
        val findings = InboxChecks.run(input)
        assertEquals(listOf("duplicate_receipt"), findings.map { it.check })
        assertEquals(2, findings.first().refs.size)
    }

    @Test
    fun `a list is not pantry stock`() {
        val recipe = Recipe(name = "Dal", ingredients = listOf("1 cup red lentils", "1 onion", "2 tsp turmeric"), createdAt = now)
        val shopping = ClearList(name = "Shop", emoji = "🛒", listType = ListType.GROCERY)
        val lentils = ListItem(name = "Red lentils", emoji = "", quantity = 1.0, unit = "each", sortOrder = 0)
        val onions = ListItem(name = "Onions", emoji = "", quantity = 1.0, unit = "each", sortOrder = 1, isChecked = true)
        val input =
            InboxCheckInputBuilder.input(listOf(shopping), { listOf(lentils, onions) }, emptyList(), listOf(recipe), now, utc)
        assertEquals(2, input.listItems?.size)
        val findings = InboxChecks.run(input)
        assertEquals(listOf("recipe_suggestion"), findings.map { it.check })
        val message = findings.first().message
        assertTrue(message.contains("1 of 3 ingredients seems to be on a shopping list already"))
        assertTrue(message.contains("doesn't know what's in your cupboard"))
        assertFalse(message.lowercase().contains("pantry"))
    }
}

class InboxHeadsUpDismissalsTest {
    private fun finding(id: String) = InboxFinding(id, "overlap", "digest", "Check.", InboxFinding.Link("trip", "t"), listOf("t"))

    @Test
    fun `a dismissed finding stays hidden and the list is bounded`() {
        val prefs =
            com.mwbm.clearlist.core.sync
                .InMemoryPreferenceStore()
        val dismissals = InboxHeadsUpDismissals(prefs)
        dismissals.dismiss("overlap:a")
        assertEquals(listOf("overlap:b"), dismissals.visible(listOf(finding("overlap:a"), finding("overlap:b"))).map { it.id })
        repeat(InboxHeadsUpDismissals.LIMIT + 5) { dismissals.dismiss("f$it") }
        assertEquals(InboxHeadsUpDismissals.LIMIT, dismissals.all().size)
        assertFalse("overlap:a" in dismissals.all())
    }
}
