package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.IdTokenProvider
import com.mwbm.clearlist.core.network.InMemoryInviteTokenStore
import com.mwbm.clearlist.core.network.InMemoryPkceVerifierStore
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import com.mwbm.clearlist.core.sync.RemoteList
import com.mwbm.clearlist.core.sync.RemoteListItem
import com.mwbm.clearlist.core.sync.SharedPullCursor
import com.mwbm.clearlist.core.sync.SyncJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.Request
import okio.Buffer
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration

/**
 * Account changes with the auth client, the engine and its account transitions on an immediate main dispatcher, as
 * the app confines them (`Dispatchers.Main.immediate`, di/CoroutinesModule), and the real PostgREST client over a
 * scripted project, so every request shows which account's token it carried. iOS configures the engine for an
 * account only once `SupabaseManager` has moved to it: `commitIdentityTransition` resets the engine and moves the
 * lease (ServicesSupabaseManager.swift:549-559), the session follows (:591-596, :1451-1460), and the screens rebuilt
 * for the new `accountGeneration` (ClearlistApp.swift:200) configure it from their `.task` (ContentView.swift:91).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountTransitionOrderTest {
    private val prefs = InMemoryPreferenceStore()
    private val store = InMemoryStore()
    private val project = ScriptedProject()
    private lateinit var engine: SharedListSyncEngine
    private val listA = shared("A's", "user-a")
    private val listB = shared("B's", "user-b")
    private val eggs = ListItem(name = "Eggs")
    private val milk = ListItem(name = "Milk")

    private fun shared(
        name: String,
        scope: String,
    ) = ClearList(name = name, isSharedRemotely = true, sharedAccountScope = scope, shareRole = ShareRole.EDITOR, shareOwnerId = "owner")

    /** A's list holds eggs and B's holds milk, here and on the server. */
    private fun seed() {
        store.put(listA, eggs)
        store.put(listB, milk)
        project.serve(listA, eggs)
        project.serve(listB, milk)
    }

    /** The app's graph: work launched on its main scope starts at once, as on `Dispatchers.Main.immediate`. */
    private fun TestScope.app(session: SupabaseSession?): AuthClient {
        val main = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val auth = AuthClient(CONFIG, project, InMemorySessionStore(session), main, SharedListAccountTransitions(main) { engine })
        val rest = SupabaseRest(CONFIG, auth, InMemoryInviteTokenStore())
        engine = SharedListSyncEngine(auth, SupabaseSharedListBackend(rest, SupabaseRpc(CONFIG, auth, rest)), store, prefs, main)
        return auth
    }

    /** Lets every reply arrive and the work it starts finish (well short of the proactive refresh). */
    private fun TestScope.settle() {
        advanceTimeBy(1_000)
        runCurrent()
    }

    /** An edit of a shared item, as a repository reports it right after the local write. */
    private fun edit(
        item: ListItem,
        list: ClearList,
        quantity: Double,
    ): ListItem {
        val edited = item.copy(quantity = quantity)
        store.put(list, edited)
        engine.pushItem(edited, list)
        return edited
    }

    private fun journal(scope: String) = prefs.getString("clearlist.coopQueue.$scope.itemJournal").orEmpty()

    /** B's edit of its milk, as PostgREST receives it: only the changed field, with B's token. */
    private val milkPatchAsB get() = Sent("PATCH", "list_items?id=eq.${milk.id}&deleted_at=is.null&select=id", "b", """{"quantity":2.0}""")

    @Test
    fun `signing in from guest configures the engine for the new account, whose edits are journalled and sent as it`() =
        runTest {
            seed()
            val auth = app(session = null)
            // The launch pipeline configures the engine signed out.
            engine.configure()
            settle()

            auth.signInWithIdToken(IdTokenProvider.GOOGLE, "jwt", "nonce")
            settle()
            assertEquals("user-b", auth.accountScope)
            assertEquals(auth.accountLease, engine.configuredAccount)

            // Offline, B's edit waits in B's journal …
            project.offline = true
            edit(milk, listB, quantity = 2.0)
            settle()
            assertTrue(engine.hasUnsentItems(listB.id))
            assertTrue(milk.id.toString() in journal("user-b"), journal("user-b"))
            // … and goes out as B once back online.
            project.offline = false
            project.sent.clear()
            engine.flushQueues()
            settle()
            assertEquals(listOf(milkPatchAsB), project.writes())
            assertFalse(engine.hasUnsentItems(listB.id))
        }

    @Test
    fun `signing in with Apple in the browser, from guest, configures the engine for the new account`() =
        runTest {
            seed()
            val auth = app(session = null)
            engine.configure()
            settle()
            val main = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
            val flow =
                SignInFlow(
                    auth,
                    SignInProviders("web-client", "services-id"),
                    CONFIG,
                    InMemoryPkceVerifierStore(),
                    InMemoryAppSettings(),
                    main,
                )
            flow.beginApple()
            assertTrue(flow.handleCallback("clearlist://auth/callback?code=the-code"))
            settle()
            assertEquals("user-b", auth.accountScope)
            assertEquals(auth.accountLease, engine.configuredAccount)
            assertEquals(SignInState(), flow.state.value)
            // B's edit goes out as B.
            project.sent.clear()
            edit(milk, listB, quantity = 2.0)
            settle()
            assertEquals(listOf(milkPatchAsB), project.writes())
        }

    @Test
    fun `switching from A to B configures the engine for B, and nothing from A is sent or touches B`() =
        runTest {
            seed()
            val auth = app(SESSION_A)
            engine.configure()
            settle()
            // A's edit, made offline, waits in A's journal.
            project.offline = true
            val moreEggs = edit(eggs, listA, quantity = 12.0)
            settle()
            project.offline = false
            project.sent.clear()

            auth.signInWithIdToken(IdTokenProvider.GOOGLE, "jwt", "nonce")
            settle()
            assertEquals("user-b", auth.accountScope)
            assertEquals(auth.accountLease, engine.configuredAccount)
            // Once the switch began nothing went out as A; B's start-up pull went out as B.
            assertEquals(emptyList(), project.rest().filter { it.bearer != "b" })
            assertTrue(project.rest().any { it.method == "GET" && it.path.startsWith("list_items?list_id=eq.${listB.id}") })
            assertTrue(project.rest().none { listA.id.toString() in it.path || eggs.id.toString() in it.path })
            // A's edit stays in A's journal for A's next sign-in, and B's engine holds none of it.
            assertTrue(eggs.id.toString() in journal("user-a"), journal("user-a"))
            assertFalse(eggs.id.toString() in journal("user-b"))
            assertFalse(engine.hasUnsentItems(listA.id))

            // B's edit goes out as B; A's list is no longer this account's.
            project.sent.clear()
            edit(milk, listB, quantity = 2.0)
            engine.pushItem(moreEggs, listA)
            settle()
            assertEquals(listOf(milkPatchAsB), project.writes())
        }

    @Test
    fun `signing out configures the engine signed out, and nothing more is sent for the account`() =
        runTest {
            seed()
            val auth = app(SESSION_A)
            engine.configure()
            settle()
            project.offline = true
            val moreEggs = edit(eggs, listA, quantity = 12.0)
            settle()
            project.offline = false
            project.sent.clear()

            auth.signOut()
            settle()
            assertEquals("guest", auth.accountScope)
            assertEquals(auth.accountLease, engine.configuredAccount)
            assertEquals(emptyList(), project.sent)
            assertTrue(eggs.id.toString() in journal("user-a"), journal("user-a"))
            // Signed out, A's list isn't synced.
            engine.pushItem(moreEggs, listA)
            settle()
            assertEquals(emptyList(), project.sent)
        }

    @Test
    fun `a refused refresh signs out, and the engine is configured signed out without asking again`() =
        runTest {
            seed()
            project.refreshRefused = true
            // An expired session: the first request refreshes it, and the server refuses the refresh token.
            val auth = app(SESSION_A.copy(expiresAtEpochSecond = 1_000))
            engine.configure()
            settle()
            assertFalse(auth.isAuthenticated)
            assertEquals("guest", auth.accountScope)
            assertEquals(auth.accountLease, engine.configuredAccount)
            assertEquals(listOf("POST /auth/v1/token?grant_type=refresh_token"), project.sent.map { "${it.method} ${it.path}" })
        }

    @Test
    fun `a confirmed account deletion configures the engine signed out, and nothing more is sent for the deleted account`() =
        runTest {
            seed()
            val auth = app(SESSION_A)
            engine.configure()
            settle()
            project.sent.clear()

            auth.deleteAccount(IdTokenProvider.APPLE, "apple-token", "raw-nonce-0123456789", "code")
            settle()
            assertEquals("guest", auth.accountScope)
            assertEquals(auth.accountLease, engine.configuredAccount)
            assertNull(store.lists[listA.id])
            assertNotNull(store.lists[listB.id])
            assertEquals(listOf("POST /functions/v1/delete-account"), project.sent.map { "${it.method} ${it.path}" })
        }

    @Test
    fun `a switch while A's pull is in flight drops A's reply, and B's engine is B's`() =
        runTest {
            seed()
            val auth = app(SESSION_A)
            val held = CompletableDeferred<Unit>()
            project.pullGate = held
            engine.configure()
            settle()
            // A's start-up pull is waiting for the server.
            val pull = project.rest().last()
            assertEquals("GET" to "a", pull.method to pull.bearer)
            assertTrue(pull.path.startsWith("list_items?list_id=eq.${listA.id}"), pull.path)
            // Meanwhile someone renamed A's eggs on the server.
            project.serve(listA, eggs.copy(name = "Duck eggs"), updatedAt = "2026-10-28T13:00:00.000001+00:00")

            auth.signInWithIdToken(IdTokenProvider.GOOGLE, "jwt", "nonce")
            settle()
            held.complete(Unit)
            settle()
            // A's reply never lands, and A's cursor doesn't move.
            assertEquals("Eggs", store.item(eggs.id)?.name)
            assertNull(SharedPullCursor(prefs, "user-a").lastSync(listA.id))
            assertEquals(auth.accountLease, engine.configuredAccount)
            assertNotNull(SharedPullCursor(prefs, "user-b").lastSync(listB.id))

            project.sent.clear()
            edit(milk, listB, quantity = 2.0)
            settle()
            assertEquals(listOf(milkPatchAsB), project.writes())
        }

    private companion object {
        val CONFIG = SupabaseConfig("https://example.invalid", "anon")
        val SESSION_A = SupabaseSession("a", "ra", 4_102_444_800, "USER-A")
    }
}

/** One request as it reached the project: the path below `/rest/v1/` for the database, and the bearer token it carried. */
internal data class Sent(
    val method: String,
    val path: String,
    val bearer: String?,
    val body: String? = null,
)

/**
 * The Supabase project as the auth client and PostgREST client reach it over HTTP, answered by path. Signing in
 * makes the caller account B (`USER-B`, token `b`). Replies come back a millisecond later, on a later turn, as a
 * network reply reaches the main thread.
 */
internal class ScriptedProject : HttpTransport {
    val sent = mutableListOf<Sent>()
    var offline = false
    var refreshRefused = false

    /** Holds the next item pull until completed. */
    var pullGate: CompletableDeferred<Unit>? = null
    private val lists = HashMap<String, RemoteList>()
    private val items = HashMap<String, List<RemoteListItem>>()

    /** The server holds [list] with [listItems], as last written by someone else. */
    fun serve(
        list: ClearList,
        vararg listItems: ListItem,
        updatedAt: String = "2026-10-28T12:00:00.000001+00:00",
    ) {
        val id = list.id.toString()
        lists[id] =
            RemoteList(id, "owner", list.name, list.emoji, list.listType.raw, list.accentColorHex, updatedAt = "2026-10-28T12:00:00+00:00")
        items[id] =
            listItems.map {
                RemoteListItem(
                    id = it.id.toString(),
                    listId = id,
                    name = it.name,
                    emoji = it.emoji,
                    quantity = it.quantity,
                    unit = it.unit,
                    category = it.category.raw,
                    sortOrder = it.sortOrder,
                    isChecked = it.isChecked,
                    updatedAt = updatedAt,
                    lastModifiedBy = "someone-else",
                )
            }
    }

    /** Requests to the database. */
    fun rest(): List<Sent> = sent.filter { !it.path.startsWith("/") }

    /** Writes of shared-list rows: items and lists. */
    fun writes(): List<Sent> =
        rest().filter {
            it.method != "GET" &&
                (it.path.startsWith("list_items") || it.path.startsWith("grocery_lists"))
        }

    override suspend fun send(
        request: Request,
        timeout: Duration,
    ): HttpResponse {
        val url = request.url
        val query = url.encodedQuery?.let { "?$it" }.orEmpty()
        val body = request.body?.let { Buffer().also(it::writeTo).readUtf8() }
        val rest = url.encodedPath.removePrefix("/rest/v1/").takeIf { it != url.encodedPath }
        sent += Sent(request.method, (rest ?: url.encodedPath) + query, request.header("Authorization")?.removePrefix("Bearer "), body)
        delay(1)
        return when {
            url.encodedPath == "/auth/v1/token" && url.queryParameter("grant_type") in setOf("id_token", "pkce") ->
                HttpResponse(200, """{"access_token":"b","refresh_token":"rb","expires_in":3600,"user":{"id":"USER-B"}}""")
            url.encodedPath == "/auth/v1/token" ->
                if (refreshRefused) HttpResponse(400, """{"error":"invalid_grant"}""") else HttpResponse(503, "")
            url.encodedPath == "/functions/v1/delete-account" -> HttpResponse(200, """{"deleted":true}""")
            offline -> throw IOException("offline")
            rest != null -> database(request.method, rest, url.queryParameter("id"), url.queryParameter("list_id"))
            else -> HttpResponse(404, "")
        }
    }

    private suspend fun database(
        method: String,
        table: String,
        id: String?,
        listId: String?,
    ): HttpResponse =
        when {
            method == "GET" && table == "clearlist_profiles" -> HttpResponse(200, """[{"display_name":"Sam"}]""")
            method == "GET" && table == "grocery_lists" ->
                HttpResponse(
                    200,
                    SyncJson.encodeToString(ListSerializer(RemoteList.serializer()), listOfNotNull(lists[id?.removePrefix("eq.")])),
                )
            method == "GET" && table == "list_items" -> {
                pullGate?.let {
                    pullGate = null
                    it.await()
                }
                val rows = items[listId?.removePrefix("eq.")].orEmpty()
                HttpResponse(200, SyncJson.encodeToString(ListSerializer(RemoteListItem.serializer()), rows))
            }
            method == "GET" -> HttpResponse(200, "[]")
            method == "PATCH" -> HttpResponse(200, """[{"id":"${id?.removePrefix("eq.")}"}]""")
            else -> HttpResponse(201, "")
        }
}
