package com.mwbm.clearlist.di

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.SharedListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.ShareOut
import com.mwbm.clearlist.core.featureslogic.ShareOutStrategy
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.PersistedAuthState
import com.mwbm.clearlist.core.network.SessionStore
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.ListAlerts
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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Provider
import kotlin.time.Duration as KotlinDuration

/**
 * Who's getting what end to end on the app's Hilt graph (M9a): the repository, the engine and the real alert batcher
 * on the main thread, over Room, with the real PostgREST and Edge Function clients and only the project scripted
 * ([TestServer]). Giving a shared item to a member sends who together, writes the feed's `assigned` (with the name),
 * and once the `given` pause is over (on Robolectric's clock) asks `list-notify` to tell them; claiming says
 * `claimed`, nobody says `unassigned`, and neither tells anyone (iOS `itemAssigned`, ServicesSharedListSyncEngine.swift:675-686;
 * `ListAlerts.itemGiven`; API_CONTRACT §3.12). Sharing out (M9b) gives several at once with no feed entries
 * (`itemsAssigned`, :655-660).
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(AndroidJUnit4::class)
class AssignmentsGraphTest {
    @get:Rule
    val hilt = HiltAndroidRule(this)

    private val project = Project()

    /** The graph's server, offline until [project] scripts it. */
    @Inject lateinit var testServer: TestServer

    // Through providers, so the session is stored before the auth client first reads it.
    @Inject lateinit var auths: Provider<AuthClient>

    @Inject lateinit var engines: Provider<SharedListSyncEngine>

    @Inject lateinit var repositories: Provider<ListRepository>

    @Inject lateinit var store: SharedListStore

    @Inject lateinit var sessions: SessionStore

    @Inject @ApplicationScope
    lateinit var main: CoroutineScope

    private val list =
        ClearList(
            id = LIST,
            name = "Party",
            isSharedRemotely = true,
            sharedAccountScope = ACCOUNT,
            shareRole = ShareRole.EDITOR,
            shareOwnerId = JO,
        )
    private val milk = ListItem(id = MILK, name = "Milk")
    private val jo = AssignablePerson("Jo", JO, "#FF6B6B")
    private val me = AssignablePerson("Xavi", ACCOUNT, "#5856D6", isMe = true)

    @Before
    fun start() {
        hilt.inject()
        testServer.script(project)
        sessions.saveState(PersistedAuthState(SupabaseSession("a", "ra", 4_102_444_800, ACCOUNT.uppercase())))
        runBlocking {
            store.saveList(list)
            store.saveItem(LIST, milk, ACCOUNT)
        }
        assertEquals(ACCOUNT, auths.get().accountScope)
        onMain { engines.get().configure() }
        waitFor { project.sent.any { it.method == "GET" && it.path.startsWith("/rest/v1/list_items?list_id=eq.$LIST") } }
        // That first pull sends Milk, which the server lacks. Waiting for it to land keeps what a test then stores out
        // of that push: under a loaded run the push could otherwise read Bread and Cake too, and send them as rows.
        waitFor { sent("POST", "/rest/v1/list_items").isNotEmpty() && !engines.get().hasUnsentItems(LIST) }
        project.sent.clear()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> onMain(block: suspend () -> T): T {
        val result = main.async { block() }
        waitFor { result.isCompleted }
        return result.getCompleted()
    }

    /** Waits for [condition], running the main looper meanwhile: replies resume there. */
    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "Timed out; sent ${project.sent}" }
            MainLooper.idle()
            Thread.sleep(5)
        }
    }

    /** Robolectric's clock moves on by [time]: the main thread's delayed work (the alert batcher's pause) runs. */
    private fun later(time: KotlinDuration) {
        MainLooper.idleFor(Duration.ofMillis(time.inWholeMilliseconds))
    }

    private fun sent(
        method: String,
        path: String,
    ) = project.sent.filter { it.method == method && it.path.startsWith(path) && !it.isProgress() }

    /** The counts report for other members' shopping notices (W28), which these tests aren't about. */
    private fun Sent.isProgress() = path.startsWith("/functions/v1/list-notify") && body.orEmpty().contains("\"kind\":\"progress\"")

    private fun Sent.json(): JsonObject =
        Json.parseToJsonElement(checkNotNull(body)).let {
            if (it is JsonObject) it else it.jsonArray.single().jsonObject
        }

    private fun JsonObject.text(key: String): String? = this[key]?.jsonPrimitive?.takeIf { it.isString }?.content

    @Test
    fun `giving an item to a member sends who together and the feed's assigned, and list-notify tells them after the pause`() {
        onMain { repositories.get().assign(list, MILK, jo) }
        waitFor { sent("PATCH", "/rest/v1/list_items?id=eq.$MILK").isNotEmpty() }

        val patch = sent("PATCH", "/rest/v1/list_items?id=eq.$MILK").single().json()
        assertEquals(setOf("assignee_id", "assignee_name"), patch.keys)
        assertEquals(JO, patch.text("assignee_id"))
        assertEquals("Jo", patch.text("assignee_name"))
        waitFor { sent("POST", "/rest/v1/list_activity").isNotEmpty() }
        val feed = sent("POST", "/rest/v1/list_activity").single().json()
        assertEquals("assigned", feed.text("action"))
        assertEquals("Milk", feed.text("item_name"))
        assertEquals("Jo", feed.text("target_name"))
        assertEquals("Sam", feed.text("user_name"))

        // The hand-off has landed (the server counts only edits that have), and the batcher waits for more first.
        waitFor { !engines.get().hasUnsentItems(LIST) }
        later(ListAlerts.GIVEN_PAUSE - KotlinDuration.parse("1s"))
        assertEquals(emptyList<Sent>(), sent("POST", "/functions/v1/list-notify"))
        later(KotlinDuration.parse("2s"))
        waitFor { sent("POST", "/functions/v1/list-notify").isNotEmpty() }
        val notify = sent("POST", "/functions/v1/list-notify").single()
        assertEquals("a", notify.bearer)
        val body = notify.json()
        assertEquals(LIST.toString(), body.text("listId"))
        assertEquals("given", body.text("kind"))
        assertEquals(listOf(MILK.toString()), body["itemIds"]?.jsonArray?.map { it.jsonPrimitive.content })
    }

    @Test
    fun `claiming says claimed, nobody says unassigned, and neither tells anyone`() {
        onMain { repositories.get().assign(list, MILK, me) }
        waitFor { sent("POST", "/rest/v1/list_activity").size == 1 && sent("PATCH", "/rest/v1/list_items").size == 1 }
        val claimed = sent("POST", "/rest/v1/list_activity").single().json()
        assertEquals("claimed", claimed.text("action"))
        assertNull(claimed["target_name"])
        assertEquals(ACCOUNT, sent("PATCH", "/rest/v1/list_items").single().json().text("assignee_id"))

        onMain { repositories.get().assign(list, MILK, null) }
        waitFor { sent("POST", "/rest/v1/list_activity").size == 2 && sent("PATCH", "/rest/v1/list_items").size == 2 }
        waitFor { !engines.get().hasUnsentItems(LIST) }
        assertEquals("unassigned", sent("POST", "/rest/v1/list_activity").last().json().text("action"))
        val cleared = sent("PATCH", "/rest/v1/list_items").last().json()
        assertEquals(setOf("assignee_id", "assignee_name"), cleared.keys)
        assertFalse(cleared.text("assignee_name") != null)

        later(ListAlerts.GIVEN_PAUSE * 2)
        MainLooper.idle()
        assertEquals(emptyList<Sent>(), sent("POST", "/functions/v1/list-notify"))
    }

    /**
     * Share Out (M9b) on the same graph: the sheet's plan given out at once ([ListRepository.assignAll], iOS
     * `applyAssignments` then `itemsAssigned`) sends each item with who together and writes no feed entry; after the
     * pause one `list-notify` tells the member of the items that are now theirs, and nobody of the user's own.
     */
    @Test
    fun `sharing out sends each item with who together, writes no feed entries, and tells the member of theirs after the pause`() {
        val bread = ListItem(id = BREAD, name = "Bread", sortOrder = 1)
        val cake = ListItem(id = CAKE, name = "Cake", sortOrder = 2)
        runBlocking {
            store.saveItem(LIST, bread, ACCOUNT)
            store.saveItem(LIST, cake, ACCOUNT)
        }
        val people = listOf(me, jo)
        val plan = ShareOut.of(listOf(milk, bread, cake), people, strategy = ShareOutStrategy.EVENLY).plan
        assertEquals(listOf(me, jo, me), listOf(MILK, BREAD, CAKE).map { plan[it] })

        onMain { repositories.get().assignAll(list, plan) }
        waitFor { sent("PATCH", "/rest/v1/list_items").size + sent("POST", "/rest/v1/list_items").size == 3 }
        waitFor { !engines.get().hasUnsentItems(LIST) }

        // Milk, already on the server, is patched with just who has it; Bread and Cake, stored here and never sent,
        // go as whole rows carrying the pair.
        val patch = sent("PATCH", "/rest/v1/list_items").single()
        assertTrue(patch.path.startsWith("/rest/v1/list_items?id=eq.$MILK"))
        assertEquals(setOf("assignee_id", "assignee_name"), patch.json().keys)
        assertEquals(ACCOUNT, patch.json().text("assignee_id"))
        val rows = sent("POST", "/rest/v1/list_items").map { it.json() }.associateBy { it.text("id") }
        assertEquals(setOf(BREAD.toString(), CAKE.toString()), rows.keys)
        assertEquals(JO, rows.getValue(BREAD.toString()).text("assignee_id"))
        assertEquals("Jo", rows.getValue(BREAD.toString()).text("assignee_name"))
        assertEquals(ACCOUNT, rows.getValue(CAKE.toString()).text("assignee_id"))
        assertEquals("Xavi", rows.getValue(CAKE.toString()).text("assignee_name"))
        later(ListAlerts.GIVEN_PAUSE + KotlinDuration.parse("1s"))
        waitFor { sent("POST", "/functions/v1/list-notify").isNotEmpty() }
        val body = sent("POST", "/functions/v1/list-notify").single().json()
        assertEquals("given", body.text("kind"))
        assertEquals(listOf(BREAD.toString()), body["itemIds"]?.jsonArray?.map { it.jsonPrimitive.content })
        assertEquals(emptyList<Sent>(), sent("POST", "/rest/v1/list_activity"))
    }

    /** One request as it reached the project: its path and query, the token it carried and its body. */
    data class Sent(
        val method: String,
        val path: String,
        val bearer: String?,
        val body: String?,
    )

    /**
     * The Supabase project over HTTP, answered by path (the profile's name is Sam; the list row, an empty pull, a
     * patch that matched); replies come back on another thread, as OkHttp's do.
     */
    class Project : HttpTransport {
        val sent = CopyOnWriteArrayList<Sent>()

        override suspend fun send(
            request: Request,
            timeout: KotlinDuration,
        ): HttpResponse {
            val url = request.url
            val body = request.body?.let { Buffer().also(it::writeTo).readUtf8() }
            val path = url.encodedPath + url.encodedQuery?.let { "?$it" }.orEmpty()
            sent += Sent(request.method, path, request.header("Authorization")?.removePrefix("Bearer "), body)
            return withContext(Dispatchers.IO) {
                when {
                    request.method == "GET" && url.encodedPath == "/rest/v1/clearlist_profiles" ->
                        HttpResponse(
                            200,
                            """[{"display_name":"Sam"}]""",
                        )
                    request.method == "GET" && url.encodedPath == "/rest/v1/grocery_lists" ->
                        HttpResponse(
                            200,
                            """[{"id":"$LIST","user_id":"$JO","name":"Party","emoji":"${ClearList(name = "Party").emoji}",""" +
                                """"list_type":"general","accent_color_hex":"${ClearList(name = "Party").accentColorHex}",""" +
                                """"updated_at":"2026-10-28T12:00:00+00:00"}]""",
                        )
                    request.method == "GET" -> HttpResponse(200, "[]")
                    request.method == "PATCH" -> HttpResponse(200, """[{"id":"${url.queryParameter("id")?.removePrefix("eq.")}"}]""")
                    url.encodedPath == "/functions/v1/list-notify" -> HttpResponse(200, """{"sent":1}""")
                    else -> HttpResponse(201, "")
                }
            }
        }
    }

    private companion object {
        const val ACCOUNT = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        const val JO = "0b7e9c1a-2d3f-4a5b-8c6d-7e8f9a0b1c2d"
        val LIST: UUID = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val MILK: UUID = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val BREAD: UUID = UUID.fromString("33333333-3333-4333-8333-333333333333")
        val CAKE: UUID = UUID.fromString("44444444-4444-4444-8444-444444444444")
    }
}
