package com.mwbm.clearlist.di

import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppStartup
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PersonalBackup
import com.mwbm.clearlist.core.data.SharedListStore
import com.mwbm.clearlist.core.data.UnassignedListsBackup
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.IdTokenProvider
import com.mwbm.clearlist.core.network.OkHttpTransport
import com.mwbm.clearlist.core.network.PersistedAuthState
import com.mwbm.clearlist.core.network.SessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.PreferenceStore
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Provider

/**
 * The personal backup (iOS `SupabaseSyncService.syncAll`; API_CONTRACT §8) on the app's own Hilt graph: Room, DataStore,
 * the real auth client, engine and account transitions, the start-up pipeline's steps, and the real PostgREST client
 * over OkHttp to a MockWebServer standing in for Supabase (the production host is rewritten to it; every path, header
 * and body is as sent). It runs only signed in, for the account's own personal lists (`backupAccountScope`), one bulk
 * upsert per table with items in chunks of 400, then only what changed; each account keeps its own ledger; an account
 * change cuts a backup off without a ledger; a pending deletion sends nothing, and a confirmed one removes the ledger.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(AndroidJUnit4::class)
class PersonalBackupGraphTest {
    @get:Rule
    val hilt = HiltAndroidRule(this)

    private val supabase = Supabase()
    private val server = MockWebServer().apply { dispatcher = supabase }

    /** OkHttp as the app uses it, with the production project's host sent to [server] instead. */
    private val transport: HttpTransport =
        OkHttpTransport(
            OkHttpClient
                .Builder()
                .addInterceptor { chain ->
                    val request = chain.request()
                    val local =
                        request.url
                            .newBuilder()
                            .scheme("http")
                            .host(server.hostName)
                            .port(server.port)
                            .build()
                    chain.proceed(request.newBuilder().url(local).build())
                }.build(),
        )

    /** The graph's server, offline until [transport] scripts it. */
    @Inject lateinit var testServer: TestServer

    @Inject lateinit var sessions: SessionStore

    // Through providers, so a test can store a session before the auth client first reads it.
    @Inject lateinit var auth: Provider<AuthClient>

    @Inject lateinit var startup: Provider<AppStartup>

    @Inject lateinit var lists: Provider<ListStore>

    @Inject lateinit var stored: Provider<SharedListStore>

    @Inject lateinit var repository: Provider<ListRepository>

    @Inject lateinit var unassigned: Provider<UnassignedListsBackup>

    @Inject lateinit var prefs: PreferenceStore

    @Inject @ApplicationScope
    lateinit var main: CoroutineScope

    @Before
    fun start() {
        server.start()
        hilt.inject()
        testServer.script(transport)
    }

    @After
    fun stop() {
        server.close()
    }

    private fun signedIn(account: String) =
        sessions.saveState(PersistedAuthState(SupabaseSession(token(account), "refresh", 4_102_444_800, account.uppercase())))

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> onMain(block: suspend () -> T): T {
        val result = main.async { block() }
        waitFor { result.isCompleted }
        result.getCompletionExceptionOrNull()?.let { throw it }
        return result.getCompleted()
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out; the server saw ${supabase.seen()}" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    /** The tabs appear for the current account in the foreground (iOS ContentView's `.task`), and its local steps finish. */
    private fun launch() =
        onMain {
            startup.get().launch(auth.get().accountLease, isActive = true)?.join()
        }

    /** Back in the foreground (iOS `scenePhase` becoming active). */
    private fun foreground() = onMain { startup.get().foreground()?.join() }

    private fun ledger(account: String): Map<String, String>? =
        prefs.getString(PersonalBackup.ledgerKey(account))?.let { saved ->
            Json.parseToJsonElement(saved).jsonObject.mapValues { it.value.jsonPrimitive.content }
        }

    /** A personal list stored for [backupScope], with [count] items. */
    private fun personal(
        name: String,
        backupScope: String,
        count: Int = 1,
    ): ClearList {
        val list = ClearList(name = name, backupAccountScope = backupScope)
        onMain { lists.get().insertList(list, (1..count).map { ListItem(name = "$name item $it") }) }
        return list
    }

    private fun sentLists() = supabase.backups("grocery_lists")

    private fun sentItems() = supabase.backups("list_items")

    private fun JsonArray.ids() =
        map {
            it.jsonObject
                .getValue("id")
                .jsonPrimitive.content
        }

    private fun JsonArray.names() =
        map {
            it.jsonObject
                .getValue("name")
                .jsonPrimitive.content
        }

    @Test
    fun `signed in, the launch backs up the account's personal lists, items in chunks of 400, then only what changes`() {
        signedIn(ACCOUNT_A)
        val big = personal("Big shop", ACCOUNT_A, count = 401)
        val small = personal("Picnic", ACCOUNT_A)
        personal("Someone else's", ACCOUNT_B)
        personal("From before sign-in", ClearList.UNASSIGNED_SCOPE)
        onMain { lists.get().insertList(ClearList(name = "Weekly", backupAccountScope = ACCOUNT_A, isTemplate = true)) }
        onMain { lists.get().insertList(ClearList(name = "Last trip", backupAccountScope = ACCOUNT_A, isArchived = true)) }

        launch()
        waitFor { sentItems().size == 2 && ledger(ACCOUNT_A) != null }
        val (listRequest, listRows) = sentLists().single()
        assertEquals(setOf("Big shop", "Picnic"), listRows.names().toSet())
        assertEquals("Bearer ${token(ACCOUNT_A)}", listRequest.headers["Authorization"])
        assertEquals(SupabaseConfig.PRODUCTION.anonKey, listRequest.headers["apikey"])
        assertEquals("resolution=merge-duplicates,return=minimal", listRequest.headers["Prefer"])
        assertTrue(listRequest.headers["Content-Type"]!!.startsWith("application/json"))
        for (row in listRows.map { it.jsonObject }) {
            assertEquals(JsonPrimitive(ACCOUNT_A), row["user_id"])
            // A personal list's own flags go too: nobody else owns it (API_CONTRACT §8).
            assertNotNull(row["is_pinned"])
            assertNotNull(row["is_archived"])
            assertNoServerOwnedColumns(row)
        }
        assertEquals(listOf(big.id.toString(), small.id.toString()).sorted(), listRows.ids().sorted())
        // Lists first, then their 402 items in chunks of 400, each item once, each list's sorted by id.
        assertTrue(sentItems().all { supabase.order(listRequest) < supabase.order(it.first) })
        assertEquals(listOf(400, 2), sentItems().map { it.second.size })
        val itemRows = sentItems().flatMap { it.second }.map { it.jsonObject }
        assertEquals(402, itemRows.map { it.getValue("id").jsonPrimitive.content }.toSet().size)
        val bigIds = itemRows.filter { it["list_id"] == JsonPrimitive(big.id.toString()) }.map { it.getValue("id").jsonPrimitive.content }
        assertEquals(401, bigIds.size)
        assertEquals(bigIds.sorted(), bigIds)
        itemRows.forEach(::assertNoServerOwnedColumns)
        assertEquals(setOf(big.id.toString(), small.id.toString()), ledger(ACCOUNT_A)!!.keys)

        // Nothing changed: the next foreground sends nothing. Then one item of the small list changes: only it goes.
        foreground()
        val before = ledger(ACCOUNT_A)!!
        onMain {
            repository.get().editItem(
                small,
                stored
                    .get()
                    .items(small.id, ACCOUNT_A)
                    .single()
                    .id,
            ) { it.copy(quantity = 3.0) }
        }
        foreground()
        waitFor { sentLists().size == 2 && sentItems().size == 3 && ledger(ACCOUNT_A) != before }
        assertEquals(listOf("Picnic"), sentLists()[1].second.names())
        assertEquals(1, sentItems()[2].second.size)
        assertEquals(JsonPrimitive(3.0), sentItems()[2].second.single().jsonObject["quantity"])
        assertEquals(before.getValue(big.id.toString()), ledger(ACCOUNT_A)!!.getValue(big.id.toString()))
        assertEquals(2, sentLists().size)
    }

    @Test
    fun `without an account nothing is backed up, and lists made before signing in stay with no account`() {
        // Signed out: the starter Groceries and a new list are unassigned (iOS `bindNewPersonalList`), and nothing goes.
        launch()
        val before = onMain { repository.get().createList(ClearList(name = "Picnic")) }
        assertEquals(ClearList.UNASSIGNED_SCOPE, before.backupAccountScope)
        foreground()

        // Signing in adopts nothing (Back Up Unassigned Personal Lists does, below): only a list made now is this account's.
        supabase.signInAs = ACCOUNT_A
        onMain { auth.get().signInWithIdToken(IdTokenProvider.GOOGLE, "google-id-token", "nonce") }
        launch()
        val after = onMain { repository.get().createList(ClearList(name = "Barbecue")) }
        assertEquals(ACCOUNT_A, after.backupAccountScope)
        foreground()
        // The runs before it found nothing of A's and left an empty ledger; this one records the list it sent.
        waitFor { ledger(ACCOUNT_A)?.keys == setOf(after.id.toString()) }
        assertEquals(listOf("Barbecue"), sentLists().flatMap { it.second.names() })
        assertNull(ledger(ClearList.GUEST_SCOPE))
    }

    @Test
    fun `after an account switch only the new account's lists go, with its token and under its own ledger`() {
        signedIn(ACCOUNT_A)
        val mine = personal("A's list", ACCOUNT_A)
        val theirs = personal("B's list", ACCOUNT_B)
        launch()
        waitFor { ledger(ACCOUNT_A) != null }
        val aLedger = ledger(ACCOUNT_A)!!

        supabase.signInAs = ACCOUNT_B
        onMain { auth.get().signInWithIdToken(IdTokenProvider.GOOGLE, "google-id-token", "nonce") }
        launch()
        waitFor { ledger(ACCOUNT_B) != null }
        assertEquals(listOf(listOf("A's list"), listOf("B's list")), sentLists().map { it.second.names() })
        val (bRequest, bRows) = sentLists()[1]
        assertEquals("Bearer ${token(ACCOUNT_B)}", bRequest.headers["Authorization"])
        assertEquals(JsonPrimitive(ACCOUNT_B), bRows.single().jsonObject["user_id"])
        assertEquals(setOf(theirs.id.toString()), ledger(ACCOUNT_B)!!.keys)
        assertEquals(aLedger, ledger(ACCOUNT_A))

        // Signed out, nothing goes. Back as A (a new generation), A's unchanged list isn't sent again; a change to it is.
        onMain { auth.get().signOut() }
        launch()
        foreground()
        supabase.signInAs = ACCOUNT_A
        onMain { auth.get().signInWithIdToken(IdTokenProvider.GOOGLE, "google-id-token", "nonce") }
        launch()
        onMain { repository.get().rename(mine, "A's list, renamed") }
        foreground()
        waitFor { sentLists().size == 3 }
        assertEquals(listOf("A's list, renamed"), sentLists()[2].second.names())
        assertEquals("Bearer ${token(ACCOUNT_A)}", sentLists()[2].first.headers["Authorization"])
    }

    @Test
    fun `a backup the account changes under sends nothing more and keeps no ledger, so the next one sends it all`() {
        signedIn(ACCOUNT_A)
        personal("A's list", ACCOUNT_A, count = 3)
        supabase.holdLists = CountDownLatch(1)
        launch()
        waitFor { supabase.listsHeld.count == 0L }
        onMain { auth.get().signOut() }
        supabase.holdLists!!.countDown()
        // The reply belongs to the old account: refused, so no items follow and no ledger is kept.
        waitFor { supabase.listsAnswered.get() }
        supabase.holdLists = null
        supabase.signInAs = ACCOUNT_A
        onMain { auth.get().signInWithIdToken(IdTokenProvider.GOOGLE, "google-id-token", "nonce") }
        launch()
        waitFor { sentItems().isNotEmpty() && ledger(ACCOUNT_A) != null }
        assertEquals(2, sentLists().size)
        assertEquals(1, sentItems().size)
        assertEquals(3, sentItems().single().second.size)
        assertTrue(supabase.order(sentItems().single().first) > supabase.order(sentLists()[1].first))
    }

    /**
     * M12f: Settings ▸ Back Up Unassigned Personal Lists (iOS `adoptUnassignedPersonalLists`, then `syncAll`) makes the
     * lists made before signing in the account's and backs them up at once; another account's stay out.
     */
    @Test
    fun `Back Up Unassigned Personal Lists sends the lists made before signing in, and no other account's`() {
        launch()
        val before = onMain { repository.get().createList(ClearList(name = "Picnic")) }
        personal("Someone else's", ACCOUNT_B)
        supabase.signInAs = ACCOUNT_A
        onMain { auth.get().signInWithIdToken(IdTokenProvider.GOOGLE, "google-id-token", "nonce") }
        launch()
        foreground()
        assertTrue(sentLists().isEmpty())

        assertNull(onMain { unassigned.get().run().await() })
        waitFor { ledger(ACCOUNT_A)?.keys?.contains(before.id.toString()) == true }
        val names = sentLists().flatMap { it.second.names() }
        assertTrue(names.toString(), "Picnic" in names && "Groceries" in names)
        assertFalse(names.toString(), "Someone else's" in names)
        assertEquals(ACCOUNT_A, onMain { stored.get().list(before.id, ACCOUNT_A) }!!.backupAccountScope)
    }

    @Test
    fun `while a deletion is pending nothing is backed up, and a confirmed deletion removes the account's ledger`() {
        signedIn(ACCOUNT_A)
        val mine = personal("A's list", ACCOUNT_A)
        launch()
        waitFor { ledger(ACCOUNT_A) != null }

        supabase.deletion = 503
        onMain { runCatching { auth.get().deleteAccount("google-id-token", "nonce") } }
        assertTrue(auth.get().hasPendingAccountDeletion)
        onMain { repository.get().rename(mine, "Changed meanwhile") }
        foreground()
        // Settle: whatever the foreground started has run (it reads Room, then would send).
        repeat(20) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }
        assertEquals(1, sentLists().size)

        supabase.deletion = 200
        onMain { auth.get().retryAccountDeletion() }
        assertFalse(auth.get().isAuthenticated)
        assertNull(ledger(ACCOUNT_A))
        // The personal list stays on this device, still A's, so no other account backs it up.
        assertEquals("Changed meanwhile", onMain { stored.get().list(mine.id, ClearList.GUEST_SCOPE) }!!.name)
        supabase.signInAs = ACCOUNT_B
        onMain { auth.get().signInWithIdToken(IdTokenProvider.GOOGLE, "google-id-token", "nonce") }
        launch()
        val bList = onMain { repository.get().createList(ClearList(name = "B's list")) }
        foreground()
        waitFor { ledger(ACCOUNT_B)?.keys == setOf(bList.id.toString()) }
        assertEquals(listOf("B's list"), sentLists()[1].second.names())
        assertEquals(2, sentLists().size)
    }

    private fun assertNoServerOwnedColumns(row: JsonObject) {
        for (column in listOf("deleted_at", "updated_at", "created_at", "version", "last_modified_by", "last_modified_at")) {
            assertFalse("$column in $row", column in row)
        }
    }

    /**
     * Supabase as far as the backup and the start-up around it reach it: sessions for [signInAs], the deletion function
     * answering [deletion], profiles with a name, and success for every write. [holdLists] holds the next list upsert's
     * reply until it is counted down ([listsHeld] says it arrived, [listsAnswered] that the reply went).
     */
    class Supabase : Dispatcher() {
        val requests = CopyOnWriteArrayList<RecordedRequest>()

        @Volatile var signInAs: String = ACCOUNT_B

        @Volatile var deletion: Int = 200

        @Volatile var holdLists: CountDownLatch? = null
        val listsHeld = CountDownLatch(1)
        val listsAnswered =
            java.util.concurrent.atomic
                .AtomicBoolean(false)

        fun seen(): List<String> = requests.map { "${it.method} ${it.target}" }

        /** When [request] arrived, among all of them. */
        fun order(request: RecordedRequest): Int = requests.indexOf(request)

        /** The backup's upserts to [table], with their rows, in the order they arrived. */
        fun backups(table: String): List<Pair<RecordedRequest, JsonArray>> =
            requests
                .filter { it.method == "POST" && it.url.encodedPath == "/rest/v1/$table" }
                .map { it to Json.parseToJsonElement(it.body!!.utf8()).jsonArray }

        override fun dispatch(request: RecordedRequest): MockResponse {
            requests += request
            val path = request.url.encodedPath
            return when {
                path == "/auth/v1/token" ->
                    reply(
                        200,
                        """{"access_token":"${token(
                            signInAs,
                        )}","refresh_token":"r","expires_in":3600,"user":{"id":"${signInAs.uppercase()}"}}""",
                    )
                path == "/functions/v1/delete-account" ->
                    if (deletion == 200) reply(200, """{"deleted":true}""") else reply(deletion, """{"error":"Try again later."}""")
                request.method == "POST" && path == "/rest/v1/grocery_lists" -> {
                    holdLists?.let { hold ->
                        listsHeld.countDown()
                        hold.await(10, TimeUnit.SECONDS)
                        listsAnswered.set(true)
                    }
                    reply(201, "")
                }
                request.method == "GET" && path == "/rest/v1/clearlist_profiles" -> reply(200, """[{"display_name":"Sam"}]""")
                request.method == "GET" -> reply(200, "[]")
                else -> reply(201, "")
            }
        }

        private fun reply(
            code: Int,
            body: String,
        ) = MockResponse
            .Builder()
            .code(code)
            .body(body)
            .build()
    }

    private companion object {
        const val ACCOUNT_A = "9f1c6a3e-0000-4000-8000-00000000000a"
        const val ACCOUNT_B = "9f1c6a3e-0000-4000-8000-00000000000b"

        fun token(account: String) = "token-${account.last()}"
    }
}
