package com.mwbm.clearlist.core.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The membership RPCs' wire (client spec §2, §7; API_CONTRACT §3.31-§3.35; iOS `MembershipWireTests`, under the same names): the
 * members state decoded leniently, `left: false` as done, every refusal's words, the probe's two answers, and the requests: lowercase
 * ids, exactly the contract's parameters, no caller id.
 */
class MembershipWireTests {
    private val server = MockWebServer()
    private val scope = CoroutineScope(Job())
    private val now = Instant.parse("2026-12-17T12:00:00Z")
    private lateinit var client: MembershipClient
    private val list = UUID.fromString("0E8D2C4A-0000-4000-8000-00000000AAAA")
    private val ada = "0E8D2C4A-0000-4000-8000-00000000BBBB"
    private val sam = "0E8D2C4A-0000-4000-8000-00000000CCCC"

    @BeforeTest
    fun start() {
        server.start()
        val config = SupabaseConfig(server.url("/").toString().trimEnd('/'), "anon-key")
        val session = SupabaseSession("access-1", "refresh-1", now.epochSecond + 3600, "USER-A")
        val auth = AuthClient(config, OkHttpTransport(), InMemorySessionStore(session), scope, clock = { now })
        client = MembershipClient(SupabaseRest(config, auth, InMemoryInviteTokenStore(), clock = { now }))
    }

    @AfterTest
    fun stop() {
        scope.cancel()
        server.close()
    }

    private fun reply(
        body: String,
        code: Int = 200,
    ) = server.enqueue(
        MockResponse
            .Builder()
            .code(code)
            .body(body)
            .build(),
    )

    private fun take(): RecordedRequest = server.takeRequest(5, TimeUnit.SECONDS)!!

    private val state =
        """
        {"listId":"${list.toString().lowercase()}","ownerId":"${ada.lowercase()}","isTrip":true,"myRole":"editor",
         "canManageMembers":false,"canManageAdmins":false,"canTransfer":false,"successorId":"${sam.lowercase()}",
         "members":[
           {"userId":"${ada.lowercase()}","role":"owner","displayName":"Ada","joinedAt":"2026-01-01T00:00:00Z","isAdmin":false},
           {"userId":"${sam.lowercase()}","role":"editor","displayName":"Sam","joinedAt":"2026-01-02T00:00:00Z","isAdmin":true}]}
        """.trimIndent()

    @Test
    fun decodesMembersState() {
        val decoded = MembershipWire.state(state)
        assertEquals(list, decoded.listId)
        assertEquals(UUID.fromString(ada), decoded.ownerId)
        assertTrue(decoded.isTrip)
        assertEquals("editor", decoded.myRole)
        assertFalse(decoded.canManageMembers || decoded.canManageAdmins || decoded.canTransfer)
        assertEquals(UUID.fromString(sam), decoded.successorId)
        assertEquals(listOf("owner", "editor"), decoded.members.map { it.role })
        assertEquals(listOf(false, true), decoded.members.map { it.isAdmin })
        assertEquals("Sam", decoded.successor?.displayName)
        assertEquals(listOf("Ada", "Sam"), decoded.rows().map { it.displayName })
        // A null successor is nobody.
        assertNull(MembershipWire.state(state.replace("\"successorId\":\"${sam.lowercase()}\"", "\"successorId\":null")).successorId)
    }

    @Test
    fun membersStateIgnoresUnknownKeys() {
        val extended =
            state
                .replaceFirst(
                    "{",
                    """{"futureFlag":{"nested":[1,2]},""",
                ).replace("\"isAdmin\":true", "\"isAdmin\":true,\"mood\":\"calm\"")
        assertEquals(MembershipWire.state(state), MembershipWire.state(extended))
        // A member row this build can't read is dropped, never the state.
        val odd = state.replace("\"members\":[", "\"members\":[7,{\"userId\":\"nope\"},")
        assertEquals(2, MembershipWire.state(odd).members.size)
        assertFailsWith<SupabaseError.DecodingFailed> { MembershipWire.state("[]") }
    }

    @Test
    fun leaveReplyLeftFalseIsDone() {
        val gone = MembershipWire.leave("""{"listId":"${list.toString().lowercase()}","left":false,"newOwnerId":null}""")
        assertFalse(gone.left)
        assertNull(gone.newOwnerId)
        runBlocking {
            reply("""{"listId":"${list.toString().lowercase()}","left":false,"newOwnerId":null}""")
            // Not an error: the caller was already gone.
            assertFalse(client.leave(list).left)
            reply("""{"listId":"${list.toString().lowercase()}","left":true,"newOwnerId":"${ada.lowercase()}"}""")
            assertEquals(UUID.fromString(ada), client.leave(list).newOwnerId)
        }
    }

    @Test
    fun refusalHintsMapToMessages() {
        fun refusal(
            status: Int,
            code: String,
            hint: String?,
        ) = MembershipError.from(status, """{"code":"$code","message":"m","hint":${hint?.let { "\"$it\"" }}}""")

        assertNull(refusal(403, "42501", "account_unavailable").text()) // the existing deletion handling shows its own
        assertEquals(MembershipError.Reason.ACCOUNT_UNAVAILABLE, refusal(403, "42501", "account_unavailable").reason)
        assertNull(refusal(403, "42501", "forbidden").text()) // none: the members are read again, which revokes
        assertEquals("Only admins can manage members.", refusal(403, "42501", "not_admin").text())
        assertEquals("Only the owner can do that.", refusal(403, "42501", "owner_only").text())
        assertEquals("Something went wrong. Try again.", refusal(400, "22023", "invalid_request").text())
        assertEquals("The owner's role can't be changed.", refusal(400, "23514", "owner").text())
        assertEquals("Ada isn't on this trip any more.", refusal(400, "23514", "not_member").text("Ada", trip = true))
        assertEquals("Ada isn't on this list any more.", refusal(400, "23514", "not_member").text("Ada", trip = false))
        // Never offered, but never silent either.
        assertEquals("Something went wrong. Try again.", refusal(400, "23514", "self").text())
        assertEquals(
            "You're the only one on this trip. Stop sharing or delete it instead.",
            refusal(400, "23514", "sole_member").text(trip = true),
        )
        assertEquals(
            "You're the only one on this list. Stop sharing or delete it instead.",
            refusal(400, "23514", "sole_member").text(trip = false),
        )
        assertNull(refusal(400, "23514", "deleted").text())
        // What the person reads when nothing names the member or the noun.
        assertEquals("Something went wrong. Try again.", refusal(500, "XX000", null).message)
    }

    @Test
    fun probe404HidesNewControls_probe403ShowsThem() {
        assertEquals(false, MembershipWire.availability(404, """{"code":"PGRST202","message":"Could not find the function"}"""))
        assertEquals(
            true,
            MembershipWire.availability(403, """{"code":"42501","message":"Not a member of this list","hint":"forbidden"}"""),
        )
        assertEquals(true, MembershipWire.availability(200, "{}"))
        // Anything else says nothing: asked again later, controls hidden meanwhile.
        assertNull(MembershipWire.availability(503, ""))
        assertNull(MembershipWire.availability(401, """{"code":"PGRST301"}"""))
        runBlocking {
            reply("""{"code":"PGRST202","message":"x"}""", 404)
            assertEquals(false, client.probe())
            reply("""{"code":"42501","message":"Not a member of this list","hint":"forbidden"}""", 403)
            assertEquals(true, client.probe())
            reply("", 502)
            assertNull(client.probe())
        }
        assertEquals(MembershipWire.probeBody, Json.parseToJsonElement(take().body!!.utf8()))
        assertEquals("""{"p_list":"00000000-0000-0000-0000-000000000000"}""", MembershipWire.probeBody.toString())
    }

    @Test
    fun requestsUseLowercaseIdsAndNoCallerId() {
        runBlocking {
            repeat(4) { reply(state) }
            reply("""{"listId":"${list.toString().lowercase()}","left":true,"newOwnerId":null}""")
            client.members(list)
            client.setRole(list, ada, "viewer")
            client.remove(list, ada)
            client.transfer(list, ada)
            client.leave(list)
        }
        val low = list.toString().lowercase()
        val expected =
            listOf(
                "/rest/v1/rpc/clearlist_list_members" to """{"p_list":"$low"}""",
                "/rest/v1/rpc/clearlist_set_member_role" to """{"p_list":"$low","p_member":"${ada.lowercase()}","p_role":"viewer"}""",
                "/rest/v1/rpc/clearlist_remove_member" to """{"p_list":"$low","p_member":"${ada.lowercase()}"}""",
                "/rest/v1/rpc/clearlist_transfer_ownership" to """{"p_list":"$low","p_new_owner":"${ada.lowercase()}"}""",
                "/rest/v1/rpc/clearlist_leave_list" to """{"p_list":"$low"}""",
            )
        for ((path, body) in expected) {
            val sent = take()
            assertEquals("POST", sent.method)
            assertEquals(path, sent.url.encodedPath)
            assertEquals(Json.parseToJsonElement(body), Json.parseToJsonElement(sent.body!!.utf8()))
            val keys = (Json.parseToJsonElement(sent.body!!.utf8()) as JsonObject).keys
            assertTrue(keys.all { it.startsWith("p_") } && "p_user" !in keys && "p_caller" !in keys)
            assertTrue(
                (Json.parseToJsonElement(sent.body!!.utf8()) as JsonObject).values.all {
                    (it as JsonPrimitive).content ==
                        it.content.lowercase()
                },
            )
        }
    }

    @Test
    fun aRefusalIsThrownWithItsReason() {
        runBlocking {
            reply("""{"code":"42501","message":"Only admins can manage members","hint":"not_admin"}""", 403)
            val error = assertFailsWith<MembershipError> { client.setRole(list, ada, "viewer") }
            assertEquals(MembershipError.Reason.NOT_ADMIN, error.reason)
            // A deleting account is the existing deletion handling's, as every other call's.
            reply("""{"code":"42501","message":"Account unavailable","hint":"account_unavailable"}""", 403)
            val deleting = assertFailsWith<SupabaseError.Http> { client.members(list) }
            assertEquals(SupabaseError.ACCOUNT_UNAVAILABLE_MESSAGE, deleting.message)
        }
    }
}
