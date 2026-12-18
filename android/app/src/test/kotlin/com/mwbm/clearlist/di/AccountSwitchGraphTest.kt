package com.mwbm.clearlist.di

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.SharedListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.IdTokenProvider
import com.mwbm.clearlist.core.network.PersistedAuthState
import com.mwbm.clearlist.core.network.SessionStore
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Provider
import kotlin.time.Duration

/**
 * Account changes on the app's own Hilt graph: the auth client, the engine and its account transitions on the real
 * `Dispatchers.Main.immediate` (Robolectric runs tests on the main thread), over Room and DataStore, with only the
 * server scripted ([TestServer]) and the Keystore key replaced. One list is shared with both accounts, so
 * each has its own copy of it in Room (SYNC_SPEC §1.2), and every request shows the token it carried.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(AndroidJUnit4::class)
class AccountSwitchGraphTest {
    @get:Rule
    val hilt = HiltAndroidRule(this)

    private val project = Project()

    private val transport: HttpTransport = project

    /** The graph's server, offline until [transport] scripts it. */
    @Inject lateinit var testServer: TestServer

    // Through providers, so a test can store a session before the auth client first reads it.
    @Inject lateinit var auths: Provider<AuthClient>

    @Inject lateinit var engines: Provider<SharedListSyncEngine>

    @Inject lateinit var repositories: Provider<ListRepository>

    @Inject lateinit var store: SharedListStore

    @Inject lateinit var prefs: PreferenceStore

    @Inject lateinit var sessions: SessionStore

    @Inject @ApplicationScope
    lateinit var main: CoroutineScope

    private val milk = ListItem(id = MILK, name = "Milk")

    @Before
    fun inject() {
        hilt.inject()
        testServer.script(transport)
        // A and B each used this device before: each has its own copy of the shared list.
        runBlocking {
            for (scope in listOf(ACCOUNT_A, ACCOUNT_B)) {
                store.saveList(copyFor(scope))
                store.saveItem(LIST, milk, scope)
            }
        }
    }

    private fun copyFor(scope: String) =
        ClearList(
            id = LIST,
            name = "Party",
            isSharedRemotely = true,
            sharedAccountScope = scope,
            shareRole = ShareRole.EDITOR,
            shareOwnerId = "owner",
        )

    /** Runs [block] on the app's main-thread scope, as a screen would, running the main looper until it's done. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> onMain(block: suspend () -> T): T {
        val result = main.async { block() }
        waitFor { result.isCompleted }
        return result.getCompleted()
    }

    /** Waits for [condition], running the main looper meanwhile: Room results and replies resume there. */
    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out; sent ${project.sent}" }
            MainLooper.idle()
            Thread.sleep(5)
        }
    }

    private fun pulled(token: String) =
        project.sent.any {
            it.method == "GET" &&
                it.path.startsWith("list_items?list_id=eq.$LIST") &&
                it.bearer == token
        }

    private fun journal(scope: String) = prefs.getString("clearlist.coopQueue.$scope.itemJournal").orEmpty()

    private fun copy(scope: String) = runBlocking { checkNotNull(store.list(LIST, scope)) }

    private fun milkIn(scope: String) = runBlocking { checkNotNull(store.item(MILK, scope)).item }

    private fun tickMilk(scope: String) {
        val list = copy(scope)
        onMain { repositories.get().toggle(list, MILK) }
    }

    @Test
    fun `signing in from guest on the main thread, the new account's edit is journalled under it and sent as it`() {
        val auth = auths.get()
        // The launch pipeline configures the engine signed out.
        onMain { engines.get().configure() }

        onMain { auth.signInWithIdToken(IdTokenProvider.GOOGLE, "jwt-b", "nonce") }
        assertEquals(ACCOUNT_B, auth.accountScope)
        waitFor { pulled("b") }

        // Offline, B's tick waits in B's journal …
        project.offline = true
        tickMilk(ACCOUNT_B)
        waitFor { MILK.toString() in journal(ACCOUNT_B) }
        // The tick's send has been tried and refused, so none of it is still on its way once back online (the journal is
        // written before the send: under load the send went out online after the log was cleared, beside the flush's).
        waitFor { project.refused.any { it.method == "PATCH" && it.path.startsWith("list_items?id=eq.$MILK") } }
        assertTrue(engines.get().hasUnsentItems(LIST))
        // … and goes out as B once back online.
        project.offline = false
        project.sent.clear()
        onMain { engines.get().flushQueues() }
        waitFor { project.writes().isNotEmpty() }
        val patch = project.writes().single()
        assertEquals(
            listOf("PATCH", "list_items?id=eq.$MILK&deleted_at=is.null&select=id,is_checked,tick_pending_by,crossed_out_at", "b"),
            listOf(patch.method, patch.path, patch.bearer),
        )
        assertTrue(patch.body, """"is_checked":true""" in patch.body.orEmpty())
        // A's copy is A's own.
        assertFalse(milkIn(ACCOUNT_A).isChecked)
    }

    @Test
    fun `switching from A to B on the main thread, B's edit is sent as B and nothing of A's goes out or reaches B's copy`() {
        sessions.saveState(PersistedAuthState(SupabaseSession("a", "ra", 4_102_444_800, ACCOUNT_A.uppercase())))
        val auth = auths.get()
        assertEquals(ACCOUNT_A, auth.accountScope)
        onMain { engines.get().configure() }
        waitFor { pulled("a") }
        // A ticks its copy offline: the tick waits in A's journal.
        project.offline = true
        tickMilk(ACCOUNT_A)
        waitFor { MILK.toString() in journal(ACCOUNT_A) }
        // The tick's send has been tried and refused, so none of it is still on its way once back online.
        waitFor { project.refused.any { it.method == "PATCH" && it.path.startsWith("list_items?id=eq.$MILK") } }
        project.offline = false
        project.sent.clear()

        onMain { auth.signInWithIdToken(IdTokenProvider.GOOGLE, "jwt-b", "nonce") }
        assertEquals(ACCOUNT_B, auth.accountScope)
        waitFor { pulled("b") }
        // Nothing went out as A once the switch began, and A's unsent tick wasn't replayed as B.
        assertEquals(emptyList<Sent>(), project.rest().filter { it.bearer != "b" })
        assertEquals(emptyList<Sent>(), project.writes())
        assertTrue(MILK.toString() in journal(ACCOUNT_A))
        assertTrue(milkIn(ACCOUNT_A).isChecked)
        assertFalse(milkIn(ACCOUNT_B).isChecked)

        tickMilk(ACCOUNT_B)
        waitFor { project.writes().isNotEmpty() }
        val patch = project.writes().single()
        assertEquals(
            listOf("PATCH", "list_items?id=eq.$MILK&deleted_at=is.null&select=id,is_checked,tick_pending_by,crossed_out_at", "b"),
            listOf(patch.method, patch.path, patch.bearer),
        )
        assertTrue(milkIn(ACCOUNT_B).isChecked)
        assertTrue(MILK.toString() in journal(ACCOUNT_A))
    }

    /** One request as it reached the project: the path below `/rest/v1/` for the database, and the token it carried. */
    data class Sent(
        val method: String,
        val path: String,
        val bearer: String?,
        val body: String?,
    )

    /**
     * The Supabase project over HTTP, answered by path; an ID token `jwt-b` signs in as B. Replies come back on
     * another thread, so the caller resumes on the main thread's next turn, as OkHttp's callbacks do.
     */
    class Project : HttpTransport {
        val sent = CopyOnWriteArrayList<Sent>()

        /** The requests [offline] refused. */
        val refused = CopyOnWriteArrayList<Sent>()

        @Volatile var offline = false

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
            val body = request.body?.let { Buffer().also(it::writeTo).readUtf8() }
            val table = url.encodedPath.removePrefix("/rest/v1/").takeIf { it != url.encodedPath }
            val path = (table ?: url.encodedPath) + url.encodedQuery?.let { "?$it" }.orEmpty()
            val record = Sent(request.method, path, request.header("Authorization")?.removePrefix("Bearer "), body)
            sent += record
            return withContext(Dispatchers.IO) {
                when {
                    url.encodedPath == "/auth/v1/token" && url.queryParameter("grant_type") == "id_token" -> {
                        val user = if (body.orEmpty().contains("jwt-b")) ACCOUNT_B else ACCOUNT_A
                        val token = if (user == ACCOUNT_B) "b" else "a"
                        HttpResponse(
                            200,
                            """{"access_token":"$token","refresh_token":"r$token","expires_in":3600,"user":{"id":"${user.uppercase()}"}}""",
                        )
                    }
                    table == null -> HttpResponse(404, "")
                    offline -> {
                        refused += record
                        throw IOException("offline")
                    }
                    request.method == "GET" && table == "clearlist_profiles" -> HttpResponse(200, """[{"display_name":"Sam"}]""")
                    request.method == "GET" && table == "grocery_lists" ->
                        HttpResponse(
                            200,
                            """[{"id":"$LIST","user_id":"owner","name":"Party","emoji":"${copyEmoji()}","list_type":"general",""" +
                                """"accent_color_hex":"${copyAccent()}","updated_at":"2026-10-28T12:00:00+00:00"}]""",
                        )
                    request.method == "GET" && table == "list_items" ->
                        HttpResponse(
                            200,
                            """[{"id":"$MILK","list_id":"$LIST","name":"Milk","quantity":1.0,"unit":"${ListItem(
                                name = "Milk",
                            ).unit}","category":"other","sort_order":0,""" +
                                """"is_checked":false,"updated_at":"2026-10-28T12:00:00.000001+00:00","last_modified_by":"owner"}]""",
                        )
                    request.method == "GET" -> HttpResponse(200, "[]")
                    request.method == "PATCH" -> HttpResponse(200, """[{"id":"${url.queryParameter("id")?.removePrefix("eq.")}"}]""")
                    else -> HttpResponse(201, "")
                }
            }
        }

        private fun copyEmoji() = ClearList(name = "Party").emoji

        private fun copyAccent() = ClearList(name = "Party").accentColorHex
    }

    private companion object {
        const val ACCOUNT_A = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        const val ACCOUNT_B = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
        val LIST: UUID = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val MILK: UUID = UUID.fromString("22222222-2222-4222-8222-222222222222")
    }
}
