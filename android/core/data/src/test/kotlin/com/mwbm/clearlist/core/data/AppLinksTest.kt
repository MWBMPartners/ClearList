package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.TripDayLink
import com.mwbm.clearlist.core.network.AcceptInviteResult
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.DeepLink
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemoryInviteTokenStore
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.NetworkErrorText
import com.mwbm.clearlist.core.network.OutgoingShare
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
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

    private fun TestScope.app(signedIn: Boolean): App {
        val offline = HttpTransport { _, _ -> throw IllegalStateException("no network in this test") }
        val session = if (signedIn) SupabaseSession("jwt", "r", 4_102_444_800, "USER-A") else null
        val auth = AuthClient(SupabaseConfig("https://example.invalid", "anon"), offline, InMemorySessionStore(session), backgroundScope)
        val engine = SharedListSyncEngine(auth, backend, store, InMemoryPreferenceStore(), backgroundScope)
        val invites = InviteRedemption(auth, settings, engine, backgroundScope)
        return App(auth, invites, AppLinkRouter(settings, outgoing, invites, imports) { shortcuts += it })
    }

    private val invite = "https://clearl1st.mwbm.io/join?token=abc123"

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
    fun `a join while signed out waits for sign-in and says so`() =
        runTest {
            val app = app(signedIn = false)
            app.router.open(invite)
            assertEquals("abc123", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertEquals(JoinNotice.SignInToJoin, app.invites.notice.value)
            app.invites.dismissNotice()
            assertNull(app.invites.notice.value)
            // Still signed out at the next launch: it keeps waiting.
            app.invites.redeemPendingIfPossible()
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
            app.router.open("clearlist://list?id=ABC")
            assertEquals("ABC", settings[AppSetting.OPEN_LIST_ID])
            app.router.open("clearlist://addItems?listId=L1&items=Milk,Eggs")
            app.router.open("clearlist://recipe?code=XYZ")
            app.router.open("clearlist://settings")
            assertEquals(listOf(DeepLink.AddItems("L1", listOf("Milk", "Eggs"), null), DeepLink.Recipe("XYZ")), imported)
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
            app.router.open("clearlist://list?id=ABC")
            app.router.open("clearlist://list?id=ABC&stop=$stop&day=2026-02-30")
            app.router.open("clearlist://list?id=ABC&stop=not-a-uuid&day=2026-06-02")
            app.router.open("clearlist://list?id=ABC&stop=$stop")
            assertEquals("", settings[AppSetting.OPEN_TRIP_DAY])
            assertEquals("ABC", settings[AppSetting.OPEN_LIST_ID], "The list itself still opens")
        }

    @Test
    fun `a shortcut runs its intent, unless a web page opened it, and never on the sign-in screen`() =
        runTest {
            val app = app(signedIn = false)
            app.router.open("clearlist://shortcut/ReadGroceryList")
            app.router.open("clearlist://shortcut/CheckOffItems?listName=Groceries&itemNames=milk", fromBrowser = true)
            app.router.openOnSignIn("clearlist://shortcut/StartShopping")
            // The other routes are links iOS opens from anywhere, a page too.
            app.router.open("clearlist://list?id=ABC", fromBrowser = true)
            assertEquals(listOf(DeepLink.Shortcut("ReadGroceryList", emptyMap())), shortcuts)
            assertEquals("ABC", settings[AppSetting.OPEN_LIST_ID])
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
            runCurrent()
            assertEquals(JoinNotice.Failed("This invite has expired"), app.invites.notice.value)
            assertEquals("", settings[AppSetting.OPEN_LIST_ID])
        }

    @Test
    fun `an invite kept from before sign-in is redeemed once, at the next launch`() =
        runTest {
            val app = app(signedIn = true)
            settings.set(AppSetting.PENDING_INVITE_TOKEN, "t1")
            backend.acceptResult = AcceptInviteResult(error = "This invite has expired")
            app.invites.redeemPendingIfPossible()
            runCurrent()
            assertEquals("", settings[AppSetting.PENDING_INVITE_TOKEN])
            assertEquals(1, backend.calls.count { it == "accept" })
            app.invites.redeemPendingIfPossible()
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
     * `error.localizedDescription` says (ContentView.swift `join(token:)`): the server's reason, iOS's account-unavailable
     * text, `SupabaseError`'s wording for a refused request, and `NSURLError`'s for one that got no reply, never the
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
                    { throw UnknownHostException("Unable to resolve host \"example.invalid\"") } to NetworkErrorText.OFFLINE,
                    { throw SocketTimeoutException("timeout") } to NetworkErrorText.TIMED_OUT,
                    { throw ConnectException("Failed to connect to /10.0.2.2:443") } to NetworkErrorText.CANNOT_CONNECT,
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
            runCurrent()
            // The fake's "accept failed" never shows: the alert reads as iOS's for a dropped connection.
            assertEquals(JoinNotice.Failed(NetworkErrorText.CONNECTION_LOST), app.invites.notice.value)
        }
}
