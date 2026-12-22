package com.mwbm.clearlist.core.network.inbox

import com.mwbm.clearlist.core.network.HttpResponse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The choice calls against docs/API_CONTRACT.md §15: the names and bodies sent, and the replies and refusals read. */
class InboxDestinationWireTest {
    private val sent = mutableListOf<Pair<String, JsonObject>>()
    private var reply = HttpResponse(200, "{}")
    private val api =
        InboxApi { name, body ->
            sent += name to body
            reply
        }

    private val action = UUID.fromString("11111111-0000-4000-8000-0000000000a1")
    private val device = UUID.fromString("22222222-0000-4000-8000-000000000002")
    private val list = "33333333-0000-4000-8000-000000000003"

    private fun json(text: String) = InboxFakeServer.json(text)

    private val answer =
        """
        {"action":{"id":"$action","import_id":"$device","kind":"trip.add_plans","payload":{},"state":"applying","version":2,
          "apply":{"kind":"event.create","payload":{"events":[]}},
          "destination":{"calendar":true,"kind":"list","id":"$list","shared":false,"checked":true,"calendar_outcome":null,"calendar_at":null},
          "asked_again":null,"undo":null},
         "import":{"id":"$device","status":"ready","details":{"type":"event"},"booking":null},"unresolved":0}
        """

    @Test
    fun `state v2 sends the contract it reads and keeps what it adds`() =
        runBlocking<Unit> {
            reply =
                HttpResponse(
                    200,
                    """
                    {"v":2,"destinations":true,"cursor":"7","more":false,"unresolved":1,"counts":{},
                     "imports":[{"id":"$device","status":"needs_review","details":{"type":"travel","provider":"trainline","provider_claimed":true}}],
                     "actions":[{"id":"$action","import_id":"$device","kind":"trip.add_plans","payload":{},"state":"proposed","version":1,
                       "asked_again":{"calendar":false,"kind":"list","id":"$list","reason":"view_only","at":"2026-12-22T10:00:00+00:00"}}]}
                    """,
                )
            val state = assertNotNull(api.stateV2(since = null, limit = 100))
            assertEquals("inbox_state_v2", sent.single().first)
            assertEquals(
                json("""{"p_limit":100,"p_contract":2}"""),
                JsonObject(sent.single().second.filterValues { it.toString() != "null" }),
            )
            assertTrue(state.destinations)
            assertNotNull(state.imports.single().details)
            assertNotNull(state.actions.single().askedAgain)
        }

    @Test
    fun `a server without the migration answers nothing, and another failure is a failure`() =
        runBlocking<Unit> {
            reply = HttpResponse(404, """{"code":"PGRST202","message":"Could not find the function"}""")
            assertNull(api.stateV2(since = null, limit = 100))
            reply = HttpResponse(500, "{}")
            assertFailsWith<InboxApiError> { api.stateV2(since = null, limit = 100) }
        }

    @Test
    fun `a choice sends the destination and no name`() =
        runBlocking<Unit> {
            reply = HttpResponse(200, answer)
            val result = api.choose(action, version = 1, device = device, calendar = true, kind = "list", id = list)
            val (name, body) = sent.single()
            assertEquals("inbox_choose", name)
            assertEquals(json("""{"calendar":true,"kind":"list","id":"$list"}"""), body["p_destination"])
            assertEquals("1", body["p_version"].toString())
            assertTrue(body["p_payload"].let { it == null || it.toString() == "null" })
            assertNotNull(result.action.apply)
            assertNotNull(result.action.destination)
            assertNull(result.action.askedAgain?.takeIf { it.toString() != "null" })
        }

    @Test
    fun `resume, release and the acknowledgement`() =
        runBlocking<Unit> {
            reply = HttpResponse(200, answer)
            api.resume(action, device)
            api.release(action, device, "archived")
            api.ackChoice(action, device, applied = mapOf(list to "abc"), calendar = null)
            api.ackChoice(action, device, applied = null, calendar = "opened")
            assertEquals(listOf("inbox_resume", "inbox_release", "inbox_ack_choice", "inbox_ack_choice"), sent.map { it.first })
            assertEquals("\"archived\"", sent[1].second["p_reason"].toString())
            assertEquals(json("""{"$list":"abc"}"""), sent[2].second["p_applied"])
            assertEquals("\"opened\"", sent[3].second["p_calendar"].toString())
        }

    @Test
    fun `the levels are read and set`() =
        runBlocking<Unit> {
            reply =
                HttpResponse(200, """[{"type":"travel","level":"auto","can_file":true},{"type":"link","level":null,"can_file":false}]""")
            assertEquals(listOf(InboxAutonomy("travel", "auto", true), InboxAutonomy("link", null, false)), api.autonomy())
            api.setAutonomy("travel", null)
            assertEquals(listOf("inbox_autonomy", "inbox_set_autonomy"), sent.map { it.first })
            assertEquals("\"travel\"", sent[1].second["p_type"].toString())
            assertEquals("null", sent[1].second["p_level"].toString())
        }

    @Test
    fun `the refusals of a choice carry their hint and reason`() =
        runBlocking<Unit> {
            reply =
                HttpResponse(400, """{"code":"P0001","hint":"destination_unavailable","details":"{\"reason\":\"gone\"}"}""")
            val error = assertFailsWith<InboxApiError> { api.choose(action, 1, device, false, "list", list) }
            val refused = error as InboxApiError.Refused
            assertEquals(InboxApiError.Hint.DESTINATION_UNAVAILABLE, refused.hint)
            assertEquals("\"gone\"", refused.detailsObject?.get("reason").toString())
            for (
            (hint, expected) in
            listOf("unavailable" to InboxApiError.Hint.UNAVAILABLE, "not_chosen" to InboxApiError.Hint.NOT_CHOSEN)
            ) {
                reply = HttpResponse(400, """{"code":"P0001","hint":"$hint"}""")
                val failed = assertFailsWith<InboxApiError> { api.resume(action, device) }
                assertEquals(expected, (failed as InboxApiError.Refused).hint)
            }
        }
}
