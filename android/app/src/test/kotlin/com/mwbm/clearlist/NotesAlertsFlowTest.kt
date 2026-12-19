package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.SharedListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.PersistedAuthState
import com.mwbm.clearlist.core.network.SessionStore
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.di.AssignmentsGraphTest
import com.mwbm.clearlist.di.TestServer
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Provider
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Duration as KotlinDuration

/**
 * Notes alerts end to end on the app's Hilt graph (M9d): signed in, a shared list opened from its link, a row tapped
 * for Item Details and a note written in its Notes field. A note on a member's item goes as a `notes` patch, and once
 * the 20 s pause is over (on Robolectric's clock) `list-notify` is asked to tell them (`noted`, with the item;
 * SYNC_SPEC §8.3). A note on nobody's item tells nobody and shows on its row as "💬 …". Only the project is scripted
 * ([TestServer], the same project as [AssignmentsGraphTest]'s).
 *
 * The pause is timed from the moment the note joins the alert batch (as the engine sends it), and the waits for the
 * sheet and the patch never run the clock past the moment checked: each poll moved it on 50 ms, so a slow save or
 * round trip under load used to take it past the pause before the check (the failure M12g saw once in a loaded
 * `check`), or start the pause later than the test counted from.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class NotesAlertsFlowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    /** Closes the Activity once the Compose test has ended. */
    @get:Rule(order = 1)
    val activity =
        object : ExternalResource() {
            override fun after() {
                scenario?.close()
            }
        }

    @get:Rule(order = 2)
    val compose = createEmptyComposeRule()

    private val project = AssignmentsGraphTest.Project()

    /** The server's item rows by id, as patches leave them. */
    private val rows =
        ConcurrentHashMap(
            mapOf(
                MILK to row(MILK, "Milk", 0, mapOf("assignee_id" to JsonPrimitive(JO), "assignee_name" to JsonPrimitive("Jo"))),
                BREAD to row(BREAD, "Bread", 1),
            ),
        )

    /**
     * The project, with the list's members (Jo owns it, the user edits it), so the open list stays theirs to edit, and
     * its two items, Milk (Jo is getting it) and Bread (nobody's), in every pull, with the notes sent since.
     */
    private val server =
        HttpTransport { request, timeout ->
            val url = request.url
            val reply = project.send(request, timeout)
            withContext(Dispatchers.IO) {
                when {
                    request.method == "GET" && url.encodedPath == "/rest/v1/list_shares" ->
                        HttpResponse(
                            200,
                            """[{"id":"s1","list_id":"$LIST","user_id":"$JO","role":"owner","display_name":"Jo"},""" +
                                """{"id":"s2","list_id":"$LIST","user_id":"$ACCOUNT","role":"editor","display_name":"Sam"}]""",
                        )
                    request.method == "GET" && url.encodedPath == "/rest/v1/list_items" ->
                        HttpResponse(200, "${rows.values}")
                    request.method == "PATCH" && url.encodedPath == "/rest/v1/list_items" -> {
                        val id = UUID.fromString(url.queryParameter("id")?.removePrefix("eq."))
                        val patch = Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
                        rows.computeIfPresent(id) { _, row ->
                            JsonObject(
                                row + patch + ("updated_at" to JsonPrimitive("2026-10-28T13:00:00+00:00")),
                            )
                        }
                        reply
                    }
                    else -> reply
                }
            }
        }

    private fun row(
        id: UUID,
        name: String,
        sortOrder: Int,
        extra: Map<String, JsonPrimitive> = emptyMap(),
    ) = JsonObject(
        mapOf(
            "id" to JsonPrimitive(id.toString()),
            "list_id" to JsonPrimitive(LIST.toString()),
            "name" to JsonPrimitive(name),
            "quantity" to JsonPrimitive(1),
            "unit" to JsonPrimitive("each"),
            "category" to JsonPrimitive("other"),
            "sort_order" to JsonPrimitive(sortOrder),
            "is_checked" to JsonPrimitive(false),
            "updated_at" to JsonPrimitive("2026-10-28T12:00:0$sortOrder+00:00"),
        ) + extra,
    )

    @Inject lateinit var testServer: TestServer

    @Inject lateinit var sessions: SessionStore

    @Inject lateinit var store: SharedListStore

    @Inject lateinit var engines: Provider<SharedListSyncEngine>

    @Inject lateinit var alerts: Provider<ListAlerts>

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var scenario: ActivityScenario<MainActivity>? = null

    private val list =
        ClearList(
            id = LIST,
            name = "Party",
            isSharedRemotely = true,
            sharedAccountScope = ACCOUNT,
            shareRole = ShareRole.EDITOR,
            shareOwnerId = JO,
        )

    @Before
    fun start() {
        hilt.inject()
        testServer.script(server)
        sessions.saveState(PersistedAuthState(SupabaseSession("a", "ra", 4_102_444_800, ACCOUNT.uppercase())))
        runBlocking {
            store.saveList(list)
            store.saveItem(LIST, ListItem(id = MILK, name = "Milk", assignedTo = "Jo", assignedToUserId = JO), ACCOUNT)
            store.saveItem(LIST, ListItem(id = BREAD, name = "Bread", sortOrder = 1), ACCOUNT)
        }
    }

    /**
     * Waits for [condition], letting the main thread's clock run on meanwhile (the engine's 400 ms pause), but never
     * past [notAfter] (Robolectric's uptime): from there it only runs what's due, so however long the wait takes in
     * real time, the clock is where the test left it.
     */
    private fun waitFor(
        notAfter: Long = Long.MAX_VALUE,
        condition: () -> Boolean,
    ) = compose.waitUntil(10_000) {
        val step = minOf(50, notAfter - SystemClock.uptimeMillis())
        if (step > 0) MainLooper.idleFor(Duration.ofMillis(step)) else MainLooper.idle()
        condition()
    }

    /** Robolectric's clock moves on by [time]: the alert batcher's pause runs out. */
    private fun later(time: KotlinDuration) {
        MainLooper.idleFor(Duration.ofMillis(time.inWholeMilliseconds))
    }

    private fun sent(
        method: String,
        path: String,
    ) = project.sent.filter { it.method == method && it.path.startsWith(path) && !it.isProgress() }

    /** The counts report for other members' shopping notices (W28), which these tests aren't about. */
    private fun AssignmentsGraphTest.Sent.isProgress() =
        path.startsWith("/functions/v1/list-notify") && body.orEmpty().contains("\"kind\":\"progress\"")

    private fun AssignmentsGraphTest.Sent.json(): JsonObject = Json.parseToJsonElement(checkNotNull(body)).jsonObject

    private fun shows(text: String) = compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /**
     * Opens Item Details from [item]'s row, writes [note] in Notes, and closes it with Done. With [noted], the item the
     * note tells its member about, the clock is kept within [quiet] of the moment the note joined the alert batch;
     * returns that moment plus [quiet] (Robolectric's uptime).
     */
    private fun writeNote(
        item: String,
        note: String,
        noted: UUID? = null,
        quiet: KotlinDuration = KotlinDuration.INFINITE,
    ): Long {
        // Robolectric's window is short: the list scrolls to the row first.
        compose
            .onNode(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
            .performScrollToNode(hasText(item))
        compose.onNodeWithText(item).performClick()
        waitFor { runCatching { compose.onNodeWithTag("item-emoji").assertIsDisplayed() }.isSuccess }
        // The sheet's fields in order, after the list's add bar: the name, the price, the notes.
        val notes = compose.onAllNodes(hasSetTextAction() and !hasTestTag("add-item"))[2].performScrollTo()
        notes.performTextInput(note)
        // The note joins the alert batch as the engine sends it, after its 400 ms pause: the clock creeps on 10 ms at a
        // time until it has, so the pause's start is known to within 10 ms however long the save takes.
        var notedAt = Long.MAX_VALUE
        if (noted != null) {
            compose.waitUntil(10_000) {
                MainLooper.idleFor(Duration.ofMillis(10))
                val waiting = alerts.get().waiting
                val batched = noted in waiting.noted[LIST].orEmpty()
                if (batched) notedAt = SystemClock.uptimeMillis()
                batched
            }
        }
        val notAfter = if (quiet.isInfinite() || noted == null) Long.MAX_VALUE else notedAt + quiet.inWholeMilliseconds
        compose.onNodeWithText("Done").performClick()
        waitFor(notAfter) { compose.onAllNodesWithText("Item Details").fetchSemanticsNodes().isEmpty() }
        return notAfter
    }

    @Test
    fun `a note on a member's item in Item Details tells them after the pause, and a note on nobody's shows on its row`() {
        scenario =
            ActivityScenario.launch(Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://list?id=$LIST"), context, MainActivity::class.java))
        waitFor { compose.onAllNodesWithTag("item-toggle-Milk").fetchSemanticsNodes().isNotEmpty() }
        // The list's pull has brought both items' server rows (the baselines for what's sent next).
        waitFor { sent("GET", "/rest/v1/list_items").isNotEmpty() && !engines.get().hasUnsentItems(LIST) }
        later(1.seconds)
        project.sent.clear()

        // Nobody is told for all but the last 2 s of the pause after the note joined the batch.
        val quietUntil = writeNote("Milk", "the oat one", noted = MILK, quiet = ListAlerts.GIVEN_PAUSE - 2.seconds)
        waitFor(notAfter = quietUntil) {
            sent("PATCH", "/rest/v1/list_items?id=eq.$MILK").isNotEmpty() && !engines.get().hasUnsentItems(LIST)
        }
        val patch = sent("PATCH", "/rest/v1/list_items?id=eq.$MILK").single().json()
        assertEquals(setOf("notes"), patch.keys)
        assertEquals("the oat one", patch["notes"]?.jsonPrimitive?.content)

        MainLooper.idleFor(Duration.ofMillis(quietUntil - SystemClock.uptimeMillis()))
        assertEquals(quietUntil, SystemClock.uptimeMillis())
        assertEquals(emptyList<AssignmentsGraphTest.Sent>(), sent("POST", "/functions/v1/list-notify"))
        later(4.seconds)
        waitFor { sent("POST", "/functions/v1/list-notify").isNotEmpty() }
        val notify = sent("POST", "/functions/v1/list-notify").single()
        assertEquals("a", notify.bearer)
        val body = notify.json()
        assertEquals(LIST.toString(), body["listId"]?.jsonPrimitive?.content)
        assertEquals("noted", body["kind"]?.jsonPrimitive?.content)
        assertEquals(listOf(MILK.toString()), body["itemIds"]?.jsonArray?.map { it.jsonPrimitive.content })

        // Nobody's Bread: its note is sent and shows under its name, and nobody is told.
        writeNote("Bread", "wholemeal")
        waitFor { sent("PATCH", "/rest/v1/list_items?id=eq.$BREAD").isNotEmpty() }
        waitFor { shows("💬 wholemeal") }
        later(ListAlerts.GIVEN_PAUSE * 2)
        MainLooper.idle()
        assertEquals(1, sent("POST", "/functions/v1/list-notify").size)
    }

    private companion object {
        const val ACCOUNT = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        const val JO = "0b7e9c1a-2d3f-4a5b-8c6d-7e8f9a0b1c2d"
        val LIST: UUID = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val MILK: UUID = UUID.fromString("22222222-2222-4222-8222-222222222222")
        val BREAD: UUID = UUID.fromString("33333333-3333-4333-8333-333333333333")
    }
}
