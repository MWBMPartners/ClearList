package com.mwbm.clearlist.core.network.inbox

import com.mwbm.clearlist.core.network.HttpResponse
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Ports of iOS InboxAPIWireTests (InboxStoreTests.swift) under the same names, and the rest of the client's rules (CONTRACT section 11):
 * the argument names, what each status and hint means, and an answer that can't be read.
 */
class InboxApiWireTest {
    private val server = InboxFakeServer()
    private val api = InboxApi(server)

    private fun payload() = InboxFakeServer.json("""{"x":1}""")

    @Test
    fun `refusals carry their hint and details`() =
        runBlocking {
            val id = server.addAction("list.add_link", payload(), "proposed")
            val stale = assertFailsWith<InboxApiError.Refused> { api.decide(id, InboxApi.Decision.CONFIRM, version = 9) }
            assertEquals(InboxApiError.Hint.STALE_VERSION, stale.hint)
            assertEquals(
                1,
                stale.detailsObject
                    ?.get("version")
                    ?.jsonPrimitive
                    ?.int,
            )
            assertEquals(
                "proposed",
                stale.detailsObject
                    ?.get("state")
                    ?.jsonPrimitive
                    ?.content,
            )

            server.failures["inbox_state"] = 401 to """{"message":"JWT expired"}"""
            assertEquals(InboxApiError.Unauthorized, assertFailsWith<InboxApiError> { api.state(null) })
            server.failures["inbox_state"] = 403 to """{"code":"42501","message":"permission denied"}"""
            assertEquals(InboxApiError.Unauthorized, assertFailsWith<InboxApiError> { api.state(null) })
            server.failures["inbox_claim_apply"] = 400 to """{"code":"P0001","hint":"claimed","details":"{\"claim_device\":\"x\"}"}"""
            assertEquals(
                InboxApiError.Refused(InboxApiError.Hint.CLAIMED, """{"claim_device":"x"}"""),
                assertFailsWith<InboxApiError> { api.claim(id, UUID.randomUUID()) },
            )
        }

    @Test
    fun `requests use the contracts argument names`() =
        runBlocking {
            val id = server.addAction("list.add_link", payload(), "proposed")
            api.state("c|1", limit = 500)
            api.decide(id, InboxApi.Decision.CORRECT, InboxFakeServer.json("""{"a":1}"""), version = 1)
            val state = server.bodies("inbox_state").first()
            assertEquals("c|1", state["p_since"]?.jsonPrimitive?.content)
            assertEquals(200, state["p_limit"]?.jsonPrimitive?.int)
            val decide = server.bodies("inbox_decide").first()
            assertEquals(setOf("p_action", "p_decision", "p_version", "p_payload"), decide.keys)
            assertEquals("correct", decide["p_decision"]?.jsonPrimitive?.content)
            val importId = server.addImport("failed")
            assertEquals("dismissed", api.dismissImport(importId).import.status)
            val dismiss = server.bodies("inbox_dismiss_import").first()
            assertEquals(setOf("p_import"), dismiss.keys)
            assertEquals(importId.toString(), dismiss["p_import"]?.jsonPrimitive?.content)
        }

    @Test
    fun `claim ack and undo send the contracts arguments and read the answers`() =
        runBlocking {
            val id = server.addAction("list.add_link", payload(), "approved")
            val device = UUID.randomUUID()
            val claimed = api.claim(id, device)
            assertEquals("applying", claimed.action.state)
            assertEquals(device.toString(), claimed.action.claimDevice)
            val acked = api.ack(id, device, mapOf("rec-1" to "fp:1"))
            assertEquals("applied", acked.action.state)
            assertEquals(mapOf<String, String?>("rec-1" to "fp:1"), acked.action.appliedIds)
            assertEquals("filed", acked.import?.status)
            val undone = api.undo(id, acked.action.version)
            assertEquals("undone", undone.action.state)
            assertNotNull(undone.action.undoId)
            assertEquals(setOf("p_action", "p_device"), server.bodies("inbox_claim_apply").first().keys)
            assertEquals(setOf("p_action", "p_device", "p_applied"), server.bodies("inbox_ack_applied").first().keys)
            assertEquals(setOf("p_action", "p_version"), server.bodies("inbox_undo").first().keys)
        }

    @Test
    fun `an ack of records already there sends an empty map and a replay may leave it out`() =
        runBlocking {
            val id = server.addAction("list.add_link", payload(), "approved")
            val device = UUID.randomUUID()
            api.claim(id, device)
            api.ack(id, device, emptyMap())
            assertEquals(JsonObject(emptyMap()), server.bodies("inbox_ack_applied").first()["p_applied"])
            api.ack(id, device, null)
            assertTrue("p_applied" !in server.bodies("inbox_ack_applied")[1])
        }

    @Test
    fun `the state poll reads imports actions and the unresolved count`() =
        runBlocking {
            server.addAction("list.add_link", payload(), "proposed")
            val reply = api.state(null)
            assertEquals(1, reply.imports.size)
            assertEquals(1, reply.actions.size)
            assertEquals(1, reply.unresolved)
            assertEquals("needs_review", reply.imports.single().status)
            assertEquals(JsonPrimitive(1), (reply.actions.single().payload as JsonObject)["x"])
        }

    @Test
    fun `statuses and hints map to the contracts errors`() {
        assertEquals(InboxApiError.Server(503), InboxApiError.from(503, "{}"))
        assertEquals(InboxApiError.Refused(InboxApiError.Hint.UNKNOWN), InboxApiError.from(400, "not json"))
        assertEquals(InboxApiError.Refused(InboxApiError.Hint.UNKNOWN), InboxApiError.from(400, """{"hint":"something_new"}"""))
        assertEquals(InboxApiError.Refused(InboxApiError.Hint.RATE_LIMITED), InboxApiError.from(400, """{"hint":"rate_limited"}"""))
        assertEquals(
            InboxApiError.Refused(InboxApiError.Hint.ACCOUNT_UNAVAILABLE),
            InboxApiError.from(403, """{"hint":"account_unavailable"}"""),
        )
        assertEquals(InboxApiError.Unauthorized, InboxApiError.from(401, """{"hint":"not_found"}"""))
    }

    @Test
    fun `a lost connection is offline and an answer that cannot be read is malformed`() =
        runBlocking {
            val broken = InboxApi { _, _ -> throw IOException("down") }
            assertEquals(InboxApiError.Offline, assertFailsWith<InboxApiError> { broken.state(null) })
            val garbled = InboxApi { _, _ -> HttpResponse(200, "[]") }
            assertEquals(InboxApiError.Malformed, assertFailsWith<InboxApiError> { garbled.state(null) })
        }

    @Test
    fun `a registration names the platform and never prints its secret`() =
        runBlocking {
            val registration = api.registerCaptureKey(UUID.randomUUID(), null)
            assertTrue(!registration.toString().contains(registration.token))
            val sent = server.bodies("inbox_register_capture_key").single()
            assertEquals("android", sent["p_platform"]?.jsonPrimitive?.content)
            assertTrue("p_label" !in sent)
        }
}
