package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.TripDayLink
import com.mwbm.clearlist.core.network.AcceptInviteResult
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.DeepLink
import com.mwbm.clearlist.core.network.ErrorText
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemoryInviteTokenStore
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.OutgoingShare
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Links that open the app and invites (iOS ClearlistApp.swift:189-209, ContentView.swift `handleDeepLink` to `redeemPendingInviteIfPossible`). */
@OptIn(ExperimentalCoroutinesApi::class)
class AppLinksTest {
    private val settings = InMemoryAppSettings()
    private val outgoing = OutgoingShare()
    private val backend = FakeBackend()
    private val store = InMemoryStore()
    private val imported = mutableListOf<DeepLink>()
    private val shortcuts = mutableListOf<DeepLink.Shortcut>()
    private val imports =
        object : LinkedItemImports {
            override suspend fun addItems(link: DeepLink.AddItems) {
                imported += link
            }

            override suspend fun importRecipe(link: DeepLink.Recipe) {
                imported += link
            }
        }

    private class App(
        val auth: AuthClient,
        val invites: InviteRedemption,
        val router: AppLinkRouter,
    )

    private fun TestScope.app(
        signedIn: Boolean,
        links: WidgetLinks = WidgetLinks.NONE,
        settings: AppSettings = this@AppLinksTest.settings,
    ): App {
        val offline = HttpTransport { _, _ -> throw IllegalStateException("no network in this test") }
        val session = if (signedIn) SupabaseSession("jwt", "r", 4_102_444_800, "USER-A") else null
        val auth = AuthClient(SupabaseConfig("https://example.invalid", "anon"), offline, InMemorySessionStore(session), backgroundScope)
        val engine = SharedListSyncEngine(auth, backend, store, InMemoryPreferenceStore(), backgroundScope)
        val invites = InviteRedemption(auth, settings, engine, backgroundScope)
        val names = LinkListNames { "List" }
        return App(
            auth,
            invites,
            AppLinkRouter(settings, outgoing, invites, imports, names, shortcuts = { shortcuts += it }, widgetLinks = links),
        )
    }

    private val invite = "https://clearl1st.mwbm.io/join?token=abc123"
    private val listId = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"

    private suspend fun AppLinkRouter.confirmShown() {
        pending.value?.let { confirm(it) }
    }

    @Test
    fun `on the sign-in screen an invite is kept quietly for after sign-in, and nothing else is`() =
        runTest {
            val app = app(signedIn = false)
            app.router.openOnSignIn("clearlist://list?id=L1")
            assertEquals("", settings[AppSetting.OPEN_LIST_ID])
            app.router.openOnSignIn("clearlist://joinList?token=t1")
            assertEquals("t1", settings[AppSetting.PENDING_INVITE_TOKEN])
            app.router.openOnSignIn(invite)
            assertEquals("abc123", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertNull(app.invites.notice.value)
        }

    @Test
    fun `an invite isn't dropped when the app looks for a waiting one while it is still being kept`() =
        runTest {
            val slow =
                object : AppSettings by settings {
                    override suspend fun <T> set(
                        setting: AppSetting<T>,
                        value: T,
                    ) {
                        settings.set(setting, value)
                        delay(10)
                    }
                }
            val app = app(signedIn = false, settings = slow)
            launch { app.router.receive(invite, null, bookingExtraPresent = false, fromBrowser = true, onSignIn = true) }
            // As MainActivity does in onStart, right after onCreate has handed over the link: between the two writes.
            delay(5)
            app.router.presentStoredInvite()
            advanceUntilIdle()
            assertEquals("abc123", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertTrue(app.router.waitingInvite.first())
        }

    @Test
    fun `a join while signed out waits for sign-in and says so`() =
        runTest {
            val app = app(signedIn = false)
            app.router.open(invite)
            assertEquals("abc123", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertEquals(JoinNotice.SignInToJoin, app.invites.notice.value)
            app.invites.dismissNotice()
            assertNull(app.invites.notice.value)
            // Still signed out at the next launch: the stored token is not presented, and nothing is joined.
            app.router.presentStoredInvite()
            assertNull(app.router.pending.value)
            assertEquals("abc123", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertTrue(backend.calls.isEmpty())
        }

    @Test
    fun `an invite this device is sending is not taken as a join`() =
        runTest {
            val app = app(signedIn = false)
            outgoing.suppress("abc123")
            app.router.open(invite)
            app.router.openOnSignIn(invite)
            assertEquals("", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertNull(app.invites.notice.value)
        }

    @Test
    fun `a widget link asks Home for its list, and item links go to their importers`() =
        runTest {
            val app = app(signedIn = false)
            app.router.open("clearlist://list?id=$listId")
            assertEquals(listId, settings[AppSetting.OPEN_LIST_ID])
            app.router.open("clearlist://addItems?listId=$listId&items=Milk,Eggs")
            assertTrue(imported.isEmpty())
            app.router.cancel()
            assertTrue(imported.isEmpty())
            app.router.open("clearlist://addItems?listId=$listId&items=Milk,Eggs")
            app.router.confirmShown()
            app.router.open("clearlist://recipe?code=XYZ")
            assertEquals(listOf<DeepLink>(DeepLink.AddItems(listId, listOf("Milk", "Eggs"), null)), imported)
            app.router.confirmShown()
            app.router.open("clearlist://settings")
            assertEquals(listOf(DeepLink.AddItems(listId, listOf("Milk", "Eggs"), null), DeepLink.Recipe("XYZ")), imported)
        }

    @Test
    fun `a link with a stop and a day stores the trip day lowercase before the list`() =
        runTest {
            val app = app(signedIn = false)
            val root = "11111111-2222-3333-4444-555555555555"
            val stop = "66666666-7777-8888-9999-AAAAAAAAAAAA"
            app.router.open("clearlist://list?id=$root&stop=$stop&day=2026-06-02")
            assertEquals("66666666-7777-8888-9999-aaaaaaaaaaaa|2026-06-02", settings[AppSetting.OPEN_TRIP_DAY])
            assertEquals(root, settings[AppSetting.OPEN_LIST_ID])
            // The link text TripDayLink.url makes is the one this reads.
            val url = TripDayLink.url(root, stop, "2026-06-03")
            app.router.open(url)
            assertEquals(TripDayLink.stored(TripDayLink.parse(stop, "2026-06-03")!!), settings[AppSetting.OPEN_TRIP_DAY])
        }

    @Test
    fun `a plain list link or a bad day stores no trip day`() =
        runTest {
            val app = app(signedIn = false)
            val stop = "66666666-7777-8888-9999-AAAAAAAAAAAA"
            app.router.open("clearlist://list?id=$listId")
            app.router.open("clearlist://list?id=$listId&stop=$stop&day=2026-02-30")
            app.router.open("clearlist://list?id=$listId&stop=not-a-uuid&day=2026-06-02")
            app.router.open("clearlist://list?id=$listId&stop=$stop")
            assertEquals("", settings[AppSetting.OPEN_TRIP_DAY])
            assertEquals(listId, settings[AppSetting.OPEN_LIST_ID], "The list itself still opens")
            app.router.open("clearlist://list?id=${listId.uppercase()}")
            assertEquals(listId, settings[AppSetting.OPEN_LIST_ID], "An uppercase id is stored lowercase")
        }

    @Test
    fun `a shortcut runs its intent, unless a web page opened it, and never on the sign-in screen`() =
        runTest {
            val app = app(signedIn = false)
            app.router.open("clearlist://shortcut/AddToGroceryList?itemNames=milk")
            assertEquals(emptyList(), shortcuts)
            app.router.confirmShown()
            app.router.open("clearlist://shortcut/ReadGroceryList")
            assertNull(app.router.pending.value)
            app.router.open("clearlist://shortcut/CheckOffItems?listName=Groceries&itemNames=milk", fromBrowser = true)
            app.router.openOnSignIn("clearlist://shortcut/StartShopping")
            // The other routes are links iOS opens from anywhere, a page too.
            app.router.open("clearlist://list?id=$listId", fromBrowser = true)
            assertEquals(
                listOf(
                    DeepLink.Shortcut("AddToGroceryList", mapOf("itemNames" to "milk")),
                    DeepLink.Shortcut("ReadGroceryList", emptyMap()),
                ),
                shortcuts,
            )
            assertEquals(listId, settings[AppSetting.OPEN_LIST_ID])
        }

    @Test
    fun `signed in, a join opens the joined list`() =
        runTest {
            val app = app(signedIn = true)
            val listId = UUID.randomUUID()
            backend.acceptResult = AcceptInviteResult(success = true, role = "editor", listId = listId.toString(), listName = "Holiday")
            backend.remoteLists[listId] = RemoteList(listId.toString(), "user-b", "Holiday", "🧳", "packing", "#FF9500", updatedAt = "t")
            backend.members = listOf(ListShareMember("row-a", listId.toString(), "user-a", "editor"))
            app.router.open("clearlist://joinList?token=t1")
            assertTrue(backend.calls.isEmpty())
            app.router.cancel()
            assertTrue(backend.calls.isEmpty())
            app.router.open("clearlist://joinList?token=t1")
            app.router.confirmShown()
            runCurrent()
            assertEquals(listId.toString(), settings[AppSetting.OPEN_LIST_ID])
            assertTrue(store.lists.getValue(listId).isSharedRemotely)
            assertNull(app.invites.notice.value)
        }

    @Test
    fun `signed in, a refused join says why`() =
        runTest {
            val app = app(signedIn = true)
            backend.acceptResult = AcceptInviteResult(error = "This invite has expired")
            app.router.open(invite)
            assertTrue(backend.calls.isEmpty())
            app.router.confirmShown()
            runCurrent()
            assertEquals(JoinNotice.Failed("This invite has expired"), app.invites.notice.value)
            assertEquals("", settings[AppSetting.OPEN_LIST_ID])
        }

    @Test
    fun `an invite kept from before sign-in is confirmed once, and is not joined before that`() =
        runTest {
            val app = app(signedIn = true)
            settings.set(AppSetting.PENDING_INVITE_TOKEN, "t1")
            settings.set(AppSetting.PENDING_INVITE_SAVED_AT, System.currentTimeMillis() / 1000L)
            backend.acceptResult = AcceptInviteResult(error = "This invite has expired")
            app.router.presentStoredInvite()
            assertEquals("t1", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertTrue(backend.calls.isEmpty())
            app.router.confirmShown()
            runCurrent()
            assertEquals("", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertEquals(1, backend.calls.count { it == "accept" })
            app.router.presentStoredInvite()
            app.router.confirmShown()
            runCurrent()
            assertEquals(1, backend.calls.count { it == "accept" })
        }

    @Test
    fun `the name prompt comes before the join`() =
        runTest {
            val offline = HttpTransport { _, _ -> throw IllegalStateException("no network in this test") }
            val auth =
                AuthClient(
                    SupabaseConfig("https://example.invalid", "anon"),
                    offline,
                    InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
                    backgroundScope,
                )
            val engine = SharedListSyncEngine(auth, backend, store, InMemoryPreferenceStore(), backgroundScope)
            val order = mutableListOf<String>()
            val gate =
                DisplayNameGate { join ->
                    order += "prompt:${backend.calls.count { it == "accept" }}"
                    join()
                    order += "joined:${backend.calls.count { it == "accept" }}"
                }
            val invites = InviteRedemption(auth, settings, engine, backgroundScope, gate)
            invites.handleJoinToken("t1")
            runCurrent()
            assertEquals(listOf("prompt:0", "joined:1"), order)
        }

    /**
     * A join refused or unanswered, through the real PostgREST client and backend: "Couldn't Join List" says what iOS's
     * `ErrorText.message(for:)` says (ContentView.swift `join(token:)`): the server's reason, iOS's account-unavailable
     * text, `SupabaseError`'s wording for a refused request, and one plain sentence for one that got no reply, never the
     * exception's own text.
     */
    @Test
    fun `a join that fails says why in iOS's words`() =
        runTest {
            val cases =
                listOf<Pair<() -> HttpResponse, String>>(
                    { HttpResponse(200, """{"success":false,"error":"This invite has expired"}""") } to "This invite has expired",
                    { HttpResponse(200, """{"success":false}""") } to "Couldn't join this list.",
                    { HttpResponse(200, """{"success":false,"error":"Account unavailable"}""") } to
                        SupabaseError.ACCOUNT_UNAVAILABLE_MESSAGE,
                    { HttpResponse(400, """{"message":"invalid input syntax for type uuid"}""") } to
                        "Supabase error 400: invalid input syntax for type uuid",
                    { HttpResponse(502, "<html>Bad gateway</html>") } to "Supabase error 502: HTTP 502",
                    { throw UnknownHostException("Unable to resolve host \"example.invalid\"") } to ErrorText.CONNECTION,
                    { throw SocketTimeoutException("timeout") } to ErrorText.CONNECTION,
                    { throw ConnectException("Failed to connect to /10.0.2.2:443") } to ErrorText.CONNECTION,
                )
            for ((accept, wording) in cases) {
                val sent = mutableListOf<String>()
                val project =
                    HttpTransport { request, _ ->
                        val path = request.url.encodedPath.removePrefix("/rest/v1/")
                        sent += "${request.method} $path"
                        when (path) {
                            "rpc/accept_invite" -> accept()
                            "clearlist_profiles" -> HttpResponse(200, """[{"display_name":"Sam"}]""")
                            else -> HttpResponse(200, "[]")
                        }
                    }
                val config = SupabaseConfig("https://example.invalid", "anon")
                val auth =
                    AuthClient(config, project, InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")), backgroundScope)
                val rest = SupabaseRest(config, auth, InMemoryInviteTokenStore())
                val backend = SupabaseSharedListBackend(rest, SupabaseRpc(config, auth, rest))
                val engine = SharedListSyncEngine(auth, backend, InMemoryStore(), InMemoryPreferenceStore(), backgroundScope)
                val invites = InviteRedemption(auth, settings, engine, backgroundScope)
                invites.handleJoinToken("abc123")
                runCurrent()
                assertTrue(sent.contains("POST rpc/accept_invite"), wording)
                assertEquals(JoinNotice.Failed(wording), invites.notice.value)
                assertEquals("", settings[AppSetting.OPEN_LIST_ID])
            }
        }

    @Test
    fun `a join that loses its connection says so in iOS's words`() =
        runTest {
            val app = app(signedIn = true)
            backend.failAt = "accept"
            app.router.open(invite)
            app.router.confirmShown()
            runCurrent()
            // The fake's "accept failed" never shows: the alert reads as iOS's for a dropped connection (`ErrorText`).
            assertEquals(JoinNotice.Failed(ErrorText.CONNECTION), app.invites.notice.value)
        }
    // The widget links (docs/widgets/DESIGN.md W21), a port of iOS DeepLinkRouteTests / `ContentView.handleRoute`.

    private val listA = "00000000-0000-4000-a000-0000000000a1"
    private val trip = "00000000-0000-4000-a000-0000000000b2"
    private val plan = "00000000-0000-4000-a000-0000000000c3"
    private val place =
        com.mwbm.clearlist.core.model
            .Place(name = "Torre de Belém", latitude = 38.6916, longitude = -9.2160)

    private class Links(
        val groups: Set<UUID> = emptySet(),
        val target: DirectionsTarget = DirectionsTarget.None,
    ) : WidgetLinks {
        val opened = mutableListOf<com.mwbm.clearlist.core.model.Place>()

        override suspend fun isVisibleGroup(id: UUID): Boolean = id in groups

        override suspend fun directions(
            trip: UUID,
            plan: UUID,
        ): DirectionsTarget = target

        override fun openDirections(place: com.mwbm.clearlist.core.model.Place) {
            opened += place
        }
    }

    @Test
    fun `add, shop and review open their list with the action stored for it first`() =
        runTest {
            val app = app(signedIn = false)
            for ((link, action) in listOf("add" to ListOpenAction.ADD, "shop" to ListOpenAction.SHOP, "review" to ListOpenAction.REVIEW)) {
                settings.set(AppSetting.OPEN_LIST_ID, "")
                app.router.open("clearlist://$link?list=${listA.uppercase()}")
                assertEquals(listA, settings[AppSetting.OPEN_LIST_ID])
                assertEquals("$listA|${action.raw}", settings[AppSetting.OPEN_LIST_ACTION])
                assertEquals(action, ListOpenAction.forList(settings[AppSetting.OPEN_LIST_ACTION], UUID.fromString(listA)))
            }
        }

    @Test
    fun `a request is for its own list only, and an unknown action is nothing`() {
        val mine = UUID.fromString(listA)
        assertNull(ListOpenAction.forList("$listA|add", UUID.fromString(trip)))
        assertNull(ListOpenAction.forList("$listA|delete-everything", mine))
        assertNull(ListOpenAction.forList("", mine))
        assertNull(ListOpenAction.forList(null, mine))
        assertEquals(ListOpenAction.REVIEW, ListOpenAction.forList("$listA|review", mine))
    }

    @Test
    fun `scan and inbox raise their request, and a web page can ask for none of the widget links`() =
        runTest {
            val app = app(signedIn = false)
            app.router.open("clearlist://scan")
            app.router.open("clearlist://inbox")
            assertTrue(settings[AppSetting.OPEN_RECEIPT_SCANNER])
            assertTrue(settings[AppSetting.OPEN_INBOX])
            settings.remove(AppSetting.OPEN_RECEIPT_SCANNER)
            settings.remove(AppSetting.OPEN_INBOX)
            app.router.open("clearlist://scan", fromBrowser = true)
            app.router.open("clearlist://add?list=$listA", fromBrowser = true)
            assertEquals(false, settings[AppSetting.OPEN_RECEIPT_SCANNER])
            assertEquals("", settings[AppSetting.OPEN_LIST_ACTION])
        }

    @Test
    fun `a group opens only when the account can read it`() =
        runTest {
            val group = UUID.fromString(listA)
            val app = app(signedIn = false, links = Links(groups = setOf(group)))
            app.router.open("clearlist://group?id=$listA")
            assertEquals(listA, settings[AppSetting.OPEN_GROUP_ID])
            settings.remove(AppSetting.OPEN_GROUP_ID)
            app.router.open("clearlist://group?id=$trip")
            assertEquals("", settings[AppSetting.OPEN_GROUP_ID])
        }

    @Test
    fun `directions go to the maps app for a plan with a place, else to the trip's day, else nowhere`() =
        runTest {
            val maps = Links(target = DirectionsTarget.Maps(place))
            app(signedIn = false, links = maps).router.open("clearlist://directions?trip=$trip&plan=$plan")
            assertEquals(listOf(place), maps.opened)
            assertEquals("", settings[AppSetting.OPEN_LIST_ID])

            val stop = "00000000-0000-4000-a000-0000000000d4"
            val day = Links(target = DirectionsTarget.Day(trip, stop, "2026-12-19"))
            app(signedIn = false, links = day).router.open("clearlist://directions?trip=$trip&plan=$plan")
            assertEquals(trip, settings[AppSetting.OPEN_LIST_ID])
            assertEquals("$stop|2026-12-19", settings[AppSetting.OPEN_TRIP_DAY])

            settings.set(AppSetting.OPEN_LIST_ID, "")
            val unknownPlan = Links(target = DirectionsTarget.Day(trip, trip, null))
            settings.remove(AppSetting.OPEN_TRIP_DAY)
            app(signedIn = false, links = unknownPlan).router.open("clearlist://directions?trip=$trip&plan=$plan")
            assertEquals(trip, settings[AppSetting.OPEN_LIST_ID])
            assertEquals("", settings[AppSetting.OPEN_TRIP_DAY])

            settings.set(AppSetting.OPEN_LIST_ID, "")
            val none = Links()
            app(signedIn = false, links = none).router.open("clearlist://directions?trip=$trip&plan=$plan")
            assertEquals("", settings[AppSetting.OPEN_LIST_ID])
            assertTrue(none.opened.isEmpty())
        }

    @Test
    fun `what an open request does on the list's screen`() {
        val open = OpenFacts(false, true, true, false, 3, true, true)
        assertEquals(OpenOutcome.FOCUS_ADD, ListOpenAction.ADD.outcome(open))
        assertEquals(OpenOutcome.REFUSE_ADD, ListOpenAction.ADD.outcome(open.copy(canAdd = false)))
        assertEquals(OpenOutcome.NOTHING, ListOpenAction.ADD.outcome(open.copy(isViewOnly = true, canAdd = false)))
        assertEquals(OpenOutcome.OPEN_SHOPPING, ListOpenAction.SHOP.outcome(open))
        for (
        closed in
        listOf(open.copy(isGrocery = false), open.copy(isTemplate = true), open.copy(isViewOnly = true), open.copy(itemsLeft = 0))
        ) {
            assertEquals(OpenOutcome.NOTHING, ListOpenAction.SHOP.outcome(closed))
        }
        assertEquals(OpenOutcome.OPEN_REVIEW, ListOpenAction.REVIEW.outcome(open))
        assertEquals(OpenOutcome.NOTHING, ListOpenAction.REVIEW.outcome(open.copy(canReview = false)))
        assertEquals(OpenOutcome.NOTHING, ListOpenAction.REVIEW.outcome(open.copy(isSharedRemotely = false)))
    }

    @Test
    fun `the maps links are walking directions`() {
        assertEquals("google.navigation:q=38.6916,-9.216&mode=w", DirectionsLink.navigationUri(place))
        assertTrue(DirectionsLink.webUri(place).endsWith("destination=38.6916,-9.216&travelmode=walking"))
    }
}
