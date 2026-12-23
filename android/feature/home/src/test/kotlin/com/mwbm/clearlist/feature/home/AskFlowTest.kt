package com.mwbm.clearlist.feature.home

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.ask.AskActions
import com.mwbm.clearlist.core.data.ask.AskAppliedLedger
import com.mwbm.clearlist.core.data.ask.AskCommandCard
import com.mwbm.clearlist.core.data.ask.AskHome
import com.mwbm.clearlist.core.data.ask.AskReview
import com.mwbm.clearlist.core.data.ask.AskSession
import com.mwbm.clearlist.core.data.ask.AskStage
import com.mwbm.clearlist.core.data.inbox.FilingMemory
import com.mwbm.clearlist.core.data.inbox.InboxPlaces
import com.mwbm.clearlist.core.data.inbox.ListAboutReader
import com.mwbm.clearlist.core.data.testId
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomListStore
import com.mwbm.clearlist.core.database.RoomPurchaseHistoryStore
import com.mwbm.clearlist.core.database.RoomRememberedEmoji
import com.mwbm.clearlist.core.database.RoomSharedListStore
import com.mwbm.clearlist.core.database.RoomUserCustomItemStore
import com.mwbm.clearlist.core.database.inMemoryClearlistDatabase
import com.mwbm.clearlist.core.featureslogic.AskContext
import com.mwbm.clearlist.core.featureslogic.AskProposalState
import com.mwbm.clearlist.core.featureslogic.AskText
import com.mwbm.clearlist.core.featureslogic.AskWord
import com.mwbm.clearlist.core.featureslogic.MealShopping
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.AskClient
import com.mwbm.clearlist.core.network.AskFailure
import com.mwbm.clearlist.core.network.AskTransport
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.UniversalColumns
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/**
 * Ask ClearList over the real Room store, repository and sync engine, against a fake assistant: what leaves the phone and
 * when, approving once, and Undo that leaves newer edits alone. Everything here is made up.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class AskFlowTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val t0: Instant = Instant.parse("2026-10-28T09:00:00Z")
    private val clock = Clock.fixed(t0.plusSeconds(3_600), ZoneOffset.UTC)
    private val account = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    private val prefs = InMemoryPreferenceStore()

    private val groceries = ClearList(id = testId(1), name = "Groceries", createdAt = t0, updatedAt = t0)
    private val party = ClearList(id = testId(2), name = "Party", createdAt = t0, updatedAt = t0)
    private val viewOnly =
        ClearList(
            id = testId(3),
            name = "Allotment",
            isSharedRemotely = true,
            sharedAccountScope = account,
            shareRole = ShareRole.VIEWER,
            createdAt = t0,
            updatedAt = t0,
        )
    private val trip =
        ClearList(
            id = testId(4),
            name = "Spring tour",
            layout = TripLayout.ITINERARY,
            eventDate = Instant.parse("2027-05-01T12:00:00Z"),
            eventEndDate = Instant.parse("2027-05-04T12:00:00Z"),
            createdAt = t0,
            updatedAt = t0,
        )
    private val milk = ListItem(id = testId(10), name = "Milk", createdAt = t0)
    private val private = ListItem(id = testId(11), name = "Ring about plum jam", sortOrder = 1, createdAt = t0)

    /** The assistant: answers each op and keeps every body it was sent. */
    private class Server : AskTransport {
        val bodies = mutableListOf<JsonObject>()
        var consent = true
        var available = true
        var proposals = emptyList<String>()
        var approveState = "device"
        var key = "approval-1"
        var failure: Pair<Int, String>? = null
        var hold: CompletableDeferred<Unit>? = null
        var onAsk: () -> Unit = {}
        var privateId: String? = null

        val ops get() = bodies.map { it.getValue("op").jsonPrimitive.content }

        override suspend fun post(
            body: JsonObject,
            timeout: kotlin.time.Duration,
        ): HttpResponse {
            bodies += body
            val op = body.getValue("op").jsonPrimitive.content
            if (op == "ask") {
                onAsk()
                hold?.await()
            }
            failure?.takeIf { op != "status" }?.let { return HttpResponse(it.first, """{"code":"${it.second}"}""") }
            val reply =
                when (op) {
                    "status", "consent" -> {
                        if (op == "consent") consent = body.getValue("version").toString() != "null"
                        """{"v":1,"available":$available,"consent":$consent,"consent_version":1}"""
                    }
                    "lists_status" ->
                        """{"v":1,"available":true,"consent":false,"consent_version":2,"private":[""" +
                            privateId?.let { """{"id":"$it","state":"private"}""" }.orEmpty() + "]}"
                    "ask" ->
                        """{"v":1,"requestId":"r1","kind":"action_proposals","text":"Here","proposals":[${proposals.joinToString(
                            ",",
                        )}],""" +
                            """"approvals":[${proposals.joinToString(",") { "\"token\"" }}]}"""
                    "approve" -> """{"v":1,"state":"$approveState","undo":null,"key":"$key"}"""
                    "revise" -> """{"v":1,"proposal":${body.getValue("proposal")},"approval":"token-2"}"""
                    else -> """{"v":1,"state":"undone","kept":0}"""
                }
            return HttpResponse(200, reply)
        }
    }

    private class Harness(
        val store: RoomListStore,
        val repository: ListRepository,
        val actions: AskActions,
        val auth: AuthClient,
        val server: Server,
        val home: AskHome,
        val ledger: () -> AskAppliedLedger,
    )

    @After
    fun tearDown() = opened.forEach { it.close() }

    private suspend fun TestScope.harness(listAbout: () -> ListAboutReader? = { null }): Harness {
        val db = inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler)).also { opened += it }
        val store = RoomListStore(db)
        store.insertList(groceries, listOf(milk, private))
        for (list in listOf(party, viewOnly, trip)) store.insertList(list)
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, account.uppercase())),
                backgroundScope,
            )
        val backend = FakeBackend().apply { offline = true }
        val engine = SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope)
        engine.configure()
        val repository = ListRepository(store, engine, auth, clock = clock::instant)
        val actions =
            AskActions(
                store,
                repository,
                engine,
                auth,
                InMemoryAppSettings(),
                RoomRememberedEmoji(db),
                RoomUserCustomItemStore(db),
                RoomPurchaseHistoryStore(db),
                clock,
                zone = { ZoneId.of("Europe/London") },
                locale = { Locale.UK },
                listAbout = listAbout,
            )
        val server = Server()
        val client = AskClient(server)
        val ledger = { AskAppliedLedger(prefs, auth.accountScope) }
        val home = AskHome(actions, { client }, { AskAppliedLedger(prefs, it) })
        home.refresh()
        return Harness(store, repository, actions, auth, server, home, ledger)
    }

    private suspend fun Harness.names(list: ClearList) =
        actions
            .read()
            .items(list)
            .map { it.name }

    private suspend fun Harness.bound(
        type: String,
        id: java.util.UUID,
        shared: Boolean = false,
    ): String {
        val wire = id.toString().lowercase()
        val probe =
            com.mwbm.clearlist.core.network
                .AskBound(type, wire, "", shared)
        val revision = actions.revision(probe, actions.read()).orEmpty()
        return probe.copy(revision = revision).json.toString()
    }

    private fun proposal(
        action: String,
        target: String,
        params: String,
    ) = """{"action":"$action","target":$target,"params":$params,"risk":"private","needsApproval":true}"""

    /** Asks about Groceries and sends, giving the answered session. */
    private suspend fun Harness.answered(vararg proposals: String): AskSession {
        server.proposals = proposals.toList()
        home.ask("What should I add to Groceries?")
        val session = checkNotNull(home.session.value)
        session.start()
        session.send()
        return session
    }

    private fun AskSession.card(index: Int = 0) = (state.value.stage as AskStage.Answered).cards[index]

    @Test
    fun `nothing is sent before agreement, and only the named list after it`() =
        runTest {
            val h = harness()
            h.server.consent = false
            h.home.refresh()
            h.server.bodies.clear()

            h.home.ask("What should I add to Groceries?")
            val session = checkNotNull(h.home.session.value)
            session.start()
            assertTrue(session.state.value.stage is AskStage.Consent)
            session.send()
            assertEquals(emptyList<String>(), h.server.ops)

            session.agree()
            assertTrue(session.state.value.stage is AskStage.Preview)
            assertEquals(listOf("consent"), h.server.ops)

            session.send()
            assertEquals(listOf("consent", "ask"), h.server.ops)
            val sent =
                h.server.bodies
                    .last()
                    .toString()
            assertTrue(sent, sent.contains("plum jam"))
            // Phone numbers and the like are replaced by the server before a model sees them (SECURITY_PRIVACY "Ask ClearList").
            assertFalse(sent, sent.contains("Party"))
            val context =
                h.server.bodies
                    .last()
                    .getValue("request")
                    .jsonObject
                    .getValue("context")
                    .jsonArray
            assertEquals(1, context.size)
        }

    @Test
    fun `the account's private lists are held back with the switch off`() =
        runTest {
            var reader: ListAboutReader? = null
            val h = harness { reader }
            reader =
                ListAboutReader(
                    client = { null },
                    scope = { h.auth.accountScope },
                    places = { InboxPlaces(listOf(groceries), it, { true }) },
                    items = { emptyMap() },
                    memory = { FilingMemory(prefs, it) },
                    isAllowed = { true },
                    today = { 1 },
                    locale = { "en-GB" },
                    background = backgroundScope,
                )

            suspend fun asked(): AskContext.Ask {
                h.home.refresh()
                h.home.ask("What should I add to Groceries?")
                val session = checkNotNull(h.home.session.value)
                session.start()
                return (session.state.value.stage as AskStage.Choosing).why
            }

            // The locks can't be read: found by its name, it is asked about first.
            h.server.failure = 500 to "failed"
            assertEquals(AskContext.Ask.UNSURE, asked())
            h.server.failure = null
            h.server.privateId = groceries.id.toString()
            assertEquals(AskContext.Ask.PRIVATE_LIST, asked())
        }

    @Test
    fun `a command the phone understands makes no request`() =
        runTest {
            val h = harness()
            h.server.bodies.clear()

            assertTrue(h.home.submit("add bread to Groceries", groceries.id))

            assertTrue(h.names(groceries).any { it.equals("bread", ignoreCase = true) })
            assertEquals(emptyList<String>(), h.server.ops)
            assertNull(h.home.session.value)
        }

    @Test
    fun `two lists of one name are told apart`() =
        runTest {
            val h = harness()
            h.store.insertList(ClearList(id = testId(77), name = "Groceries", createdAt = t0, updatedAt = t0), emptyList())

            h.store.insertList(ClearList(id = testId(78), name = "Hardware", createdAt = t0, updatedAt = t0), emptyList())

            assertTrue(h.home.submit("add bread to Groceries", testId(78)))

            val card = checkNotNull(h.home.card.value)
            val titles =
                card.buttons.map {
                    it.title.args
                        .single()
                        .toString()
                }
            assertEquals(listOf("Groceries \u00B7 0", "Groceries \u00B7 2"), titles.sorted())
        }

    @Test
    fun `dictated words are each an item with one Undo, typed words one`() =
        runTest {
            val h = harness()
            val before = h.names(groceries).size

            assertTrue(h.home.submit("jam, eggs and bread", groceries.id, spoken = true))
            assertEquals(before + 3, h.names(groceries).size)
            h.home.undo()
            assertEquals(before, h.names(groceries).size)

            assertTrue(h.home.submit("salt and pepper", groceries.id))
            assertEquals(before + 1, h.names(groceries).size)
        }

    @Test
    fun `while the assistant is unavailable a question is just an item`() =
        runTest {
            val h = harness()
            h.server.available = false
            h.home.refresh()
            h.server.bodies.clear()

            assertFalse(h.home.available)
            h.home.ask("What is for tea?")
            assertNull(h.home.session.value)
            assertTrue(h.home.submit("what is for tea?", groceries.id))
            assertEquals(emptyList<String>(), h.server.ops)
            assertEquals(3, h.names(groceries).size)
        }

    @Test
    fun `approving twice applies once`() =
        runTest {
            val h = harness()
            val session = h.answered(proposal("item.add", h.bound("list", groceries.id), """{"items":["Bread"]}"""))

            launch { session.approve(0) }
            launch { session.approve(0) }
            testScheduler.advanceUntilIdle()

            assertEquals(1, h.names(groceries).count { it == "Bread" })
            assertEquals(1, h.server.ops.count { it == "approve" })
            assertTrue(session.card().card.state is AskProposalState.Done)
        }

    @Test
    fun `an approval recorded before a restart is not applied again`() =
        runTest {
            val h = harness()
            // The app died between recording the key and making the change.
            h.ledger().record("approval-1")
            val session = h.answered(proposal("item.add", h.bound("list", groceries.id), """{"items":["Bread"]}"""))

            session.approve(0)

            assertFalse("Bread" in h.names(groceries))
            assertEquals(AskProposalState.Closed(AskText(AskWord.ALREADY_DONE)), session.card().card.state)
        }

    @Test
    fun `undo leaves a newer edit alone and says so`() =
        runTest {
            val h = harness()
            val session = h.answered(proposal("item.mark", h.bound("item", milk.id), """{"state":"done"}"""))
            session.approve(0)
            assertTrue(
                h.actions
                    .read()
                    .item(milk.id.toString().lowercase())!!
                    .first.isChecked,
            )
            h.repository.setChecked(groceries, milk.id, false)

            session.undo(0)

            assertEquals(AskProposalState.Closed(AskText(AskWord.CHANGED_SINCE)), session.card().card.state)
            assertFalse(
                h.actions
                    .read()
                    .item(milk.id.toString().lowercase())!!
                    .first.isChecked,
            )
        }

    @Test
    fun `a list that became view only is not written`() =
        runTest {
            val h = harness()
            h.server.proposals = listOf(proposal("item.add", h.bound("list", viewOnly.id, shared = true), """{"items":["Canes"]}"""))
            h.home.ask("What should I add to Allotment?")
            val session = checkNotNull(h.home.session.value)
            session.start()
            session.send()

            session.approve(0)

            assertEquals(emptyList<String>(), h.names(viewOnly))
            assertEquals(AskProposalState.Closed(AskText(AskWord.READ_ONLY)), session.card().card.state)
            assertFalse(h.ledger().contains("approval-1"))
        }

    @Test
    fun `an account switch while waiting shows nothing of the answer`() =
        runTest {
            val h = harness()
            h.server.onAsk = { h.auth.signOut() }
            val session = h.answered(proposal("item.add", h.bound("list", groceries.id), """{"items":["Bread"]}"""))

            assertFalse(session.state.value.stage is AskStage.Answered)
            h.home.reset()
            assertNull(h.home.session.value)
            assertNull(h.home.status.value)
        }

    @Test
    fun `stop cancels the request and goes back to what would be sent`() =
        runTest {
            val h = harness()
            h.server.hold = CompletableDeferred()
            h.home.ask("What should I add to Groceries?")
            val session = checkNotNull(h.home.session.value)
            session.start()
            val sending = launch { session.send() }
            runCurrent()
            assertEquals(AskStage.Sending, session.state.value.stage)

            sending.cancel()
            runCurrent()

            assertTrue(session.state.value.stage is AskStage.Preview)
        }

    @Test
    fun `over the limit is a failure with no retry`() =
        runTest {
            val h = harness()
            h.server.failure = 429 to "limit_reached"
            h.home.ask("What should I add to Groceries?")
            val session = checkNotNull(h.home.session.value)
            session.start()
            session.send()

            assertEquals(AskStage.Failed(AskFailure.LimitReached), session.state.value.stage)
        }

    @Test
    fun `trip dates change and undo puts both back`() =
        runTest {
            val h = harness()
            val session = h.answered(proposal("trip.change", h.bound("list", trip.id), """{"field":"end_day","value":"2027-05-06"}"""))
            session.approve(0)
            val changed = h.actions.read().list(trip.id)!!
            assertEquals("2027-05-06", changed.eventEndDate!!.toString().take(10))

            session.undo(0)

            val restored = h.actions.read().list(trip.id)!!
            assertEquals(trip.eventDate, restored.eventDate)
            assertEquals(trip.eventEndDate, restored.eventEndDate)
        }

    @Test
    fun `a new project is made once and undone while nobody has touched it`() =
        runTest {
            val h = harness()
            val session = h.answered("""{"action":"project.create","params":{"title":"Shed roof","note":null},"needsApproval":true}""")
            session.approve(0)
            val made =
                h.store
                    .activeLists(h.auth.accountScope)
                    .first()
                    .single { it.name == "Shed roof" }
            assertTrue(made.isProject)

            session.undo(0)

            assertTrue(
                h.store
                    .activeLists(h.auth.accountScope)
                    .first()
                    .none { it.id == made.id },
            )
        }

    @Test
    fun `recipes, meals and dinners open their screen and save nothing`() =
        runTest {
            val h = harness()
            val session =
                h.answered(
                    """{"action":"recipe.propose","params":{"title":"Plum crumble","ingredients":["6 plums"],"steps":["Bake"]},""" +
                        """"needsApproval":true}""",
                    """{"action":"meal_plan.propose","params":{"title":"Sunday","day":"2027-05-02","meal":"lunch"},"needsApproval":true}""",
                    """{"action":"dinner.propose","params":{"title":"Sam's birthday","menu":["Soup"],"budget":"40",""" +
                        """"preparation":["18:30 Warm the oven"]},"needsApproval":true}""",
                )
            val before =
                h.store
                    .activeLists(h.auth.accountScope)
                    .first()
                    .size

            session.approve(0)
            assertEquals(
                "Plum crumble",
                (
                    session.state.value.review
                        ?.kind as AskReview.Kind.Recipe
                ).document.title,
            )
            session.closeReview()
            session.approve(1)
            assertEquals(
                MealShopping.Slot.LUNCH,
                (
                    session.state.value.review
                        ?.kind as AskReview.Kind.Meal
                ).slot,
            )
            session.closeReview()
            session.approve(2)
            val dinner = session.state.value.review!!
            val draft = (dinner.kind as AskReview.Kind.Dinner).draft
            assertEquals(4_000L, draft.budgetMinor)
            assertEquals("18:30", draft.jobs.single().time)

            assertEquals(
                before,
                h.store
                    .activeLists(h.auth.accountScope)
                    .first()
                    .size,
            )
            assertEquals(AskProposalState.Ready, session.card(2).card.state)
            session.reviewSaved(dinner, AskText.of(AskWord.SAVED, "Sam's birthday"), null)
            assertTrue(session.card(2).card.state is AskProposalState.Done)
            assertNull(session.state.value.review)
        }

    @Test
    fun `asking from a list opens the field, sends nothing and the list can be taken off`() =
        runTest {
            val h = harness()
            h.server.bodies.clear()

            assertTrue(h.home.ask("", listOf(AskActions.id(groceries.id)), composes = true))
            val session = checkNotNull(h.home.session.value)
            session.start()

            assertEquals(AskStage.Composing, session.state.value.stage)
            assertEquals("Groceries", session.state.value.scopeName)
            assertTrue(session.state.value.suggestions.size in 2..3)
            session.dropScope()
            assertNull(session.state.value.scopeName)
            assertEquals(emptyList<String>(), h.server.ops)
        }

    @Test
    fun `an off topic question says so before sending, and one follow-up is previewed with the question before`() =
        runTest {
            val h = harness()
            h.server.bodies.clear()
            h.home.ask("", composes = true)
            val session = checkNotNull(h.home.session.value)
            session.start()

            session.setDraft("What is the capital of France?")
            session.submit()
            assertTrue(session.state.value.isOffTopic)
            assertTrue(session.state.value.stage is AskStage.Preview)
            assertEquals(emptyList<String>(), h.server.ops)
            session.send()
            assertTrue(session.state.value.canFollowUp)

            session.setDraft("And of Spain?")
            session.followUp()
            assertEquals("What is the capital of France?", session.state.value.earlier)
            assertTrue(session.state.value.stage is AskStage.Preview)
            assertEquals(listOf("ask"), h.server.ops)
            session.send()
            val sent =
                h.server.bodies
                    .last()
                    .toString()
            assertTrue(sent, sent.contains("Earlier I asked"))
            assertFalse(session.state.value.canFollowUp)
        }

    @Test
    fun `a booking moves into the trip only on tap, and Undo puts it back`() =
        runTest {
            val h = harness()
            val tickets = ListItem(id = testId(20), name = "Theatre tickets", bookingRef = "AB12", sortOrder = 2, createdAt = t0)
            h.store.insertList(party, listOf(tickets))
            h.server.bodies.clear()

            assertTrue(h.home.submit("Move my theatre booking into the Spring tour", groceries.id))
            assertEquals(listOf("Theatre tickets"), h.names(party))
            val card = checkNotNull(h.home.card.value)
            val press = card.buttons.first().press as AskCommandCard.Press.MoveBooking

            h.home.move(press.itemId, press.tripId)
            assertEquals(emptyList<String>(), h.names(party))
            assertEquals(listOf("Theatre tickets"), h.names(trip))

            h.home.undo()
            assertEquals(listOf("Theatre tickets"), h.names(party))
            assertEquals(emptyList<String>(), h.names(trip))
            assertEquals(emptyList<String>(), h.server.ops)
        }

    /** Security review 2, F2: the move and its Undo lose nothing, and the card names what members will see. */
    @Test
    fun `a moved booking keeps its details, names them first, and Undo restores it exactly`() =
        runTest {
            val h = harness()
            // The server has the details column, so members get them.
            UniversalColumns.seen()
            val facts = """{"v":1,"fields":[{"id":"f1","label":"Member","kind":"text","text":"made-up 42"}]}"""
            val tickets =
                ListItem(
                    id = testId(20),
                    name = "Theatre tickets",
                    bookingRef = "AB12",
                    link = "https://example.com/seats",
                    factsJson = facts,
                    sortOrder = 2,
                    createdAt = t0,
                )
            h.store.insertList(party, listOf(tickets))
            val kept = ClearList(id = testId(30), name = "Kept", createdAt = t0, updatedAt = t0)
            h.store.insertList(
                kept,
                listOf(ListItem(id = testId(31), name = "Seats", sameItemId = tickets.id, createdAt = t0)),
            )
            val shared =
                trip.copy(
                    id = testId(40),
                    name = "Autumn tour",
                    isSharedRemotely = true,
                    sharedAccountScope = account,
                    shareRole = ShareRole.OWNER,
                )
            h.store.insertList(shared, emptyList())

            assertTrue(h.home.submit("Move my theatre booking into the Autumn tour", groceries.id))
            val card = checkNotNull(h.home.card.value)
            val goes =
                listOf(AskWord.BOOKING_REFERENCE, AskWord.BOOKING_LINK, AskWord.BOOKING_DETAILS).map { AskText(it) }
            assertEquals(AskText.of(AskWord.BOOKING_OTHERS_SEE_WITH, shared.name, goes), card.rows.lastOrNull()?.text)

            val press = card.buttons.first().press as AskCommandCard.Press.MoveBooking
            h.home.move(press.itemId, press.tripId)
            val moved = h.store.items(shared.key).single()
            assertEquals(facts, moved.factsJson)
            assertEquals(
                moved.id,
                h.store
                    .items(kept.key)
                    .single()
                    .sameItemId,
            )

            h.home.undo()
            val back = h.store.items(party.key).single()
            assertEquals(tickets.copy(id = back.id), back)
            assertEquals(
                back.id,
                h.store
                    .items(kept.key)
                    .single()
                    .sameItemId,
            )
            UniversalColumns.live = false
        }

    @Test
    fun `account deletion forgets only that account's applied approvals`() {
        AskAppliedLedger(prefs, "one").record("a")
        AskAppliedLedger(prefs, "two").record("b")

        AskAppliedLedger(prefs, "ONE").forget()

        assertFalse(AskAppliedLedger(prefs, "one").contains("a"))
        assertTrue(AskAppliedLedger(prefs, "two").contains("b"))
    }
}
