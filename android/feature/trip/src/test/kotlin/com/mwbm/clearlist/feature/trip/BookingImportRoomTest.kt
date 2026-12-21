package com.mwbm.clearlist.feature.trip

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.data.AiScanConsent
import com.mwbm.clearlist.core.data.AiScanNotice
import com.mwbm.clearlist.core.data.AiScanNoticeStore
import com.mwbm.clearlist.core.data.BookingBackend
import com.mwbm.clearlist.core.data.BookingInboxStore
import com.mwbm.clearlist.core.data.BookingWriter
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ScanAllowance
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.inMemoryClearlistDatabase
import com.mwbm.clearlist.core.featureslogic.BookingTarget
import com.mwbm.clearlist.core.featureslogic.PhotoRedaction
import com.mwbm.clearlist.core.featureslogic.RedactablePhoto
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.BookingResponse
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.RedactPlan
import com.mwbm.clearlist.core.network.ScanBalance
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.feature.receipts.PhotoRedactor
import com.mwbm.clearlist.feature.receipts.ReceiptImages
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.nio.file.Files
import java.time.Clock
import java.time.ZoneOffset
import java.util.TimeZone
import java.util.UUID

/**
 * Import Booking on the seeded "Spring tour" over the real Room store, repositories and sync engine (the engine against its scripted
 * server), with `parse-receipt` and the places lookup scripted: ports of iOS BookingUITests and BookingImportFlowTests (the model and
 * the writes). Nothing reaches a real server, Anthropic or Maps.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB")
class BookingImportRoomTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val account = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    private val seed = TripGallery.seed
    private val london get() = seed.londonStop
    private val paris get() = seed.parisStop
    private val zone = TripGallery.LONDON
    private var previousZone: TimeZone = TimeZone.getDefault()

    private val pasted = "Booking confirmation: The Zetter Townhouse, London. Check-in 15:00, check-out 11:00, reference ZT4821."

    @Before
    fun setZone() {
        previousZone = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        TimeZone.setDefault(previousZone)
        opened.forEach { it.close() }
    }

    private class Import(
        val vm: BookingImportViewModel,
        val store: RoomListStore,
        val inbox: BookingInboxStore,
        val bodies: List<JsonObject>,
        val asked: List<String>,
        val notice: AiScanNoticeStore,
        /** A second import screen over the same store: a new model with its own scripted replies. */
        val again: (List<() -> BookingResponse>) -> BookingImportViewModel,
    ) {
        val state get() = vm.state.value

        suspend fun plans(stop: ClearList): List<ListItem> = store.items(stop.key)
    }

    /** What the scripted `parse-receipt` answers, in order. */
    private class Script(
        val replies: MutableList<() -> BookingResponse>,
    )

    private fun day(offset: Int) = TripGallery.day(offset)

    private fun place(
        name: String,
        city: String,
        zone: String,
    ) = """{"name":"$name","address":null,"city":"$city","country":"X","code":null,"timeZone":"$zone"}"""

    private fun entry(
        kind: String,
        title: String,
        start: String,
        end: String? = null,
        reference: String? = null,
        details: String? = null,
    ) = """{"kind":"$kind","title":${Json.encodeToString(kotlinx.serialization.serializer<String>(), title)},"number":null,
        "reference":${reference?.let { "\"$it\"" } ?: "null"},"start":$start,"end":${end ?: "null"},"costMinor":null,"currency":null,
        "details":${details?.let { Json.encodeToString(kotlinx.serialization.serializer<String>(), it) } ?: "null"}}"""

    private fun endpoint(
        day: String,
        time: String,
        place: String,
    ) = """{"date":"$day","time":"$time","place":$place}"""

    /** The "spring-tour" fixture: a hotel stay in London (check-in on day 1, check-out on day 3), a dinner and an event in Paris. */
    private fun springTour(): String {
        val zetter = place("The Zetter Townhouse", "London", "Europe/London")
        val louvre = place("Louvre Museum", "Paris", "Europe/Paris")
        return """[
            ${entry(
            "hotel",
            "The Zetter Townhouse",
            endpoint(day(0), "15:00", zetter),
            endpoint(day(2), "11:00", zetter),
            "ZT4821",
        )},
            ${entry("restaurant", "Dinner at Brat", endpoint(day(1), "20:00", place("Brat", "London", "Europe/London")))},
            ${entry("event", "Louvre Museum", endpoint(day(3), "10:00", louvre))}]"""
    }

    private fun ok(
        entries: String,
        truncated: Boolean = false,
    ): () -> BookingResponse = { BookingResponse(Json.parseToJsonElement(entries), truncated, ScanBalance.of(3)) }

    private fun refused(
        status: Int,
        message: String,
    ): () -> BookingResponse = { throw SupabaseError.Http(status, message) }

    private suspend fun TestScope.importing(
        target: (ClearList) -> BookingImportTarget = { BookingImportTarget.Trip(it.id) },
        replies: List<() -> BookingResponse> = listOf(ok(springTour())),
        signedIn: Boolean = true,
        places: Map<String, Place> = emptyMap(),
        inbox: BookingInboxStore =
            BookingInboxStore(Files.createTempDirectory("booking-inbox").toFile().resolve("inbox")) { TripGallery.NOW },
        lists: List<ClearList> = seed.lists,
        scoped: Boolean = false,
        /** Called for each place lookup before it answers: a test holds a lookup here. */
        lookup: suspend (String) -> Unit = {},
        /** The phone's zone ([DeviceZone]); the JVM's default zone stays London. */
        phone: java.time.ZoneId = zone,
        /** Existing import tests start past the AI notice; consent tests pass false. */
        noticeAccepted: Boolean = true,
        notice: AiScanNoticeStore = MemoryBookingNotice(Clock.fixed(TripGallery.NOW, ZoneOffset.UTC)),
        body: suspend Import.() -> Unit,
    ) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val db =
            inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler))
                .also { opened += it }
        val store = RoomListStore(db)
        // A shared booking looks at every list the person sees, which are the account's own (backed up under its scope).
        for (list in lists) store.insertList(if (scoped) list.copy(backupAccountScope = account) else list, seed.items.getValue(list.id))
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, account.uppercase())),
                backgroundScope,
            )
        val backend = FakeBackend()
        val engine = SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope)
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
        val now = TripGallery.NOW
        val repository = ListRepository(store, engine, auth, clock = { now })
        val trips = TripRepository(RoomSharedListStore(db), engine, auth, { now }, { zone })
        val bodies = mutableListOf<JsonObject>()
        val asked = mutableListOf<String>()
        val images =
            object : ReceiptImages {
                override suspend fun load(uri: android.net.Uri) = null

                override fun photo(bitmap: android.graphics.Bitmap): com.mwbm.clearlist.core.data.ReceiptPhoto = error("not used")
            }

        fun model(
            to: BookingImportTarget,
            scripted: List<() -> BookingResponse>,
        ): BookingImportViewModel {
            val script = Script(scripted.toMutableList())
            val booking =
                BookingBackend(
                    isSignedIn = { signedIn },
                    parse = { request ->
                        bodies += request
                        if (script.replies.isEmpty()) throw java.io.IOException("offline")
                        script.replies.removeAt(0)()
                    },
                    resolvePlace = { query ->
                        lookup(query)
                        asked += query
                        places[query]
                    },
                    pdfPages = { 1 },
                    firstPageJpeg = { byteArrayOf(1) },
                    pdfText = {
                        "Booking confirmation for The Zetter Townhouse. Check-in 2 June 2026, check-out 4 June 2026. Reference K8DPQ2."
                    },
                    now = { now },
                    // A plan that finds nothing to paint: what is painted is tested in :core:data and :feature:receipts.
                    redaction = PhotoRedaction { RedactPlan(1, emptyList(), "0758d3e6bad84d88a95f4c36403d7d44") },
                    redactable = { jpeg ->
                        object : RedactablePhoto {
                            override val lines: List<String> = listOf("BOOKING")

                            override suspend fun paint(plan: RedactPlan): ByteArray = jpeg
                        }
                    },
                )
            return BookingImportViewModel(
                to,
                BookingFiles(
                    context,
                    images,
                    PhotoRedactor({
                        emptyList()
                    }, { emptyList() }),
                    { _, _, _ ->
                        com.mwbm.clearlist.core.data.inbox
                            .InboxSidecar()
                    },
                ),
                store,
                trips,
                booking,
                inbox,
                BookingWriter(repository, trips, store, { zone }, { now }),
                ScanAllowance(auth, { ScanBalance.of(3) }, backgroundScope),
                auth,
                notice,
                Clock.fixed(now, ZoneOffset.UTC),
                DeviceZone { phone },
            )
        }
        if (noticeAccepted) notice.accept(account.lowercase())
        val vm = model(target(seed.root), replies)
        settle()
        Import(vm, store, inbox, bodies, asked, notice) { scripted ->
            model(BookingImportTarget.Trip(seed.root.id), scripted)
        }.body()
    }

    private class MemoryBookingNotice(
        private val clock: Clock,
    ) : AiScanNoticeStore {
        private val records = mutableMapOf<String, AiScanConsent>()

        override fun record(scope: String) = records[scope]

        override fun accept(scope: String) {
            records[scope] =
                AiScanConsent(accepted = true, timestampMillis = clock.millis(), noticeVersion = AiScanNotice.NOTICE_VERSION)
        }

        override fun forget(scope: String) {
            records -= scope
        }

        fun put(
            scope: String,
            consent: AiScanConsent,
        ) {
            records[scope] = consent
        }
    }

    private fun TestScope.settle() = repeat(SETTLE_PASSES) { runCurrent() }

    private suspend fun TestScope.read(
        import: Import,
        text: String = pasted,
    ) {
        import.vm.setText(text)
        settle()
        import.vm.startReading()
        settle()
    }

    private suspend fun Import.londonPlans() = plans(seed.londonStop).sortedBy { it.startAt }

    @Test
    fun `import from the trip menu reads, reviews and adds the plans to the stops the review named`() =
        runTest {
            importing {
                read(this)
                assertEquals(BookingPhase.REVIEW, state.phase)
                val review = notNull(state.review)
                assertEquals(4, review.drafts.size)
                val targets = review.drafts.map { it.target }
                val londonId = london.id.toString()
                assertEquals(
                    listOf(londonId, londonId, londonId, paris.id.toString()),
                    targets.map { (it as BookingTarget.Node).id },
                )
                assertEquals("Add 4 Plans", review.addLabel)
                // The request is exactly what the contract takes: the prepared text, today, the locale and the trip's days.
                val body = bodies.single()
                assertEquals(pasted, body["text"]?.jsonPrimitive?.content)
                assertEquals(TripGallery.TODAY, body["today"]?.jsonPrimitive?.content)
                assertEquals(day(0), body["tripStart"]?.jsonPrimitive?.content)
                assertEquals(day(4), body["tripEnd"]?.jsonPrimitive?.content)
                assertEquals("en-GB", body["locale"]?.jsonPrimitive?.content)

                // One row left out: Add writes the other three.
                val dinner = review.drafts.first { it.name == "Dinner at Brat" }
                vm.setIncluded(dinner.key, false)
                assertEquals("Add 3 Plans", state.review?.addLabel)
                var added: String? = null
                vm.add { added = "${it.added} to ${it.tripName}" }
                settle()
                assertEquals("3 to Spring tour", added)
                val plans = londonPlans()
                assertTrue(plans.any { it.name == "Check in: The Zetter Townhouse" && it.dayDate == day(0) })
                assertTrue(plans.any { it.name == "Check out: The Zetter Townhouse" && it.dayDate == day(2) })
                assertFalse(plans.any { it.name == "Dinner at Brat" })
                assertEquals(1, plans(paris).count { it.name == "Louvre Museum" })
            }
        }

    @Test
    fun `double tapping Add imports once`() =
        runTest {
            importing {
                read(this)
                var results = 0
                vm.add { results++ }
                vm.add { results++ } // the same frame: nothing has been written yet
                settle()
                vm.add { results++ } // after: Add has run
                settle()
                assertEquals(1, results)
                assertTrue(state.adding)
                assertEquals(1, londonPlans().count { it.name == "Check in: The Zetter Townhouse" })
                assertEquals(1, londonPlans().count { it.name == "Dinner at Brat" })
                assertEquals(1, plans(paris).count { it.name == "Louvre Museum" })
            }
        }

    /**
     * The request's `today` is the phone's date (M9b §3.3): not the app's clock's, which is UTC, nor the JVM's default zone. At 05:21 UTC
     * on the 12th a phone in Los Angeles is still on the evening of the 11th.
     */
    @Test
    fun `the request's today is the phone's date, not the clock's`() =
        runTest {
            importing(phone = java.time.ZoneId.of("America/Los_Angeles")) {
                read(this)
                assertEquals("2026-11-12", TripGallery.TODAY)
                assertEquals("2026-11-11", bodies.single()["today"]?.jsonPrimitive?.content)
            }
        }

    @Test
    fun `imported plans keep their day, their zone and their fields`() =
        runTest {
            importing {
                read(this)
                vm.add {}
                settle()
                val imported = setOf("Check in: The Zetter Townhouse", "Dinner at Brat", "Check out: The Zetter Townhouse")
                val plans = londonPlans().filter { it.name in imported }
                assertEquals(
                    listOf("Check in: The Zetter Townhouse", "Dinner at Brat", "Check out: The Zetter Townhouse"),
                    plans.map { it.name },
                )
                for (plan in plans) assertEquals(plan.name, TripTime.localDate(plan.startAt!!, zone), plan.dayDate)
                assertEquals("ZT4821", plans[0].bookingRef)
                assertEquals(20 * 60, TripTime.minuteOfDay(plans[1].startAt!!, zone))
                assertTrue("an unresolved place keeps its query as the first note line", plans[0].notes.orEmpty().startsWith("📍 "))
                // The trip's other plans were not touched: every plan the seed had still starts when it did (D10: no re-flow).
                val after = plans(london).associateBy { it.id }
                for (original in seed.items.getValue(
                    london.id,
                )) {
                    assertEquals(original.name, original.startAt, after.getValue(original.id).startAt)
                }
            }
        }

    @Test
    fun `reading the same booking again flags every row as already in the trip and starts them excluded`() =
        runTest {
            importing {
                read(this)
                vm.add {}
                settle()
                val second = again(listOf(ok(springTour())))
                second.setText(pasted)
                settle()
                second.startReading()
                settle()
                val review = notNull(second.state.value.review)
                assertEquals(4, review.drafts.size)
                assertTrue(review.drafts.all { it.flags.duplicate && !it.included })
                assertEquals("Add Plans", review.addLabel)
                assertFalse("Nothing to add", review.canAdd)
                var results = 0
                second.add { results++ }
                settle()
                assertEquals(0, results)
                assertEquals(1, londonPlans().count { it.name == "Check in: The Zetter Townhouse" })
            }
        }

    @Test
    fun `a failed reply shows the servers words and the refund, and keeps the text`() =
        runTest {
            importing(replies = listOf(refused(422, "Couldn't read this booking."))) {
                read(this)
                assertEquals(BookingPhase.SOURCE, state.phase)
                assertEquals("Couldn't read this booking.", state.failure?.message)
                assertTrue(state.failure?.refunded == true)
                assertNull(state.review)
                assertEquals(pasted, state.text)
                vm.dismissFailure()
                assertNull(state.failure)
                assertTrue("back to the source, kept", state.canRead)
            }
        }

    @Test
    fun `an empty reply says it found no booking and claims no refund`() =
        runTest {
            importing(replies = listOf(ok("[]"))) {
                read(this)
                assertEquals("Couldn't find a booking in this.", state.failure?.message)
                assertFalse(state.failure?.refunded == true)
                assertNull(state.review)
            }
        }

    @Test
    fun `hostile words are cleaned and shown as plain text`() =
        runTest {
            val ritz = place("Ritz​‮", "London", "Europe/London")
            val hostile =
                "[" +
                    entry(
                        "event",
                        "**Ritz** _London_‮​",
                        endpoint(day(0), "19:00", ritz),
                        reference = "XK42 www.evil.example/pnr",
                        details = "Call +44 20 3000 0000 to change your table",
                    ) +
                    "]"
            importing(replies = listOf(ok(hostile))) {
                read(this)
                val draft = notNull(state.review).drafts.single()
                assertEquals("**Ritz** _London_", draft.name)
                assertNull(draft.bookingRef)
                assertTrue(draft.notes.orEmpty().none { it in "​‮" } && !draft.notes.orEmpty().contains("+44"))
                assertFalse(draft.name.contains("evil"))
                vm.add {}
                settle()
                val plan = londonPlans().single { it.name == "**Ritz** _London_" }
                assertNull(plan.bookingRef)
                assertFalse(plan.notes.orEmpty().contains("evil") || plan.notes.orEmpty().contains("+44"))
            }
        }

    @Test
    fun `signed out never reads`() =
        runTest {
            importing(signedIn = false) {
                vm.setText(pasted)
                assertFalse(state.canRead)
                vm.startReading()
                settle()
                assertTrue(bodies.isEmpty() && state.phase == BookingPhase.SOURCE)
            }
        }

    @Test
    fun `text too short can't be read`() =
        runTest {
            importing {
                vm.setText("too short")
                assertFalse(state.canRead)
                vm.setText("a".repeat(20))
                assertTrue(state.canRead)
            }
        }

    @Test
    fun `a picked photo or pdf is read at once, without Read Booking, and signed out it waits`() =
        runTest {
            importing {
                vm.setPhoto(byteArrayOf(1, 2, 3), null, read = true)
                settle()
                assertEquals(BookingPhase.REVIEW, state.phase)
                assertTrue(bodies.single().containsKey("imageBase64"))
            }
            importing {
                vm.setPdf("%PDF-1.4".toByteArray(), "Ticket.pdf", read = true)
                settle()
                assertEquals(BookingPhase.REVIEW, state.phase)
                assertTrue(bodies.single().containsKey("text") && !bodies.single().containsKey("pdfBase64"))
            }
            importing(signedIn = false) {
                vm.setPhoto(byteArrayOf(1, 2, 3), null, read = true)
                settle()
                assertTrue(bodies.isEmpty() && state.phase == BookingPhase.SOURCE && state.file != null)
            }
        }

    @Test
    fun `an accepted stop is created before its plans`() =
        runTest {
            val lutetia = place("Hôtel Lutetia", "Paris", "Europe/Paris")
            val hotel = "[" + entry("hotel", "Hôtel Lutetia", endpoint(day(7), "15:00", lutetia), endpoint(day(9), "11:00", lutetia)) + "]"
            val longer = seed.root.copy(eventEndDate = TripTime.noon(day(10), zone))
            importing(replies = listOf(ok(hotel)), lists = seed.lists.map { if (it.id == longer.id) longer else it }) {
                read(this)
                val review = notNull(state.review)
                assertEquals(1, review.stops.size)
                assertEquals("Paris", review.stops[0].name)
                var result: Int? = null
                vm.add { result = it.added }
                settle()
                assertEquals(2, result)
                val created =
                    store
                        .observeTree(seed.root.id, account)
                        .first()
                        .filter { it.name == "Paris" && it.id != paris.id }
                        .single()
                assertEquals(seed.root.id, created.parentListId)
                assertEquals(listOf("Check in: Hôtel Lutetia", "Check out: Hôtel Lutetia"), plans(created).map { it.name }.sorted())
            }
        }

    /** A place lookup held until the test lets it go. */
    private class PlaceGate {
        var closed = false
        var holding = false
        private val latch = CompletableDeferred<Unit>()

        suspend fun pass(query: String) {
            if (!closed) return
            holding = true
            latch.await()
        }

        fun open() {
            closed = false
            latch.complete(Unit)
        }
    }

    /**
     * Port of iOS `BookingImportFlowTests.addWaitsWhileAnotherTripIsPreparedAndALateRebuildNeverWins` (M9b T8 finding 2). "Add to" another
     * trip looks up that trip's places first. Until its review is rebuilt, the one on screen is the old trip's, so Add waits; and a choice
     * overtaken while its places were looked up never replaces the review of the trip chosen after it (which would write New Trip's
     * dates into Spring).
     */
    @Test
    fun `Add waits while another trip is prepared and a late rebuild never wins`() =
        runTest {
            val inbox = BookingInboxStore(Files.createTempDirectory("booking-inbox").toFile().resolve("inbox")) { TripGallery.NOW }
            val shared = notNull(inbox.enqueue(pasted, null, null, account))
            val gate = PlaceGate()
            importing(target = { BookingImportTarget.Shared(shared.id) }, inbox = inbox, scoped = true, lookup = gate::pass) {
                vm.startReading()
                settle()
                assertEquals(BookingTripChoice.Existing(seed.root.id), state.tripChoice)
                assertNull(state.review!!.tripDates)
                val before = store.activeLists(account).first().single { it.id == seed.root.id }
                val plansBefore = londonPlans().size

                // New Trip asks for the trip-dates city, which nobody has looked up yet: hold that lookup.
                gate.closed = true
                vm.choose(BookingTripChoice.NewTrip)
                settle()
                assertTrue("the lookup is held", gate.holding)
                assertTrue(state.findingPlaces)
                assertEquals(BookingTripChoice.NewTrip, state.tripChoice)
                var added: com.mwbm.clearlist.core.data.BookingAddResult? = null
                vm.add { added = it }
                settle()
                assertNull("the review on screen is still Spring's: Add waits", added)
                assertFalse(state.adding)
                assertEquals(plansBefore, londonPlans().size)

                // Back to Spring before New Trip's lookup returns: Spring's places are known, so it is ready at once.
                vm.choose(BookingTripChoice.Existing(seed.root.id))
                settle()
                assertEquals(BookingTripChoice.Existing(seed.root.id), state.tripChoice)
                assertFalse(state.findingPlaces)
                gate.open()
                settle()
                assertEquals(BookingTripChoice.Existing(seed.root.id), state.tripChoice)
                assertFalse(state.findingPlaces)
                assertNull("New Trip's late rebuild didn't replace Spring's review", state.review!!.tripDates)

                vm.add { added = it }
                settle()
                assertEquals(4, added?.added)
                val after = store.activeLists(account).first().single { it.id == seed.root.id }
                assertEquals("Spring keeps its dates", before.eventDate to before.eventEndDate, after.eventDate to after.eventEndDate)
            }
        }

    @Test
    fun `a shared booking is read from its text, goes to the trip that holds its dates and is acknowledged only by Add`() =
        runTest {
            val inbox = BookingInboxStore(Files.createTempDirectory("booking-inbox").toFile().resolve("inbox")) { TripGallery.NOW }
            val shared = notNull(inbox.enqueue(pasted, null, null, account))
            importing(target = { BookingImportTarget.Shared(shared.id) }, inbox = inbox, scoped = true) {
                assertEquals(pasted, state.text)
                assertTrue(state.canRead && state.isShared)
                vm.startReading()
                settle()
                assertEquals("the shared text is what is sent", pasted, bodies.single()["text"]?.jsonPrimitive?.content)
                assertEquals("the trip whose days hold the dates", BookingTripChoice.Existing(seed.root.id), state.tripChoice)
                notNull(inbox.entry(shared.id, account), "reading alone leaves the entry in the inbox")
                var added = 0
                vm.add { added = it.added }
                settle()
                assertEquals(4, added)
                assertNull("Add acknowledges it once", inbox.entry(shared.id, account))
            }
        }

    @Test
    fun `a shared booking with no trip that holds its dates goes to a new trip named for the city, with the proposed dates`() =
        runTest {
            val inbox = BookingInboxStore(Files.createTempDirectory("booking-inbox").toFile().resolve("inbox")) { TripGallery.NOW }
            val shared = notNull(inbox.enqueue(pasted, null, null, account))
            val zetter = place("The Zetter Townhouse", "London", "Europe/London")
            val farAway =
                "[" +
                    entry(
                        "hotel",
                        "The Zetter Townhouse",
                        endpoint("2027-03-02", "15:00", zetter),
                        endpoint("2027-03-04", "11:00", zetter),
                    ) +
                    "]"
            val places =
                mapOf(
                    "The Zetter Townhouse, London, X" to Place("The Zetter Townhouse", "London", 51.52, -0.1, null, "Europe/London"),
                )
            importing(target = {
                BookingImportTarget.Shared(shared.id)
            }, inbox = inbox, replies = listOf(ok(farAway)), places = places, scoped = true) {
                vm.startReading()
                settle()
                assertEquals(BookingTripChoice.NewTrip, state.tripChoice)
                val review = notNull(state.review)
                assertTrue(review.acceptsTripDates)
                assertEquals("London", review.tripDates?.city)
                var added: Pair<Int, String>? = null
                vm.add { added = it.added to it.tripName }
                settle()
                assertEquals(2 to "London", added)
                val trip =
                    store.activeLists(account).first().single {
                        it.name == "London" &&
                            it.parentListId == null &&
                            it.id != seed.root.id
                    }
                assertEquals("itinerary", trip.layout)
                assertEquals("2027-03-02", TripTime.localDate(trip.eventDate!!, zone))
                assertEquals("2027-03-04", TripTime.localDate(trip.eventEndDate!!, zone))
            }
        }

    @Test
    fun `discarding a shared booking acknowledges it and deletes its pdf, and keeping it for later leaves it`() =
        runTest {
            val inbox = BookingInboxStore(Files.createTempDirectory("booking-inbox").toFile().resolve("inbox")) { TripGallery.NOW }
            val withPdf = notNull(inbox.enqueue(null, "%PDF-1.4".toByteArray(), "Ticket.pdf", account))
            val kept = notNull(inbox.enqueue(pasted, null, null, account))
            importing(target = { BookingImportTarget.Shared(withPdf.id) }, inbox = inbox) {
                assertEquals("Ticket.pdf", state.file?.name)
                assertTrue(state.file?.isPdf == true && state.canRead)
                vm.discardShared()
                assertNull(inbox.entry(withPdf.id, account))
                assertNull(inbox.pdf(withPdf))
            }
            importing(target = { BookingImportTarget.Shared(kept.id) }, inbox = inbox) {
                // Keep for Later closes the screen and touches nothing.
                notNull(inbox.entry(kept.id, account))
            }
        }

    @Test
    fun `a shared booking that is gone closes the screen`() =
        runTest {
            importing(target = { BookingImportTarget.Shared(UUID.randomUUID().toString()) }) { assertTrue(state.gone) }
        }

    @Test
    fun `booking sends nothing before consent, and Cancel sends nothing`() =
        runTest {
            importing(noticeAccepted = false) {
                vm.setText(pasted)
                settle()
                vm.startReading()
                settle()
                assertTrue(state.noticePending)
                assertTrue("no upload before consent", bodies.isEmpty())
                vm.cancelNotice()
                settle()
                assertFalse(state.noticePending)
                assertTrue(bodies.isEmpty())
                assertFalse(notice.isAccepted(account.lowercase()))
            }
        }

    @Test
    fun `Continue records consent with timestamp and noticeVersion, then uploads`() =
        runTest {
            importing(noticeAccepted = false) {
                vm.setText(pasted)
                settle()
                vm.startReading()
                settle()
                assertTrue(bodies.isEmpty())
                vm.continueNotice()
                settle()
                assertFalse(state.noticePending)
                assertTrue(bodies.isNotEmpty())
                val record = notice.record(account.lowercase())
                assertTrue(record != null && record.accepted)
                assertEquals(TripGallery.NOW.toEpochMilli(), record!!.timestampMillis)
                assertEquals(AiScanNotice.NOTICE_VERSION, record.noticeVersion)
            }
        }

    @Test
    fun `withdrawing re-gates booking, and a legacy or older notice version re-prompts`() =
        runTest {
            importing(noticeAccepted = false) {
                notice.accept(account.lowercase())
                vm.setText(pasted)
                settle()
                vm.startReading()
                settle()
                assertTrue(bodies.isNotEmpty())
                AiScanNotice.forget(account, notice)
                assertTrue(AiScanNotice.needed(account, notice))
                val againVm = again(listOf(ok(springTour())))
                againVm.setText(pasted)
                settle()
                againVm.startReading()
                settle()
                assertTrue(againVm.state.value.noticePending)
                assertEquals(1, bodies.size)

                (notice as MemoryBookingNotice).put(
                    account.lowercase(),
                    AiScanConsent(accepted = true, timestampMillis = 1L, noticeVersion = 1),
                )
                val older = again(listOf(ok(springTour())))
                older.setText(pasted)
                settle()
                older.startReading()
                settle()
                assertTrue(older.state.value.noticePending)
                assertEquals(1, bodies.size)
            }
        }

    @Test
    fun `consent is per account, and a second Continue does not upload twice`() =
        runTest {
            importing(noticeAccepted = false) {
                notice.accept("someone-else")
                vm.setText(pasted)
                settle()
                vm.startReading()
                settle()
                assertTrue(state.noticePending)
                assertTrue(bodies.isEmpty())
                vm.continueNotice()
                vm.continueNotice()
                settle()
                assertEquals(1, bodies.size)
                assertTrue(notice.isAccepted(account.lowercase()))
                assertTrue(notice.isAccepted("someone-else"))
            }
        }

    /** [value] or a failure naming [message]: the result is the value, which JUnit's `assertNotNull` isn't. */
    private fun <T : Any> notNull(
        value: T?,
        message: String = "was null",
    ): T = checkNotNull(value) { message }

    private companion object {
        const val SETTLE_PASSES = 12
    }
}
