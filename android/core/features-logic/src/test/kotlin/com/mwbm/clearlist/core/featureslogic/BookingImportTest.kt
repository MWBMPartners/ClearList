package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.Place
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** BookingVectors.json ([BookingVectors.JSON]), read as iOS's `BookingVectors` (BookingImportTests.swift) reads it. */
internal object BookingVectorFile {
    val root: JsonObject by lazy { Json.parseToJsonElement(BookingVectors.JSON).jsonObject }

    fun rows(key: String): List<JsonObject> = root.getValue(key).jsonArray.map { it.jsonObject }

    private fun JsonObject.text(key: String): String? = this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.contentOrNull

    /** A string, or a list of [text, count] pairs (text repeated count times). */
    fun text(value: JsonElement): String =
        if (value is JsonPrimitive) {
            value.content
        } else {
            value.jsonArray.joinToString("") {
                it.jsonArray[0]
                    .jsonPrimitive.content
                    .repeat(it.jsonArray[1].jsonPrimitive.int)
            }
        }

    fun place(value: JsonElement?): BookingPlace? {
        val d = value as? JsonObject ?: return null
        return BookingPlace(d.text("name"), d.text("address"), d.text("city"), d.text("country"), d.text("code"), d.text("timeZone"))
    }

    fun endpoint(value: JsonElement?): BookingEndpoint? {
        val d = value as? JsonObject ?: return null
        return BookingEndpoint(d.text("date"), d.text("time"), place(d["place"]))
    }

    fun entry(d: JsonObject): BookingEntry =
        BookingEntry(
            kind = BookingKind.fromRaw(d.getValue("kind").jsonPrimitive.content)!!,
            title = d.getValue("title").jsonPrimitive.content,
            number = d.text("number"),
            reference = d.text("reference"),
            start = endpoint(d["start"]),
            end = endpoint(d["end"]),
            costMinor = d.text("costMinor")?.toLong(),
            currency = d.text("currency"),
            details = d.text("details"),
        )

    private fun nullable(value: String?): JsonElement = if (value == null) JsonNull else JsonPrimitive(value)

    /** The entry as the vectors write it: every key present, `null` for absent. */
    fun json(entry: BookingEntry?): JsonElement {
        entry ?: return JsonNull

        fun placeJson(p: BookingPlace?): JsonElement =
            if (p == null) {
                JsonNull
            } else {
                buildJsonObject {
                    put("name", nullable(p.name))
                    put("address", nullable(p.address))
                    put("city", nullable(p.city))
                    put("country", nullable(p.country))
                    put("code", nullable(p.code))
                    put("timeZone", nullable(p.timeZone))
                }
            }

        fun endpointJson(e: BookingEndpoint?): JsonElement =
            if (e == null) {
                JsonNull
            } else {
                buildJsonObject {
                    put("date", nullable(e.date))
                    put("time", nullable(e.time))
                    put("place", placeJson(e.place))
                }
            }
        return buildJsonObject {
            put("kind", entry.kind.raw)
            put("title", entry.title)
            put("number", nullable(entry.number))
            put("reference", nullable(entry.reference))
            put("start", endpointJson(entry.start))
            put("end", endpointJson(entry.end))
            put("costMinor", entry.costMinor?.let { JsonPrimitive(it) } ?: JsonNull)
            put("currency", nullable(entry.currency))
            put("details", nullable(entry.details))
        }
    }

    fun epoch(iso: JsonElement?): Long? =
        (iso as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content?.let { Instant.parse(it).epochSecond }

    fun iso(epoch: Long?): JsonElement = if (epoch == null) JsonNull else JsonPrimitive(Instant.ofEpochSecond(epoch).toString())

    fun context(c: JsonObject): BookingContext {
        val trip = c.getValue("trip").jsonObject
        val nodes =
            trip.getValue("nodes").jsonArray.map {
                val n = it.jsonObject
                BookingNode(
                    id = n.getValue("id").jsonPrimitive.content,
                    parent = n.text("parent"),
                    name = n.getValue("name").jsonPrimitive.content,
                    zoneId = n.text("zone"),
                    firstDay = n.text("firstDay"),
                    lastDay = n.text("lastDay"),
                    latitude = n.text("latitude")?.toDouble(),
                    longitude = n.text("longitude")?.toDouble(),
                    order = n.getValue("order").jsonPrimitive.int,
                )
            }
        val plans =
            trip.getValue("plans").jsonArray.map {
                val p = it.jsonObject
                BookingExistingPlan(p.getValue("name").jsonPrimitive.content, p.text("bookingRef"), epoch(p["startAt"]), p.text("dayDate"))
            }
        val resolved = LinkedHashMap<String, Place>()
        for ((query, value) in c.getValue("resolved").jsonObject) {
            val d = value as? JsonObject ?: continue
            resolved[query] =
                Place(
                    name = d.getValue("name").jsonPrimitive.content,
                    address = d.text("address"),
                    latitude = d.getValue("latitude").jsonPrimitive.double,
                    longitude = d.getValue("longitude").jsonPrimitive.double,
                    timeZoneId = d.text("timeZone"),
                )
        }
        val access = c.getValue("access").jsonObject
        return BookingContext(
            today = c.getValue("today").jsonPrimitive.content,
            deviceZone = ZoneId.of(c.getValue("deviceZone").jsonPrimitive.content),
            locale = Locale.forLanguageTag(c.getValue("locale").jsonPrimitive.content),
            canEdit = access.getValue("canEdit").jsonPrimitive.boolean,
            canShape = access.getValue("canShape").jsonPrimitive.boolean,
            nodes = nodes,
            plans = plans,
            resolved = resolved,
        )
    }

    fun accept(c: JsonObject): BookingAccept {
        val d = c["accept"] as? JsonObject ?: return BookingAccept.ALL
        return BookingAccept(
            tripDates = d.getValue("tripDates").jsonPrimitive.boolean,
            stops = (d["stops"] as? JsonArray)?.map { it.jsonPrimitive.int }?.toSet(),
        )
    }

    fun draftJson(d: BookingDraft): JsonObject =
        buildJsonObject {
            put("name", d.name)
            put("target", d.target.text)
            put("dayDate", nullable(d.dayDate))
            put("start", iso(d.start))
            put("end", iso(d.end))
            put("place", nullable(d.place?.name))
            put("placeLabel", nullable(d.placeLabel))
            put("placeQuery", nullable(d.placeQuery))
            put("bookingRef", nullable(d.bookingRef))
            put("costMinor", d.costMinor?.let { JsonPrimitive(it) } ?: JsonNull)
            put("currency", nullable(d.currency))
            put("notes", nullable(d.notes))
            put("travelModeToNext", nullable(d.travelModeToNext))
            put("included", d.included)
            put(
                "flags",
                JsonArray(
                    (
                        (if (d.flags.duplicate) listOf("duplicate") else emptyList()) +
                            (if (d.flags.zoneGuessed) listOf("zoneGuessed") else emptyList())
                    ).sorted()
                        .map { JsonPrimitive(it) },
                ),
            )
        }
}

/**
 * Ports of iOS BookingImportTests (ClearlistTests/BookingImportTests.swift), under the same names, against the same vectors
 * (BookingVectors.json). They run on ART through `:compat:device` too. Not ported, because Android has no App Group inbox: the
 * queue and sweep tests (`aQueuedBookingComesBackOldestFirstAndIsAcknowledged`, `oldQueuedFilesAreSwept`), the PDF file-name
 * test (`inboxRejectsAPathOutsideItsFolder`) and `rowSymbols` (SF Symbol names; the screens map kinds to icons).
 */
class BookingImportTest {
    private val vectors = BookingVectorFile

    // Shared vectors

    @Test
    fun `booking vectors match`() {
        for (row in vectors.rows("prepare")) {
            val result = BookingInbox.prepare(vectors.text(row.getValue("input")))
            val name = row.getValue("name").jsonPrimitive.content
            assertEquals(vectors.text(row.getValue("output")), result.text, "prepare: $name")
            assertEquals(row.getValue("wasCut").jsonPrimitive.boolean, result.wasCut, "prepare wasCut: $name")
        }
        for (row in vectors.rows("placeQuery")) {
            val query =
                BookingText.placeQuery(
                    vectors.place(row["place"]),
                    BookingKind.fromRaw(row.getValue("kind").jsonPrimitive.content)!!,
                )
            assertEquals(row["expect"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content, query, "placeQuery: ${row.getValue("name")}")
        }
        for (row in vectors.rows("cityQuery")) {
            val expected = row["expect"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.content
            assertEquals(expected, BookingText.cityQuery(vectors.place(row["place"])), "cityQuery $row")
        }
        for (element in vectors.root.getValue("zoneCity").jsonArray) {
            val row = element.jsonArray
            val expected = row[1].takeUnless { it is JsonNull }?.jsonPrimitive?.content
            assertEquals(expected, BookingText.zoneCity(row[0].jsonPrimitive.content), "zoneCity ${row[0]}")
        }
        for (row in vectors.rows("bounded")) {
            val bounded = vectors.entry(row.getValue("input").jsonObject).bounded()
            val expected = (row["expect"] as? JsonObject)?.let { vectors.json(vectors.entry(it)) } ?: JsonNull
            assertEquals(expected, vectors.json(bounded), "bounded: ${row.getValue("name")}")
        }
        for (c in vectors.rows("cases")) {
            val name = c.getValue("name").jsonPrimitive.content
            val entries = c.getValue("entries").jsonArray.map { vectors.entry(it.jsonObject) }
            val context = vectors.context(c)
            val expect = c.getValue("expect").jsonObject
            (expect["queries"] as? JsonArray)?.let { queries ->
                assertEquals(queries.map { it.jsonPrimitive.content }, BookingPlaces.queries(entries, context), "$name: queries")
            }
            val expectedDrafts = expect["drafts"] as? JsonArray ?: continue
            val build = BookingPlans.build(entries, context, vectors.accept(c))

            val dates: JsonElement =
                build.tripDates?.let { d ->
                    buildJsonObject {
                        put("firstDay", d.firstDay)
                        put("lastDay", d.lastDay)
                        put("placeQuery", d.placeQuery?.let { JsonPrimitive(it) } ?: JsonNull)
                        put("place", d.place?.let { JsonPrimitive(it.name) } ?: JsonNull)
                        put("city", d.city?.let { JsonPrimitive(it) } ?: JsonNull)
                    }
                } ?: JsonNull
            assertEquals(expect.getValue("tripDates"), dates, "$name: tripDates")

            val stops =
                JsonArray(
                    build.stops.map { s ->
                        buildJsonObject {
                            put("name", s.name)
                            put("placeQuery", s.placeQuery?.let { JsonPrimitive(it) } ?: JsonNull)
                            put("place", s.place?.let { JsonPrimitive(it.name) } ?: JsonNull)
                            put("firstDay", s.firstDay)
                            put("lastDay", s.lastDay)
                        }
                    },
                )
            assertEquals(expect.getValue("stops"), stops, "$name: stops")

            val drafts = build.drafts.map(vectors::draftJson)
            assertEquals(expectedDrafts.size, drafts.size, "$name: draft count\n$drafts")
            for ((actual, want) in drafts.zip(expectedDrafts)) {
                assertEquals(want, actual, "$name: ${want.jsonObject.getValue("name")}")
            }
        }
    }

    // Entries

    @Test
    fun `lenient decoding skips a field not an entry`() {
        val json =
            """
            [{"kind":"FLIGHT","title":"BA","start":{"date":"2026-06-03","time":null,"place":{"name":"LHR","code":7}},"costMinor":"x"},
             {"kind":"spaceship","title":"Ride"}, {"kind":"hotel"}]
            """.trimIndent()
        val array = Json.parseToJsonElement(json).jsonArray
        val decoded = array.map { BookingEntry.fromJson(it) }
        assertEquals(3, decoded.size)
        assertEquals(BookingKind.FLIGHT, decoded[0]?.kind)
        assertEquals("2026-06-03", decoded[0]?.start?.date)
        assertEquals("LHR", decoded[0]?.start?.place?.name)
        assertNull(decoded[0]?.start?.place?.code)
        assertNull(decoded[0]?.costMinor)
        assertEquals(BookingKind.OTHER, decoded[1]?.kind)
        assertNull(decoded[2])
        assertEquals(listOf("BA", "Ride"), BookingEntry.listFromJson(array).map { it.title })
        assertEquals(1500L, BookingEntry.fromJson(Json.parseToJsonElement("""{"title":"T","costMinor":1500}"""))?.costMinor)
    }

    @Test
    fun `departure names drop missing parts`() {
        fun name(
            kind: BookingKind,
            number: String?,
            end: BookingPlace?,
        ): String = BookingText.departName(BookingEntry(kind = kind, title = "x", number = number, end = BookingEndpoint(place = end)))
        assertEquals("Flight BA117 to New York", name(BookingKind.FLIGHT, "BA117", BookingPlace(city = "New York", code = "JFK")))
        assertEquals("Train to Gare du Nord", name(BookingKind.TRAIN, null, BookingPlace(name = "Gare du Nord")))
        assertEquals("Bus 12", name(BookingKind.BUS, "12", null))
        assertEquals("Ferry", name(BookingKind.FERRY, null, null))
        assertEquals("Flight to LHR", name(BookingKind.FLIGHT, null, BookingPlace(name = "Heathrow", code = "LHR")))
    }

    // Mapping details outside the vectors

    private class Vector(
        val entries: List<BookingEntry>,
        val context: BookingContext,
        val accept: BookingAccept,
    )

    private fun vector(name: String): Vector {
        val c = vectors.rows("cases").first { it.getValue("name").jsonPrimitive.content == name }
        return Vector(c.getValue("entries").jsonArray.map { vectors.entry(it.jsonObject) }, vectors.context(c), vectors.accept(c))
    }

    @Test
    fun `connections skip the in between arrival`() {
        val v = vector("connection")
        val names = BookingPlans.build(v.entries, v.context).drafts.map { it.name }
        assertFalse(names.any { it.contains("Doha") && it.startsWith("Arrive") })
        assertTrue("Arrive at Sydney SYD" in names)
    }

    @Test
    fun `a departure without an arrival has no none mode`() {
        val v = vector("date-only-train")
        val drafts = BookingPlans.build(v.entries, v.context).drafts
        assertEquals(1, drafts.size)
        assertNull(drafts[0].travelModeToNext)
        assertEquals("none", BookingPlans.NO_GAP)
    }

    @Test
    fun `a price is only on the first plan of an entry`() {
        val v = vector("london-ny")
        val drafts = BookingPlans.build(v.entries, v.context).drafts
        assertEquals(listOf(BookingRole.DEPART, BookingRole.CHECK_IN), drafts.filter { it.costMinor != null }.map { it.role })
    }

    @Test
    fun `imported plans never touch existing ones`() {
        // The mapping only reads the existing plans (for duplicates); it returns nothing about them.
        val v = vector("duplicate")
        val before = v.context.plans
        BookingPlans.build(v.entries, v.context)
        assertEquals(before, v.context.plans)
    }

    @Test
    fun `re reading the same email starts with everything excluded`() {
        val v = vector("london-ny")
        val first = BookingPlans.build(v.entries, v.context)
        val context = v.context.copy(plans = first.drafts.map { BookingExistingPlan(it.name, it.bookingRef, it.start, it.dayDate) })
        val second = BookingPlans.build(v.entries, context)
        assertEquals(4, second.drafts.size)
        assertTrue(second.drafts.all { it.flags.duplicate && !it.included })
        assertFalse(BookingReview(v.entries, context).canAdd)
    }

    @Test
    fun `trip dates need the right to edit and no dates`() {
        val v = vector("fresh-trip")
        assertNull(BookingPlans.build(v.entries, v.context.copy(canEdit = false)).tripDates)
        val dated =
            v.context.copy(
                nodes =
                    listOf(v.context.nodes[0].copy(firstDay = "2026-06-01", lastDay = "2026-06-09")) + v.context.nodes.drop(1),
            )
        assertNull(BookingPlans.build(v.entries, dated.copy(canEdit = true)).tripDates)
    }

    @Test
    fun `trip dates over 92 days are not proposed`() {
        val v = vector("fresh-trip")
        val entries = v.entries.toMutableList()
        entries[1] = entries[1].copy(end = entries[1].end?.copy(date = "2026-09-30"))
        assertNull(BookingPlans.build(entries, v.context).tripDates)
    }

    @Test
    fun `new trip names it after the city else trip`() {
        val v = vector("fresh-trip")
        val context = BookingContext.newTrip(v.context.today, v.context.deviceZone, resolved = v.context.resolved)
        val build = BookingPlans.build(v.entries, context)
        assertEquals("New York", BookingPlans.newTripName(build))
        val plain = BookingPlans.build(listOf(BookingEntry(kind = BookingKind.EVENT, title = "Show")), context)
        assertEquals("Trip", BookingPlans.newTripName(plain))
    }

    @Test
    fun `same city stops merge when they overlap or touch`() {
        fun hotel(
            city: String,
            from: String,
            to: String,
        ) = BookingEntry(
            kind = BookingKind.HOTEL,
            title = "H $from",
            start =
                BookingEndpoint(
                    from,
                    "15:00",
                    BookingPlace(name = "H $from", city = city, country = "Portugal", timeZone = "Europe/Lisbon"),
                ),
            end = BookingEndpoint(to, "11:00"),
        )
        val v = vector("hotel-outside-stops-owner")
        val entries =
            listOf(
                hotel("Lisbon", "2026-06-10", "2026-06-12"),
                hotel("Lisbon", "2026-06-13", "2026-06-14"),
                hotel("Porto", "2026-06-13", "2026-06-14"),
                hotel("Lisbon", "2026-06-20", "2026-06-21"),
            )
        val context = v.context.copy(nodes = listOf(v.context.nodes[0].copy(lastDay = "2026-06-30")) + v.context.nodes.drop(1))
        val stops = BookingPlans.build(entries, context).stops
        assertEquals(listOf("Lisbon", "Porto", "Lisbon"), stops.map { it.name })
        assertEquals(listOf("2026-06-10", "2026-06-13", "2026-06-20"), stops.map { it.firstDay })
        assertEquals(listOf("2026-06-14", "2026-06-14", "2026-06-21"), stops.map { it.lastDay })
    }

    @Test
    fun `stop proposals need a check out within the day limit`() {
        val v = vector("hotel-outside-stops-owner")
        val entries = v.entries.toMutableList()
        entries[0] = entries[0].copy(end = entries[0].end?.copy(date = "2026-10-30"))
        assertTrue(BookingPlans.build(entries, v.context).stops.isEmpty())
        entries[0] = entries[0].copy(end = null)
        assertTrue(BookingPlans.build(entries, v.context).stops.isEmpty())
    }

    @Test
    fun `a tree at fifty lists takes no more stops`() {
        val v = vector("hotel-outside-stops-owner")
        val nodes = v.context.nodes + (0 until 49).map { BookingNode(id = "s$it", parent = "trip", name = "S$it", order = it + 2) }
        assertTrue(BookingPlans.build(v.entries, v.context.copy(nodes = nodes)).stops.isEmpty())
    }

    // Rules the vectors don't pin one by one (each was found by weakening the rule and seeing nothing fail)

    private fun tripContext(vararg nodes: BookingNode) =
        BookingContext(
            today = "2026-05-20",
            deviceZone = ZoneId.of("Europe/London"),
            canEdit = false,
            canShape = false,
            nodes = nodes.toList(),
        )

    private fun flight(
        number: String,
        from: Triple<String, String, String>,
        to: Triple<String, String, String>,
        fromDay: String,
        fromTime: String,
        toDay: String,
        toTime: String,
    ) = BookingEntry(
        kind = BookingKind.FLIGHT,
        title = number,
        number = number,
        start = BookingEndpoint(fromDay, fromTime, BookingPlace(city = from.first, code = from.second, timeZone = from.third)),
        end = BookingEndpoint(toDay, toTime, BookingPlace(city = to.first, code = to.second, timeZone = to.third)),
    )

    @Test
    fun `placement prefers the stop whose zone matches the endpoint's`() {
        val trip = BookingNode(id = "trip", name = "Trip", firstDay = "2026-06-01", lastDay = "2026-06-05", order = 0)
        val london =
            BookingNode(
                id = "london",
                parent = "trip",
                name = "London",
                zoneId = "Europe/London",
                firstDay = "2026-06-01",
                lastDay = "2026-06-05",
                order = 1,
            )
        val ny =
            BookingNode(
                id = "ny",
                parent = "trip",
                name = "New York",
                zoneId = "America/New_York",
                firstDay = "2026-06-01",
                lastDay = "2026-06-05",
                order = 2,
            )
        val show =
            BookingEntry(
                kind = BookingKind.EVENT,
                title = "Show",
                start = BookingEndpoint("2026-06-03", "19:00", BookingPlace(name = "Theatre", timeZone = "America/New_York")),
            )
        val drafts = BookingPlans.build(listOf(show), tripContext(trip, london, ny)).drafts
        assertEquals(BookingTarget.Node("ny"), drafts.single().target, "Both stops have the day; only New York has the offset")
    }

    @Test
    fun `an untimed draft is a duplicate only on the same day and name`() {
        val trip = BookingNode(id = "trip", name = "Trip", firstDay = "2026-06-01", lastDay = "2026-06-10")
        val show = BookingEntry(kind = BookingKind.EVENT, title = "Show", start = BookingEndpoint("2026-06-03"))

        fun duplicate(plan: BookingExistingPlan) =
            BookingPlans
                .build(listOf(show), tripContext(trip).copy(plans = listOf(plan)))
                .drafts
                .single()
                .flags.duplicate
        assertTrue(duplicate(BookingExistingPlan("show ", dayDate = "2026-06-03")))
        assertFalse(duplicate(BookingExistingPlan("Show", dayDate = "2026-06-04")), "Another day")
        assertFalse(duplicate(BookingExistingPlan("Other", dayDate = "2026-06-03")), "Another name")
        assertFalse(duplicate(BookingExistingPlan("Show", startAt = 1_780_000_000L, dayDate = "2026-06-03")), "A timed plan is no match")
    }

    @Test
    fun `a reference has to match for a duplicate when both sides have one`() {
        val trip = BookingNode(id = "trip", name = "Trip", firstDay = "2026-06-01", lastDay = "2026-06-10")
        val show = BookingEntry(kind = BookingKind.EVENT, title = "Show", reference = "ab12", start = BookingEndpoint("2026-06-03"))

        fun duplicate(ref: String?) =
            BookingPlans
                .build(
                    listOf(show),
                    tripContext(trip).copy(plans = listOf(BookingExistingPlan("Show", ref, null, "2026-06-03"))),
                ).drafts
                .single()
                .flags.duplicate
        assertTrue(duplicate(" AB12"), "Case and edge spaces don't matter")
        assertFalse(duplicate("ZZ99"), "The same name with another reference is another booking")
        assertTrue(duplicate(null), "No reference on one side: the name decides")
    }

    @Test
    fun `a connection is a leave within 24 hours from the same code`() {
        val trip = BookingNode(id = "trip", name = "Trip", firstDay = "2026-06-01", lastDay = "2026-06-10")
        val lhr = Triple("London", "LHR", "Europe/London")
        val doh = Triple("Doha", "DOH", "Asia/Qatar")
        val syd = Triple("Sydney", "SYD", "Australia/Sydney")
        val first = flight("QR1", lhr, doh, "2026-06-03", "00:30", "2026-06-03", "10:00")

        fun arrivals(
            nextTime: String,
            nextDay: String,
        ): Int {
            val next = flight("QR2", doh, syd, nextDay, nextTime, nextDay, "23:00")
            return BookingPlans.build(listOf(first, next), tripContext(trip)).drafts.count {
                it.role == BookingRole.ARRIVE &&
                    it.entryIndex == 0
            }
        }
        assertEquals(0, arrivals("04:00", "2026-06-04"), "18 hours later: a connection, so the in-between arrival goes")
        assertEquals(0, arrivals("10:00", "2026-06-04"), "Exactly 24 hours later is still inside the window")
        assertEquals(1, arrivals("11:00", "2026-06-04"), "25 hours later is a stop-over")
    }

    // Review model

    @Test
    fun `review toggles renames and retargets`() {
        val v = vector("london-ny")
        var review = BookingReview(v.entries, v.context)
        assertEquals(4, review.drafts.size)
        assertEquals(4, review.includedCount)
        assertEquals("Add 4 Plans", review.addLabel)
        val key = review.drafts[1].key
        review = review.setIncluded(key, false)
        assertEquals(3, review.includedCount)
        review = review.rename(key, "  Land at JFK  ")
        assertEquals("Land at JFK", review.drafts[1].name)
        review = review.rename(key, "   ")
        assertEquals("Land at JFK", review.drafts[1].name)
        // Arrival 17:05Z moved to London: 18:05 BST on 06-03, still one of London's days.
        review = review.retarget(key, BookingTarget.Node("london"))
        assertEquals(BookingTarget.Node("london"), review.drafts[1].target)
        assertEquals("2026-06-03", review.drafts[1].dayDate)
        assertEquals("Europe/London", review.drafts[1].zoneId)
        // Check-out on 06-06 does not exist in London's days: it goes to London's Ideas.
        review = review.retarget(review.drafts[3].key, BookingTarget.Node("london"))
        assertNull(review.drafts[3].dayDate)
        assertNotNull(review.drafts[3].start)
        for (i in 0..3) review = review.setIncluded(review.drafts[i].key, false)
        assertFalse(review.canAdd)
        assertEquals("Add Plans", review.addLabel)
    }

    @Test
    fun `review labels`() {
        assertEquals("Add 1 Plan", BookingText.addLabel(plans = 1, proposals = 0))
        assertEquals("Add 3 Plans", BookingText.addLabel(plans = 3, proposals = 2))
        assertEquals("Add", BookingText.addLabel(plans = 0, proposals = 1))
        assertEquals("Add Plans", BookingText.addLabel(plans = 0, proposals = 0))
    }

    @Test
    fun `switching a proposal off rebuilds and keeps row edits`() {
        val v = vector("hotel-outside-stops-owner")
        var review = BookingReview(v.entries, v.context)
        assertTrue(review.acceptsStop(0))
        assertEquals(1, review.proposalCount)
        assertTrue(review.drafts.all { it.target == BookingTarget.NewStop(0) })
        val key = review.drafts[0].key
        review = review.setIncluded(key, false).retarget(key, BookingTarget.NewStop(0)).setStop(0, false)
        assertFalse(review.acceptsStop(0))
        assertEquals(0, review.proposalCount)
        assertTrue(review.drafts.all { it.target == BookingTarget.NotInStop })
        assertFalse(review.drafts[0].included)
        assertTrue(review.canAdd)
        review = review.setStop(0, true)
        assertTrue(review.drafts.all { it.target == BookingTarget.NewStop(0) })
    }

    @Test
    fun `switching trip rebuilds against it`() {
        val v = vector("london-ny")
        var review = BookingReview(v.entries, v.context)
        assertNull(review.tripDates)
        review = review.setContext(vector("fresh-trip").context)
        assertEquals("2026-06-03", review.tripDates?.firstDay)
        assertTrue(review.acceptsTripDates)
        review = review.setTripDates(false)
        assertFalse(review.acceptsTripDates)
        assertTrue(review.drafts.all { it.target == BookingTarget.NotInStop })
    }

    // The share text

    @Test
    fun `max text fits the inbox payload`() {
        val text = "中".repeat(20_000)
        val prepared = BookingInbox.prepare(text)
        assertEquals(20_000, prepared.text.length)
        assertFalse(prepared.wasCut)
        val worst = BookingInbox.prepare("😀".repeat(10_000) + "x")
        assertTrue(worst.text.length <= 20_000 && worst.wasCut)
        assertEquals(20_000, worst.text.length, "Whole 2-unit emoji fit exactly; the x is cut")
    }

    // ART and ICU pins

    @Test
    fun `prepare trims only the space and the line feed`() {
        // U+00A0, U+3000 and tab-adjacent ordinary whitespace survive at the ends; only U+0020 and LF go.
        assertEquals("\u00A0a\u3000", BookingInbox.prepare(" \n\u00A0a\u3000 \n").text)
        assertEquals("a b", BookingInbox.prepare("a \t\t b").text, "TAB becomes a space and runs collapse")
        assertEquals("a\n\nb", BookingInbox.prepare("a\n\n\n\n b").text, "Runs of empty lines become one")
        assertEquals("ab", BookingInbox.prepare("a\u200Bb\u202Ec\u0000".replace("c", "")).text, "Hidden scalars go")
        assertEquals("a\u200Db", BookingInbox.prepare("a\u200Db").text, "ZWJ stays")
    }

    @Test
    fun `prepare cuts at a grapheme boundary`() {
        val family = "👨‍👩‍👧‍👦" // 11 UTF-16 units
        val text = "a".repeat(19_995) + family
        val prepared = BookingInbox.prepare(text)
        assertTrue(prepared.wasCut)
        assertEquals("a".repeat(19_995), prepared.text, "The family emoji is never half-kept")
        val fits = BookingInbox.prepare("a".repeat(19_989) + family)
        assertFalse(fits.wasCut)
        assertEquals(20_000, fits.text.length)
    }

    @Test
    fun `haversine uses the 6371000 metre radius`() {
        // London to Paris, about 343.6 km on this sphere.
        val km = BookingPlans.meters(TravelPoint(51.5074, -0.1278), TravelPoint(48.8566, 2.3522)) / 1000
        assertEquals(343.5, km, 0.5)
        assertEquals(0.0, BookingPlans.meters(TravelPoint(1.0, 2.0), TravelPoint(1.0, 2.0)))
        // A quarter of the equator is pi/2 * R.
        assertEquals(Math.PI / 2 * 6_371_000.0, BookingPlans.meters(TravelPoint(0.0, 0.0), TravelPoint(0.0, 90.0)), 1e-6)
    }

    @Test
    fun `the arrival note names the arrival city and its own zone`() {
        val v = vector("london-ny")
        val notes = BookingPlans.build(v.entries, v.context).drafts.mapNotNull { it.notes }
        assertTrue(notes.any { it.contains("Arrives ") && it.endsWith(" time") }, notes.toString())
        assertEquals("Qatar", BookingText.zoneCity("Asia/Qatar"))
        assertEquals("Buenos Aires", BookingText.zoneCity("America/Argentina/Buenos_Aires"))
        assertNull(BookingText.zoneCity("Etc/GMT-3"))
    }
}
