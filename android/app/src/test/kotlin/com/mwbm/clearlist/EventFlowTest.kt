package com.mwbm.clearlist

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.SharedListStore
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.PersistedAuthState
import com.mwbm.clearlist.core.network.SessionStore
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.di.AssignmentsGraphTest
import com.mwbm.clearlist.di.TestServer
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject

/**
 * A list's event end to end on the app's Hilt graph (M9f): signed in, a shared list with an event opened from its
 * link. Who's coming is read (`list_rsvps`) and the card counts them; the card opens the Event sheet, whose Your reply
 * goes to `rpc/clearlist_set_rsvp` with the account's bearer; a new place and Done go as one `grocery_lists` field
 * patch after the engine's pause. Only the project is scripted ([TestServer], [AssignmentsGraphTest]'s project with
 * the list's members, its row with the event, and the replies). In British English, as the iOS references are.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class, qualifiers = "en-rGB")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class EventFlowTest {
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

    /** Each reply the server took. */
    private val replies = CopyOnWriteArrayList<JsonObject>()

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
                    request.method == "GET" && url.encodedPath == "/rest/v1/grocery_lists" ->
                        HttpResponse(
                            200,
                            """[{"id":"$LIST","user_id":"$JO","name":"Party","emoji":"${list.emoji}","list_type":"general",""" +
                                """"accent_color_hex":"${list.accentColorHex}","updated_at":"2026-10-28T12:00:00+00:00",""" +
                                """"event_at":"2026-11-01T19:00:00+00:00","event_place":"Southbank Centre"}]""",
                        )
                    request.method == "GET" && url.encodedPath == "/rest/v1/list_rsvps" ->
                        HttpResponse(200, """[{"user_id":"${JO.uppercase()}","status":"going"}]""")
                    request.method == "POST" && url.encodedPath == "/rest/v1/rpc/clearlist_set_rsvp" -> {
                        replies += Json.parseToJsonElement(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).jsonObject
                        HttpResponse(204, "")
                    }
                    else -> reply
                }
            }
        }

    @Inject lateinit var testServer: TestServer

    @Inject lateinit var sessions: SessionStore

    @Inject lateinit var store: SharedListStore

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
            eventDate = Instant.parse("2026-11-01T19:00:00Z"),
            eventPlace = "Southbank Centre",
        )

    @Before
    fun start() {
        hilt.inject()
        testServer.script(server)
        sessions.saveState(PersistedAuthState(SupabaseSession("a", "ra", 4_102_444_800, ACCOUNT.uppercase())))
        runBlocking {
            store.saveList(list)
            store.saveItem(LIST, ListItem(id = MILK, name = "Milk"), ACCOUNT)
        }
    }

    /** Waits for [condition], letting the main thread's clock run on meanwhile (the engine's 400 ms pause). */
    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            condition()
        }

    private fun shows(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()

    private fun sent(
        method: String,
        path: String,
    ) = project.sent.filter { it.method == method && it.path.startsWith(path) }

    @Test
    fun `who's coming is read for the card, the sheet's reply is sent, and a new place goes as one field patch`() {
        scenario =
            ActivityScenario.launch(Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://list?id=$LIST"), context, MainActivity::class.java))
        waitFor { compose.onAllNodesWithTag("event-card").fetchSemanticsNodes().isNotEmpty() }
        // Jo's reply, read as the list opened.
        waitFor { shows("1 going") }
        assertEquals("/rest/v1/list_rsvps?list_id=eq.$LIST&select=user_id,status", sent("GET", "/rest/v1/list_rsvps").first().path)

        compose.onNodeWithTag("event-card").performClick()
        waitFor { shows("Who's Coming") }
        compose.onNode(hasText("Your reply") and hasClickAction()).performScrollTo().performClick()
        // The menu's popup composes a frame after the tap (ShareOutFlowTest's `menuEntry`): wait for it.
        waitFor { compose.onAllNodes(hasText("Maybe") and hasAnyAncestor(isPopup())).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Maybe") and hasAnyAncestor(isPopup())).performClick()
        waitFor { replies.isNotEmpty() }
        assertEquals(mapOf("p_list" to JsonPrimitive(LIST.toString()), "p_status" to JsonPrimitive("maybe")), replies.single())
        assertEquals("a", sent("POST", "/rest/v1/rpc/clearlist_set_rsvp").single().bearer)
        waitFor { shows("1 going · 1 maybe") }

        compose
            .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.EditableText) and hasContentDescription("Place or address"))
            .performScrollTo()
            .performTextReplacement("Southbank Centre, London")
        compose.onNodeWithText("Done").performClick()
        waitFor { sent("PATCH", "/rest/v1/grocery_lists").isNotEmpty() }
        val patch = Json.parseToJsonElement(checkNotNull(sent("PATCH", "/rest/v1/grocery_lists").single().body)).jsonObject
        assertEquals(mapOf("event_place" to JsonPrimitive("Southbank Centre, London")), patch)
        waitFor { shows("Southbank Centre, London") }
    }

    private companion object {
        const val ACCOUNT = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        const val JO = "0b7e9c1a-2d3f-4a5b-8c6d-7e8f9a0b1c2d"
        val LIST: UUID = UUID.fromString("11111111-1111-4111-8111-111111111111")
        val MILK: UUID = UUID.fromString("22222222-2222-4222-8222-222222222222")
    }
}
