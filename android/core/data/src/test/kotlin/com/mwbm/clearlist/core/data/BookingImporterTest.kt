package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.BookingEndpoint
import com.mwbm.clearlist.core.featureslogic.BookingEntry
import com.mwbm.clearlist.core.featureslogic.BookingKind
import com.mwbm.clearlist.core.featureslogic.BookingPlace
import com.mwbm.clearlist.core.featureslogic.PhotoRedaction
import com.mwbm.clearlist.core.featureslogic.PhotoRedactionRefused
import com.mwbm.clearlist.core.featureslogic.RedactablePhoto
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.BookingImportError
import com.mwbm.clearlist.core.network.BookingResponse
import com.mwbm.clearlist.core.network.RedactPlan
import com.mwbm.clearlist.core.network.ScanBalance
import com.mwbm.clearlist.core.network.ScanLimitError
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseRpc
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The booking import service (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §1.3, §1.8): ports of iOS
 * BookingImportFlowTests' service cases over a scripted backend. Nothing here reaches parse-receipt, Anthropic or any server.
 */
class BookingImporterTest {
    private val london = ZoneId.of("Europe/London")
    private val gb = Locale.UK

    /** 2026-05-20 12:00 UTC, so `today` is 2026-05-20 in London. */
    private val now = Instant.ofEpochSecond(1_779_278_400)

    private class Stub(
        val script: MutableList<() -> BookingResponse>,
    ) {
        val bodies = mutableListOf<JsonObject>()
        val asked = mutableListOf<String>()
        val places = mutableMapOf<String, Place>()
        var pages: Int? = 1
        var firstPage: ByteArray? = byteArrayOf(1, 2, 3)

        /** The text the device read from the PDF (DV-03); null is a scan with no text. */
        var pdfText: String? = null

        /** Whether photos are painted (a plan that finds nothing to paint); off, the backend is as built with no redaction at all. */
        var redacts = true
        val painted = mutableListOf<ByteArray>()

        fun backend(now: Instant) = if (redacts) redacting(now) else plain(now)

        private fun plain(now: Instant) =
            BookingBackend(
                isSignedIn = { true },
                parse = { body ->
                    bodies += body
                    if (script.isEmpty()) throw IOException("offline")
                    script.removeAt(0)()
                },
                pdfPages = { pages },
                firstPageJpeg = { firstPage },
                pdfText = { pdfText },
                now = { now },
            )

        private fun redacting(now: Instant) =
            BookingBackend(
                isSignedIn = { true },
                parse = { body ->
                    bodies += body
                    if (script.isEmpty()) throw IOException("offline")
                    script.removeAt(0)()
                },
                resolvePlace = { query ->
                    asked += query
                    places[query]
                },
                pdfPages = { pages },
                firstPageJpeg = { firstPage },
                pdfText = { pdfText },
                now = { now },
                redaction = PhotoRedaction { RedactPlan(1, emptyList(), "0758d3e6bad84d88a95f4c36403d7d44") },
                redactable = { jpeg ->
                    object : RedactablePhoto {
                        override val lines: List<String> = listOf("ELECTRONIC TICKET", "BOOKING REF", "K8DPQ2")

                        override suspend fun paint(plan: RedactPlan): ByteArray = (jpeg + byteArrayOf(7)).also { painted += it }
                    }
                },
            )
    }

    private fun place(name: String) = BookingPlace(name = name, city = "London", country = "United Kingdom", timeZone = "Europe/London")

    private fun hotelAndDinner(): List<BookingEntry> {
        val zetter = place("The Zetter Townhouse")
        return listOf(
            BookingEntry(
                BookingKind.HOTEL,
                "The Zetter Townhouse",
                reference = "ZT4821",
                start = BookingEndpoint("2026-06-02", "15:00", zetter),
                end = BookingEndpoint("2026-06-04", "11:00", zetter),
            ),
            BookingEntry(BookingKind.RESTAURANT, "Dinner at Brat", start = BookingEndpoint("2026-06-03", "20:00", place("Brat"))),
        )
    }

    private fun entryJson(entry: BookingEntry): JsonObject =
        buildJsonObject {
            put("kind", entry.kind.raw)
            put("title", entry.title)
            put("reference", entry.reference?.let(::JsonPrimitive) ?: JsonNull)
            put("details", entry.details?.let(::JsonPrimitive) ?: JsonNull)
            for ((key, endpoint) in listOf("start" to entry.start, "end" to entry.end)) {
                put(
                    key,
                    endpoint?.let { e ->
                        buildJsonObject {
                            put("date", e.date?.let(::JsonPrimitive) ?: JsonNull)
                            put("time", e.time?.let(::JsonPrimitive) ?: JsonNull)
                            put(
                                "place",
                                e.place?.let { p ->
                                    buildJsonObject {
                                        put("name", p.name?.let(::JsonPrimitive) ?: JsonNull)
                                        put("address", p.address?.let(::JsonPrimitive) ?: JsonNull)
                                        put("city", p.city?.let(::JsonPrimitive) ?: JsonNull)
                                        put("country", p.country?.let(::JsonPrimitive) ?: JsonNull)
                                        put("code", p.code?.let(::JsonPrimitive) ?: JsonNull)
                                        put("timeZone", p.timeZone?.let(::JsonPrimitive) ?: JsonNull)
                                    }
                                } ?: JsonNull,
                            )
                        }
                    } ?: JsonNull,
                )
            }
        }

    private fun reply(
        entries: List<BookingEntry>,
        truncated: Boolean = false,
    ): () -> BookingResponse = { BookingResponse(JsonArray(entries.map(::entryJson)), truncated, ScanBalance.of(3)) }

    private fun failing(error: Exception): () -> BookingResponse = { throw error }

    private val long = "Booking confirmation for The Zetter Townhouse, 2 June"

    private suspend fun read(
        stub: Stub,
        source: BookingSource,
        trip: Pair<String, String>? = null,
    ) = BookingImporter(stub.backend(now)).read(source, trip, london, gb)

    @Test
    fun `read sends only the prepared text and the trip window`() =
        runTest {
            val stub = Stub(mutableListOf(reply(hotelAndDinner())))
            val raw = "Booking​ confirmation‮   for The Zetter Townhouse\r\nCheck-in 2 June"
            val outcome = read(stub, BookingSource.Text(raw), "2026-06-01" to "2026-06-04")
            val result = assertNotNull((outcome as? BookingReadOutcome.Read)?.read, "$outcome")
            assertEquals(2, result.entries.size)
            assertFalse(result.wasCut || result.firstPageOnly || result.truncated)
            val body = stub.bodies.single()
            assertEquals("Booking confirmation for The Zetter Townhouse\nCheck-in 2 June", body["text"]?.jsonPrimitive?.content)
            assertEquals("2026-05-20", body["today"]?.jsonPrimitive?.content)
            assertEquals("2026-06-01", body["tripStart"]?.jsonPrimitive?.content)
            assertEquals("en-GB", body["locale"]?.jsonPrimitive?.content)
        }

    @Test
    fun `text too short never calls the server`() =
        runTest {
            val stub = Stub(mutableListOf())
            assertEquals(
                BookingReadOutcome.Failed("Paste the whole confirmation email.", false),
                read(stub, BookingSource.Text("too short")),
            )
            assertTrue(stub.bodies.isEmpty())
        }

    @Test
    fun `a pdf with usable text goes as booking text and one without goes as a painted page 1, never as bytes`() =
        runTest {
            assertEquals(BookingPdf.Inspection.FIRST_PAGE_ONLY, BookingPdf.decide(1, 4_500_001))
            val layer = "Booking confirmation for The Zetter Townhouse. Check-in 2 June 2026, check-out 4 June 2026. Reference K8DPQ2."
            for (pages in listOf(3, 11)) {
                val withText =
                    Stub(mutableListOf(reply(hotelAndDinner()))).apply {
                        this.pages = pages
                        pdfText = layer
                    }
                val outcome = read(withText, BookingSource.Pdf(ByteArray(10)))
                assertFalse((outcome as BookingReadOutcome.Read).read.firstPageOnly)
                assertEquals(layer, withText.bodies[0]["text"]?.jsonPrimitive?.content)
                assertTrue("pdfBase64" !in withText.bodies[0] && "imageBase64" !in withText.bodies[0])
            }
            for (text in listOf(null, "12", "* # - ".repeat(60))) {
                val scan =
                    Stub(mutableListOf(reply(hotelAndDinner()))).apply {
                        pages = 3
                        pdfText = text
                    }
                val outcome = read(scan, BookingSource.Pdf(ByteArray(10)))
                assertTrue((outcome as BookingReadOutcome.Read).read.firstPageOnly)
                assertTrue("imageBase64" in scan.bodies[0] && "pdfBase64" !in scan.bodies[0] && "text" !in scan.bodies[0])
                assertTrue("ocrText" in scan.bodies[0] && "redaction" in scan.bodies[0])
            }
        }

    @Test
    fun `the text-layer threshold needs enough characters that are mostly letters and digits`() {
        val ok = "Booking confirmation for The Zetter Townhouse. Check-in 2 June 2026, check-out 4 June 2026. Reference K8DPQ2."
        assertTrue(BookingPdfText.isUsable(ok))
        assertFalse(BookingPdfText.isUsable("Page 1 of 2"))
        assertFalse(BookingPdfText.isUsable(null))
        assertFalse(BookingPdfText.isUsable("* # - ".repeat(60)))
        assertFalse(BookingPdfText.isUsable(" \n".repeat(200)))
        assertEquals(60, BookingPdfText.MIN_CHARACTERS)
    }

    @Test
    fun `a locked or damaged pdf never reaches the server`() =
        runTest {
            val stub = Stub(mutableListOf(reply(hotelAndDinner()))).apply { pages = null }
            assertEquals(BookingPdf.Inspection.UNREADABLE, BookingPdf.inspect(null, 10))
            assertEquals(BookingPdf.Inspection.UNREADABLE, BookingPdf.inspect(0, 10))
            assertEquals(
                BookingReadOutcome.Failed("This PDF is locked or damaged, so it can't be read.", false),
                read(stub, BookingSource.Pdf(ByteArray(10))),
            )
            assertTrue(stub.bodies.isEmpty())
            // A long PDF whose first page can't be drawn is the same.
            val unrendered =
                Stub(mutableListOf()).apply {
                    pages = 12
                    firstPage = null
                }
            assertEquals(
                BookingReadOutcome.Failed("This PDF is locked or damaged, so it can't be read.", false),
                read(unrendered, BookingSource.Pdf(ByteArray(10))),
            )
            assertTrue(unrendered.bodies.isEmpty())
        }

    @Test
    fun `an image's 413 is refunded and shown, not retried`() =
        runTest {
            val photoTooLarge = Stub(mutableListOf(failing(SupabaseError.Http(413, "Booking photo is too large."))))
            assertEquals(
                BookingReadOutcome.Failed("Booking photo is too large.", true),
                read(photoTooLarge, BookingSource.Image(byteArrayOf(1))),
            )
            assertEquals(1, photoTooLarge.bodies.size)
        }

    @Test
    fun `a failed or empty reply becomes a message and says whether the scan came back`() =
        runTest {
            suspend fun outcome(script: () -> BookingResponse) = read(Stub(mutableListOf(script)), BookingSource.Text(long))
            assertEquals(
                BookingReadOutcome.Failed("Couldn't read this booking.", true),
                outcome(failing(SupabaseError.Http(422, "Couldn't read this booking."))),
            )
            assertEquals(
                BookingReadOutcome.Failed("Booking reading is temporarily unavailable.", true),
                outcome(failing(SupabaseError.Http(502, "Booking reading is temporarily unavailable."))),
            )
            assertEquals(
                BookingReadOutcome.Failed("Reading the booking timed out. Please try again.", true),
                outcome(failing(SupabaseError.Http(504, "Reading the booking timed out. Please try again."))),
            )
            assertEquals(
                BookingReadOutcome.Failed("Couldn't reach ClearList. Check your connection and try again.", false),
                outcome(failing(IOException("timed out"))),
            )
            assertEquals(
                BookingReadOutcome.Failed("Booking import isn't available yet.", false),
                outcome(failing(BookingImportError.Unavailable())),
            )
            assertEquals(BookingReadOutcome.Failed("Couldn't find a booking in this.", false), outcome(reply(emptyList())))
            // Entries the bounds drop leave nothing to review.
            assertEquals(
                BookingReadOutcome.Failed("Couldn't find a booking in this.", false),
                outcome(reply(listOf(BookingEntry(BookingKind.HOTEL, "​‮")))),
            )
            val limit =
                outcome(
                    failing(ScanLimitError(ScanBalance.of(0), "You've used your 4 free AI scans this month.")),
                ) as BookingReadOutcome.Failed
            assertFalse(limit.refunded)
            assertTrue(limit.message.startsWith("You've used your 4 free AI scans this month."))
        }

    @Test
    fun `the refund line is for 413, 422, 502 and 504 and nothing else`() {
        for (status in listOf(413, 422, 502, 504)) {
            assertTrue(BookingImporter.failure(SupabaseError.Http(status, "x")).refunded, "HTTP $status")
        }
        for (status in listOf(401, 403, 500)) {
            assertFalse(BookingImporter.failure(SupabaseError.Http(status, "x")).refunded, "HTTP $status")
        }
        assertFalse(BookingImporter.failure(SupabaseError.RateLimited("Slow down")).refunded)
        assertEquals("HTTP 502", BookingImporter.failure(SupabaseError.Http(502, "  ")).message)
        assertEquals(
            SupabaseError.ACCOUNT_UNAVAILABLE_MESSAGE,
            BookingImporter.failure(SupabaseError.Http(403, SupabaseError.ACCOUNT_UNAVAILABLE)).message,
        )
    }

    @Test
    fun `a photo goes painted with its OCR text and the plan's digest, and a pdf with a text layer goes as text`() =
        runTest {
            val photo = Stub(mutableListOf(reply(hotelAndDinner())))
            assertTrue(read(photo, BookingSource.Image(byteArrayOf(1, 2, 3))) is BookingReadOutcome.Read)
            val body = photo.bodies.single()
            assertEquals(
                java.util.Base64
                    .getEncoder()
                    .encodeToString(byteArrayOf(1, 2, 3, 7)),
                body["imageBase64"]?.jsonPrimitive?.content,
            )
            assertEquals("ELECTRONIC TICKET\nBOOKING REF\nK8DPQ2", body["ocrText"]?.jsonPrimitive?.content)
            assertEquals(
                "0758d3e6bad84d88a95f4c36403d7d44",
                body["redaction"]
                    ?.jsonObject
                    ?.get("digest")
                    ?.jsonPrimitive
                    ?.content,
            )
            assertEquals(
                1,
                body["redaction"]
                    ?.jsonObject
                    ?.get("version")
                    ?.jsonPrimitive
                    ?.int,
            )

            val pdf =
                Stub(mutableListOf(reply(hotelAndDinner()))).apply {
                    pdfText = "Booking confirmation for The Zetter Townhouse. Check-in 2 June 2026. Reference K8DPQ2 and more words."
                }
            assertTrue(read(pdf, BookingSource.Pdf(ByteArray(10))) is BookingReadOutcome.Read)
            assertTrue("text" in pdf.bodies.single() && "ocrText" !in pdf.bodies.single() && "pdfBase64" !in pdf.bodies.single())

            // A PDF with no text: page 1 is a photo, painted.
            val long = Stub(mutableListOf(reply(hotelAndDinner()))).apply { pages = 11 }
            assertTrue(read(long, BookingSource.Pdf(ByteArray(10))) is BookingReadOutcome.Read)
            assertTrue("ocrText" in long.bodies.single() && "redaction" in long.bodies.single())
        }

    @Test
    fun `a photo that can't be painted is not sent, and the person is told`() =
        runTest {
            val stub = Stub(mutableListOf(reply(hotelAndDinner()))).apply { redacts = false }
            assertEquals(
                BookingReadOutcome.Failed(PhotoRedactionRefused.MESSAGE, refunded = false),
                read(stub, BookingSource.Image(byteArrayOf(1, 2, 3))),
            )
            assertTrue(stub.bodies.isEmpty())
        }

    @Test
    fun `truncated replies are flagged`() =
        runTest {
            val outcome = read(Stub(mutableListOf(reply(hotelAndDinner(), truncated = true))), BookingSource.Image(byteArrayOf(1, 2, 3)))
            assertTrue((outcome as BookingReadOutcome.Read).read.truncated)
        }

    @Test
    fun `places are asked at most eight times a import, one at a time, and a query is asked once`() =
        runTest {
            val stub = Stub(mutableListOf())
            stub.places["The Zetter Townhouse, London, United Kingdom"] =
                Place("The Zetter Townhouse", null, 51.52, -0.1, null, "Europe/London")
            val importer = BookingImporter(stub.backend(now))
            val context =
                com.mwbm.clearlist.core.featureslogic.BookingContext
                    .newTrip("2026-05-20", london, gb)
            val resolved = HashMap<String, Place>()
            val attempted = HashSet<String>()
            importer.resolvePlaces(hotelAndDinner(), context, resolved, attempted)
            val first = stub.asked.toList()
            assertTrue(first.isNotEmpty() && first.size <= 8)
            assertNotNull(resolved["The Zetter Townhouse, London, United Kingdom"])
            importer.resolvePlaces(hotelAndDinner(), context, resolved, attempted)
            assertEquals(first, stub.asked, "asked once, not again for the same import")
            // Many places: the rest of the budget is all there is.
            val many =
                (1..12).map { i ->
                    BookingEntry(
                        BookingKind.EVENT,
                        "Show $i",
                        start = BookingEndpoint("2026-06-0${i % 9 + 1}", "19:00", BookingPlace(name = "Venue $i", city = "London")),
                    )
                }
            val fresh = Stub(mutableListOf())
            BookingImporter(fresh.backend(now)).resolvePlaces(many, context, HashMap(), HashSet())
            assertEquals(8, fresh.asked.size)
            assertEquals(fresh.asked.distinct(), fresh.asked)
        }

    /**
     * "Add to" offers only trips a shared booking can be written into (§1.11; iOS `BookingTripContext.importableTrips`): a trip's root
     * (not a stop), an itinerary (not a plain list), not archived, not a template, and one the person may edit (their own, or shared
     * as owner or editor; never as viewer).
     */
    @Test
    fun `a shared booking is offered only the trips it can be written into`() {
        val trip = ClearList(name = "Spring", layout = TripLayout.ITINERARY)
        val editor = trip.copy(id = UUID.randomUUID(), name = "Editor", isSharedRemotely = true, shareRole = ShareRole.EDITOR)
        val owner = trip.copy(id = UUID.randomUUID(), name = "Owner", isSharedRemotely = true, shareRole = ShareRole.OWNER)
        val refused =
            listOf(
                trip.copy(id = UUID.randomUUID(), name = "Viewer", isSharedRemotely = true, shareRole = ShareRole.VIEWER),
                trip.copy(id = UUID.randomUUID(), name = "Archived", isArchived = true),
                trip.copy(id = UUID.randomUUID(), name = "Template", isTemplate = true),
                trip.copy(id = UUID.randomUUID(), name = "Stop", parentListId = trip.id),
                ClearList(name = "Groceries"),
            )
        assertEquals(
            listOf("Spring", "Editor", "Owner"),
            BookingTripContext.importableTrips(listOf(trip, editor, owner) + refused).map { it.name },
        )
    }

    @Test
    fun `the default trip has the most dated endpoints, then the soonest`() {
        val a = BookingTripContext.Candidate(UUID.randomUUID(), listOf("2026-06-01", "2026-06-02"))
        val b = BookingTripContext.Candidate(UUID.randomUUID(), listOf("2026-06-02", "2026-06-03", "2026-06-04"))
        val entries = hotelAndDinner() // dates 06-02, 06-04, 06-03
        assertEquals(b.id, BookingTripContext.defaultTrip(entries, listOf(a, b), "2026-05-20"))
        val sooner = BookingTripContext.Candidate(UUID.randomUUID(), listOf("2026-05-30", "2026-06-02", "2026-06-03", "2026-06-04"))
        assertEquals(
            sooner.id,
            BookingTripContext.defaultTrip(entries, listOf(b, sooner), "2026-05-20"),
            "a tie goes to the soonest upcoming first day",
        )
        val early = BookingTripContext.Candidate(UUID.randomUUID(), listOf("2026-01-01", "2026-06-02", "2026-06-03", "2026-06-04"))
        assertEquals(b.id, BookingTripContext.defaultTrip(entries, listOf(early, b), "2026-05-20"), "an upcoming trip beats a past one")
        assertNull(
            BookingTripContext.defaultTrip(
                entries,
                listOf(BookingTripContext.Candidate(UUID.randomUUID(), listOf("2027-01-01"))),
                "2026-05-20",
            ),
        )
    }

    @Test
    fun `scan body from the service is what the server accepts`() {
        val body =
            SupabaseRpc.bookingScanBody(
                com.mwbm.clearlist.core.network.BookingScanSource
                    .Text(long),
                "2026-05-20",
                gb,
                null,
                null,
            )
        assertEquals("booking", body["mode"]?.jsonPrimitive?.content)
    }
}
