package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.Place
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** IcsVectors.json ([IcsVectors.JSON]), read as iOS's `IcsVectors` (TripCalendarTests.swift) reads it. */
internal object IcsVectorFile {
    val root: JsonObject by lazy { Json.parseToJsonElement(IcsVectors.JSON).jsonObject }

    val cases: List<JsonObject> get() = root.getValue("cases").jsonArray.map { it.jsonObject }

    fun named(name: String): JsonObject = cases.first { it.getValue("name").jsonPrimitive.content == name }

    private fun JsonObject.text(key: String): String? = this[key]?.takeUnless { it is JsonNull }?.jsonPrimitive?.contentOrNull

    private fun place(value: kotlinx.serialization.json.JsonElement?): Place? {
        val p = value as? JsonObject ?: return null
        return Place(
            name = p.getValue("name").jsonPrimitive.content,
            address = p.text("address"),
            latitude = p.getValue("lat").jsonPrimitive.double,
            longitude = p.getValue("lng").jsonPrimitive.double,
        )
    }

    fun snapshot(row: JsonObject): TripCalendar.Snapshot {
        val trip = row.getValue("trip").jsonObject
        val device = row.getValue("deviceZone").jsonPrimitive.content
        val nodes =
            trip.getValue("nodes").jsonArray.map { element ->
                val n = element.jsonObject
                TripCalendar.Node(
                    id = UUID.fromString(n.getValue("id").jsonPrimitive.content),
                    parent = n.text("parent")?.let(UUID::fromString),
                    name = n.getValue("name").jsonPrimitive.content,
                    zoneId = n.text("zone") ?: device,
                    firstDay = n.text("firstDay"),
                    lastDay = n.text("lastDay"),
                    place = place(n["place"]),
                    order = n.getValue("order").jsonPrimitive.int,
                )
            }
        val plans =
            trip.getValue("plans").jsonArray.map { element ->
                val p = element.jsonObject
                TripCalendar.Plan(
                    id = UUID.fromString(p.getValue("id").jsonPrimitive.content),
                    node = UUID.fromString(p.getValue("node").jsonPrimitive.content),
                    name = p.getValue("name").jsonPrimitive.content,
                    dayDate = p.text("dayDate"),
                    startAt = p.text("startAt")?.let(Instant::parse),
                    endAt = p.text("endAt")?.let(Instant::parse),
                    durationMinutes = p.text("durationMinutes")?.toInt(),
                    place = place(p["place"]),
                    bookingRef = p.text("bookingRef"),
                    costMinor = p.text("costMinor")?.toLong(),
                    currency = p.text("currency"),
                    notes = p.text("notes"),
                    link = p.text("link"),
                    crossedOut =
                        p
                            .getValue("crossedOut")
                            .jsonPrimitive.content
                            .toBoolean(),
                    sortOrder = p.getValue("sortOrder").jsonPrimitive.int,
                )
            }
        return TripCalendar.Snapshot(
            title = row.getValue("title").jsonPrimitive.content,
            exportedAt = Instant.parse(row.getValue("exportedAt").jsonPrimitive.content),
            nodes = nodes,
            plans = plans,
        )
    }

    fun scope(row: JsonObject): TripCalendar.Scope {
        val s = row.getValue("scope").jsonObject
        if (s.getValue("kind").jsonPrimitive.content == "trip") return TripCalendar.Scope.Trip
        return TripCalendar.Scope.Day(UUID.fromString(s.getValue("node").jsonPrimitive.content), s.getValue("day").jsonPrimitive.content)
    }

    fun ics(row: JsonObject): String? = TripCalendar.ics(snapshot(row), scope(row))

    fun expected(row: JsonObject): String? = row.text("ics")
}

/**
 * Ports of iOS TripCalendarTests (ClearlistTests/TripCalendarTests.swift), under the same names, against the same vectors
 * (IcsVectors.json). They run on ART through `:compat:device` too.
 */
class TripCalendarTest {
    private val vectors = IcsVectorFile

    private fun instant(iso: String): Instant = Instant.parse(iso)

    @Test
    fun `ics vectors match`() {
        assertEquals(19, vectors.cases.size)
        for (row in vectors.cases) {
            val name = row.getValue("name").jsonPrimitive.content
            val snapshot = vectors.snapshot(row)
            val scope = vectors.scope(row)
            assertEquals(vectors.expected(row), TripCalendar.ics(snapshot, scope), name)
            val number = (scope as? TripCalendar.Scope.Day)?.let { TripCalendar.dayNumber(it.day, snapshot.nodes) }
            val fileName = row["fileName"]?.takeUnless { it is JsonNull }?.jsonPrimitive?.contentOrNull
            assertEquals(fileName, TripCalendar.fileName(snapshot.title, number), "$name file name")
        }
    }

    @Test
    fun `the normative cases are there`() {
        for (name in listOf("london-day", "two-zones-fall-back", "lord-howe-half-hour", "utc-device")) {
            assertNotNull(vectors.expected(vectors.named(name)), name)
        }
        assertTrue(vectors.named("empty").getValue("ics") is JsonNull, "Only Ideas and crossed-out plans give nothing")
    }

    @Test
    fun `every line is at most 75 octets and ends in CRLF`() {
        for (row in vectors.cases) {
            val ics = vectors.expected(row) ?: continue
            val name = row.getValue("name").jsonPrimitive.content
            assertTrue(ics.endsWith("\r\n"), "$name ends in CRLF")
            val lines = ics.split("\r\n").toMutableList()
            assertTrue(lines.removeAt(lines.size - 1).isEmpty(), "$name: nothing after the last CRLF")
            for (line in lines) {
                assertTrue(line.toByteArray(Charsets.UTF_8).size <= 75, "$name: $line")
                assertTrue(!line.contains('\n') && !line.contains('\r'), "$name: a bare line end")
                assertTrue(line.isNotEmpty(), "$name: an empty line")
            }
            assertFalse(ics.startsWith("\uFEFF"), "No BOM")
        }
    }

    @Test
    fun `folding never splits a scalar`() {
        val long = "SUMMARY:" + "東".repeat(40) + "🗼".repeat(30) + "éx"
        val physical = TripCalendar.fold(long)
        assertTrue(physical.size > 3)
        for ((index, line) in physical.withIndex()) {
            assertTrue(line.toByteArray(Charsets.UTF_8).size <= 75)
            if (index > 0) assertTrue(line.startsWith(" "))
        }
        assertEquals(long, physical.withIndex().joinToString("") { (i, s) -> if (i == 0) s else s.drop(1) }, "Unfolding restores it")
        // 22 three-byte scalars after "SUMMARY:" make 74 octets; the 23rd would make 77.
        val japanese = TripCalendar.fold("SUMMARY:" + "あ".repeat(30))
        assertEquals(8 + 22, japanese[0].codePointCount(0, japanese[0].length))
        assertEquals(74, japanese[0].toByteArray(Charsets.UTF_8).size)
        // Exactly 75 is not folded; 76 is.
        assertEquals(1, TripCalendar.fold("a".repeat(75)).size)
        assertEquals(listOf("a".repeat(75), " a"), TripCalendar.fold("a".repeat(76)))
        // A continuation's leading space counts: 200 ASCII letters fold to 75, then 74 + the space, then the rest.
        assertEquals(listOf("a".repeat(75), " " + "a".repeat(74), " " + "a".repeat(51)), TripCalendar.fold("a".repeat(200)))
        // A four-byte scalar at the edge moves whole to the next line.
        assertEquals(listOf("a".repeat(73), " 🗼"), TripCalendar.fold("a".repeat(73) + "🗼"))
    }

    @Test
    fun `text escapes backslash first`() {
        assertEquals("a\\\\b\\;c\\,d\\ne", TripCalendar.text("a\\b;c,d\ne"))
        assertEquals("\\\\\\;", TripCalendar.text("\\;"), "A backslash is escaped once, not again by the semicolon's")
        assertEquals("one\\ntwo\\nthree\\nfour", TripCalendar.text("one\r\ntwo\rthree\nfour"))
        assertEquals("a b", TripCalendar.text("a\tb"))
        assertEquals("xy", TripCalendar.text("x\u0000\u0007\u000B\u001F\u007F\u0080\u009Fy"))
        assertEquals("quote \" stays", TripCalendar.text("quote \" stays"))
        assertEquals("é 🗼 ・", TripCalendar.text("é 🗼 ・"), "Other scalars are untouched")
    }

    @Test
    fun `uid is the record ID so reexports update`() {
        val trip = vectors.ics(vectors.named("two-zones-fall-back"))!!
        for (id in listOf("55555555-5555-4555-8555-555555555555", "bbbbbbbb-0000-4000-8000-000000000002")) {
            assertTrue(trip.contains("UID:$id\r\n"))
        }
        val london = vectors.named("london-day")
        val dayText = vectors.ics(london)!!
        val tripText = TripCalendar.ics(vectors.snapshot(london), TripCalendar.Scope.Trip)!!
        val uid = "UID:11111111-1111-4111-8111-111111111111\r\n"
        assertTrue(dayText.contains(uid) && tripText.contains(uid), "A plan exported in a day file and in the trip file is one event")
        assertTrue(tripText.contains("UID:aaaaaaaa-0000-4000-8000-000000000001\r\n"), "The stop banner's UID is the node's")
    }

    @Test
    fun `sequence grows with the export time`() {
        val row = vectors.named("london-day")
        val snapshot = vectors.snapshot(row)
        val scope = vectors.scope(row)

        fun sequence(at: String): Int {
            val ics = TripCalendar.ics(snapshot.copy(exportedAt = instant(at)), scope)!!
            return ics
                .split("\r\n")
                .first { it.startsWith("SEQUENCE:") }
                .drop(9)
                .toInt()
        }
        assertEquals(454_200, sequence("2026-11-12T10:00:00Z"))
        assertEquals(454_200, sequence("2026-11-12T10:00:59Z"))
        assertEquals(454_201, sequence("2026-11-12T10:01:00Z"))
        assertEquals(0, sequence("2026-01-01T00:00:00Z"))
        assertEquals(0, sequence("2025-06-01T00:00:00Z"), "Never negative")
    }

    @Test
    fun `vtimezone lists every transition in the span`() {
        val ics = vectors.ics(vectors.named("london-both-transitions"))!!
        val zone = ics.split("BEGIN:VTIMEZONE\r\n")[1].split("END:VTIMEZONE\r\n")[0]
        val expected =
            listOf(
                "TZID:Europe/London",
                "BEGIN:STANDARD",
                "DTSTART:19700101T000000",
                "TZOFFSETFROM:+0000",
                "TZOFFSETTO:+0000",
                "END:STANDARD",
                "BEGIN:DAYLIGHT",
                "DTSTART:20260329T010000",
                "TZOFFSETFROM:+0000",
                "TZOFFSETTO:+0100",
                "END:DAYLIGHT",
                "BEGIN:STANDARD",
                "DTSTART:20261025T020000",
                "TZOFFSETFROM:+0100",
                "TZOFFSETTO:+0000",
                "END:STANDARD",
            ).joinToString("") { "$it\r\n" }
        assertEquals(expected, zone)
        assertEquals(2, ics.split("BEGIN:VTIMEZONE").size, "One VTIMEZONE for the zone")
        // A span with no clock change lists only the first observance.
        val winter = instant("2026-12-01T10:00:00Z").epochSecond
        val lines = TripCalendar.vtimezone("Europe/London", ZoneId.of("Europe/London"), listOf(winter to winter + 3_600))
        assertEquals(1, lines.count { it == "BEGIN:STANDARD" || it == "BEGIN:DAYLIGHT" })
        // Dublin's winter offset is its smallest, so it's STANDARD there too, whatever the DST flag says.
        val dublin = vectors.ics(vectors.named("dublin-both-transitions"))!!
        assertTrue(dublin.contains("BEGIN:DAYLIGHT\r\nDTSTART:20260329T010000\r\nTZOFFSETFROM:+0000\r\nTZOFFSETTO:+0100\r\n"))
        assertTrue(dublin.contains("TZOFFSETFROM:+0100\r\nTZOFFSETTO:+0000\r\nEND:STANDARD"))
        // Offsets: ±HHMM, with seconds only when they exist.
        assertEquals("-0500", TripCalendar.offsetText(-18_000))
        assertEquals("+0000", TripCalendar.offsetText(0))
        assertEquals("+1030", TripCalendar.offsetText(37_800))
        assertEquals("-010641", TripCalendar.offsetText(-4_001))
    }

    @Test
    fun `fixed offset zone writes UTC`() {
        for (id in listOf("UTC", "GMT", "Etc/UTC", "Etc/GMT", "GMT+0900", "+09:00", "UTC-3", "", "Not/AZone")) {
            assertTrue(TripCalendar.isUtcLike(id) || TripCalendar.namedZone(id) == null, id)
        }
        for (id in listOf("Europe/London", "Etc/GMT-3", "America/Argentina/Buenos_Aires", "Asia/Kolkata")) {
            assertFalse(TripCalendar.isUtcLike(id), id)
        }
        val row = vectors.named("fixed-offset-writes-utc")
        val fixed = vectors.ics(row)!!
        assertTrue(fixed.contains("DTSTART:20260602T010000Z\r\n") && fixed.contains("DTEND:20260602T013000Z\r\n"))
        assertTrue(!fixed.contains("VTIMEZONE") && !fixed.contains("TZID"))
        val snapshot = vectors.snapshot(row)
        val unknown = snapshot.copy(nodes = listOf(snapshot.nodes[0].copy(zoneId = "Nowhere/Land")) + snapshot.nodes.drop(1))
        assertTrue(
            TripCalendar.ics(unknown, vectors.scope(row))!!.contains("DTSTART:20260602T010000"),
            "A zone the system doesn't know reads as UTC",
        )
        val etc = vectors.ics(vectors.named("etc-gmt-minus-3"))!!
        assertTrue(etc.contains("TZID:Etc/GMT-3\r\n") && etc.contains("DTSTART;TZID=Etc/GMT-3:20260602T040000"))
    }

    @Test
    fun `ideas and crossed out plans are left out`() {
        val london = vectors.ics(vectors.named("london-day"))!!
        assertFalse(london.contains("Kew Gardens"), "An Idea with a remembered time")
        assertFalse(london.contains("Shard"), "A crossed-out plan")
        assertEquals(3, london.split("BEGIN:VEVENT").size)
        assertNull(vectors.ics(vectors.named("empty")))
        // A checked plan is exported like any other.
        val node = UUID.randomUUID()
        val snapshot =
            TripCalendar.Snapshot(
                title = "T",
                exportedAt = instant("2026-11-12T10:00:00Z"),
                nodes = listOf(TripCalendar.Node(id = node, name = "T", zoneId = "UTC", firstDay = "2026-06-01", lastDay = "2026-06-01")),
                plans = listOf(TripCalendar.Plan(id = UUID.randomUUID(), node = node, name = "Done", dayDate = "2026-06-01")),
            )
        assertTrue(TripCalendar.ics(snapshot, TripCalendar.Scope.Day(node, "2026-06-01"))!!.contains("SUMMARY:Done"))
        assertNull(TripCalendar.ics(snapshot, TripCalendar.Scope.Day(node, "2026-06-02")), "Another day has nothing")
        assertNull(TripCalendar.ics(snapshot, TripCalendar.Scope.Day(UUID.randomUUID(), "2026-06-01")), "Another stop has nothing")
    }

    @Test
    fun `event fields follow the rules`() {
        // Order: stops by first day, then plans by day, untimed before timed, start, sort order.
        val day = vectors.ics(vectors.named("day-scope-zones-and-order"))!!
        val summaries = day.split("\r\n").filter { it.startsWith("SUMMARY:") }
        assertEquals(listOf("SUMMARY:Untimed a", "SUMMARY:Untimed b", "SUMMARY:Earlier", "SUMMARY:Same time b", "SUMMARY:Later"), summaries)
        assertTrue(day.contains("X-WR-CALNAME:Day order · Day 2\r\n"))
        // A zero-length plan has no DTEND; an overnight one ends on the next local day.
        val zero = vectors.ics(vectors.named("zero-length"))!!
        assertTrue(zero.contains("DTSTART;TZID=Europe/London:20260602T100000") && !zero.contains("DTEND;TZID"))
        assertTrue(vectors.ics(vectors.named("overnight"))!!.contains("DTEND;TZID=Europe/London:20260603T023000"))
        // Costs at the ISO exponent, without symbols or grouping.
        assertEquals("24.00 GBP", TripCalendar.costText(2_400, "GBP"))
        assertEquals("0.05 GBP", TripCalendar.costText(5, "GBP"))
        assertEquals("3500 JPY", TripCalendar.costText(3_500, "JPY"))
        assertEquals("12.346 KWD", TripCalendar.costText(12_346, "KWD"))
        assertEquals("-0.500 KWD", TripCalendar.costText(-500, "KWD"))
        assertEquals("1234567.89 USD", TripCalendar.costText(123_456_789, "USD"))
        assertEquals("1.2345 CLF", TripCalendar.costText(12_345, "CLF"))
        // Location: the address follows the name unless it starts with it.
        assertEquals("Tokyo, Japan", TripCalendar.location(Place(name = "Tokyo", address = "Japan", latitude = 0.0, longitude = 0.0)))
        assertEquals("Tokyo", TripCalendar.location(Place(name = "Tokyo", address = "TOKYO, Japan", latitude = 0.0, longitude = 0.0)))
        assertEquals("Tokyo", TripCalendar.location(Place(name = "Tokyo", address = "", latitude = 0.0, longitude = 0.0)))
        assertEquals("Trip · Day 3", TripCalendar.title("Trip", 3))
        assertEquals("Trip", TripCalendar.title("Trip", null))
    }

    @Test
    fun `file name is sanitised`() {
        assertEquals("a-b-c--.ics", TripCalendar.fileName("a/b:c*?", null))
        assertEquals("London weekend - Day 2.ics", TripCalendar.fileName("London weekend", 2))
        assertEquals(
            "a -- b c.ics",
            TripCalendar.fileName("  a \t\n b\u00A0 \u3000c  ", null),
            "Controls become dashes, whitespace runs one space",
        )
        assertEquals("x y.ics", TripCalendar.fileName("x   y", null))
        assertEquals("Trip.ics", TripCalendar.fileName("", null))
        assertEquals("Trip - Day 4.ics", TripCalendar.fileName(" \u3000 ", 4))
        assertEquals("-----.ics", TripCalendar.fileName("\"<>|\\", null))
        assertEquals("n".repeat(60) + ".ics", TripCalendar.fileName("n".repeat(80), null))
        // The cut falls on a grapheme boundary: a family emoji is 7 scalars and never half-kept.
        val family = "👨‍👩‍👧‍👦"
        assertEquals("a".repeat(55), TripCalendar.sanitisedName("a".repeat(55) + family), "55 + 7 scalars is over 60")
        assertEquals("a".repeat(53) + family, TripCalendar.sanitisedName("a".repeat(53) + family))
    }

    // ART and ICU pins: answers the JVM must give as iOS does, so ART (a different ICU, a different Formatter) can be
    // checked against the same text on a device.

    @Test
    fun `GEO prints six decimals as C does whatever the locale`() {
        val saved = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("ar-EG"))
            assertEquals("51.519413", TripCalendar.decimal6(51.519413))
            assertEquals("-0.126957", TripCalendar.decimal6(-0.126957))
            assertEquals("0.000000", TripCalendar.decimal6(0.0))
            assertEquals("-0.000000", TripCalendar.decimal6(-1e-9), "C keeps the sign of a tiny negative")
            assertEquals("0.500000", TripCalendar.decimal6(0.5))
            assertEquals("0.000000", TripCalendar.decimal6(0.0000005), "0.0000005 is just under a half in binary")
            assertEquals("0.000002", TripCalendar.decimal6(0.0000015), "0.0000015 is just over a half in binary")
            assertEquals("179.999999", TripCalendar.decimal6(179.9999994))
            val london = vectors.ics(vectors.named("london-day"))!!
            assertTrue(london.contains("GEO:51.519413;-0.126957\r\n"))
        } finally {
            java.util.Locale.setDefault(saved)
        }
    }

    @Test
    fun `the file name's whitespace is the explicit set`() {
        // Not Char.isWhitespace: it has U+001C-001F (dashes here anyway) and misses NBSP and U+2007; ICU's White_Space has both.
        for (scalar in listOf(0x20, 0xA0, 0x1680, 0x2000, 0x2007, 0x200A, 0x2028, 0x2029, 0x202F, 0x205F, 0x3000)) {
            val s = String(Character.toChars(scalar))
            assertEquals("a b.ics", TripCalendar.fileName("a$s${s}b", null), "U+${scalar.toString(16)}")
        }
        // U+0085 and U+200B are not in the set (U+0085 is a control, so a dash; U+200B stays).
        assertEquals("a-b.ics", TripCalendar.fileName("a\u0085b", null))
        assertEquals("a\u200Bb.ics", TripCalendar.fileName("a\u200Bb", null))
    }

    @Test
    fun `a zone that is not a named region is written as UTC`() {
        for (id in listOf("Z", "UT", "UT+3", "GMT+03:00", "UTC+3", "+0300", "A/B/C/D", "-Asia/Tokyo")) {
            assertTrue(TripCalendar.isUtcLike(id) || TripCalendar.namedZone(id) == null, id)
        }
    }
}
