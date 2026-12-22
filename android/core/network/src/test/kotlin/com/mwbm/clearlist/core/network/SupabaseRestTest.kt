package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.model.ActivityAction
import com.mwbm.clearlist.core.model.InviteRole
import java.net.URLDecoder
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
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.QueueDispatcher
import mockwebserver3.RecordedRequest

/** Every PostgREST call's exact request (API_CONTRACT §0.1, §5), over real HTTP. */
class SupabaseRestTest {
    private val server = MockWebServer()
    private val scope = CoroutineScope(Job())
    private val list: UUID = UUID.fromString("0E8D2C4A-0000-4000-8000-00000000AAAA")
    private val item: UUID = UUID.fromString("0E8D2C4A-0000-4000-8000-00000000BBBB")
    private val now = Instant.parse("2026-10-27T12:34:56.789Z")
    private val tokens = InMemoryInviteTokenStore()
    private lateinit var rest: SupabaseRest

    @BeforeTest
    fun start() {
        server.start()
        val config = SupabaseConfig(server.url("/").toString().trimEnd('/'), "anon-key")
        val session = SupabaseSession("access-1", "refresh-1", now.epochSecond + 3600, "USER-A")
        val auth = AuthClient(config, OkHttpTransport(), InMemorySessionStore(session), scope, clock = { now })
        rest = SupabaseRest(config, auth, tokens, clock = { now })
    }

    @AfterTest
    fun stop() {
        scope.cancel()
        server.close()
    }

    private fun reply(
        body: String = "",
        code: Int = 200,
    ) = server.enqueue(
        MockResponse
            .Builder()
            .code(code)
            .body(body)
            .build(),
    )

    private fun take(): RecordedRequest = server.takeRequest(5, TimeUnit.SECONDS)!!

    private fun RecordedRequest.json(): JsonElement = Json.parseToJsonElement(body!!.utf8())

    private fun json(text: String) = Json.parseToJsonElement(text)

    private fun RecordedRequest.assertCall(
        method: String,
        target: String,
        prefer: String? = null,
    ) {
        assertEquals(method, this.method)
        assertEquals(target, URLDecoder.decode(this.target, Charsets.UTF_8).takeIf { "or=" in target } ?: this.target)
        assertEquals("anon-key", headers["apikey"])
        assertEquals("Bearer access-1", headers["Authorization"])
        assertTrue(headers["Content-Type"]!!.startsWith("application/json"))
        assertNull(headers["Accept"])
        assertEquals(prefer, headers["Prefer"])
    }

    private val listPath = "0e8d2c4a-0000-4000-8000-00000000aaaa"
    private val itemPath = "0e8d2c4a-0000-4000-8000-00000000bbbb"

    @Test
    fun `upserts send arrays with merge-duplicates, and nothing when empty`() =
        runBlocking<Unit> {
            val row = buildJsonObject { put("id", itemPath) }
            reply(code = 201)
            reply(code = 201)
            rest.upsertListRows(listOf(buildJsonObject { put("id", listPath) }))
            rest.upsertListRows(emptyList())
            rest.upsertListItemRows(listOf(row, row))
            rest.upsertListItemRows(emptyList())
            take().apply {
                assertCall("POST", "/rest/v1/grocery_lists", SupabaseRest.UPSERT)
                assertEquals(json("""[{"id":"$listPath"}]"""), json())
            }
            take().apply {
                assertCall("POST", "/rest/v1/list_items", SupabaseRest.UPSERT)
                assertEquals(json("""[{"id":"$itemPath"},{"id":"$itemPath"}]"""), json())
            }
            assertEquals(2, server.requestCount)
        }

    /**
     * Design M1 §0 (iOS `upsertListItemRows`/`upsertListRows`, ServicesSupabaseManager.swift:1215-1245): PostgREST refuses
     * an array whose objects have different keys (PGRST102), so rows go one POST per key set, in order of first
     * appearance, each with the same Prefer.
     */
    @Test
    fun `bulk upserts send one POST per column group`() =
        runBlocking<Unit> {
            val plain = buildJsonObject { put("id", "a") }
            val linked =
                buildJsonObject {
                    put("id", "b")
                    put("link", "https://example.com/kettle")
                }
            val plainToo = buildJsonObject { put("id", "c") }
            repeat(3) { reply(code = 201) }
            rest.upsertListItemRows(listOf(plain, linked, plainToo))
            rest.upsertListRows(listOf(buildJsonObject { put("id", listPath) }))
            take().apply {
                assertCall("POST", "/rest/v1/list_items", SupabaseRest.UPSERT)
                assertEquals(json("""[{"id":"a"},{"id":"c"}]"""), json())
            }
            take().apply {
                assertCall("POST", "/rest/v1/list_items", SupabaseRest.UPSERT)
                assertEquals(json("""[{"id":"b","link":"https://example.com/kettle"}]"""), json())
            }
            take().assertCall("POST", "/rest/v1/grocery_lists", SupabaseRest.UPSERT)
            assertEquals(3, server.requestCount)
        }

    @Test
    fun `an item patch reports whether a live row matched`() =
        runBlocking<Unit> {
            reply("""[{"id":"$itemPath"}]""")
            reply("[]")
            val fields = buildJsonObject { put("name", "Oat milk") }
            assertTrue(rest.patchListItemRow(item, fields))
            assertFalse(rest.patchListItemRow(item, fields))
            take().apply {
                assertCall("PATCH", "/rest/v1/list_items?id=eq.$itemPath&deleted_at=is.null&select=id", "return=representation")
                assertEquals(json("""{"name":"Oat milk"}"""), json())
            }
        }

    @Test
    fun `a metadata patch that matches nothing means the list is no longer editable`() =
        runBlocking<Unit> {
            reply("""[{"id":"$listPath"}]""")
            reply("[]")
            rest.patchListMetadataRow(list, buildJsonObject { put("name", "Party") })
            take().assertCall("PATCH", "/rest/v1/grocery_lists?id=eq.$listPath&deleted_at=is.null&select=id", "return=representation")
            val error = assertFailsWith<SupabaseError.Http> { rest.patchListMetadataRow(list, buildJsonObject { put("name", "Party") }) }
            assertEquals(403, error.status)
            assertEquals("This shared list is no longer editable.", error.serverMessage)
        }

    @Test
    fun `soft deletes stamp whole-second UTC`() =
        runBlocking<Unit> {
            reply("""[{"id":"$itemPath"}]""")
            reply("[]")
            reply(code = 204)
            reply(code = 204)
            assertTrue(rest.softDeleteListItem(item))
            assertFalse(rest.softDeleteListItem(item))
            rest.softDeleteList(list)
            take().apply {
                assertCall("PATCH", "/rest/v1/list_items?id=eq.$itemPath&select=id", "return=representation")
                assertEquals(json("""{"deleted_at":"2026-10-27T12:34:56Z"}"""), json())
            }
            take()
            take().apply {
                assertCall("PATCH", "/rest/v1/grocery_lists?id=eq.$listPath", "return=minimal")
                assertEquals(json("""{"deleted_at":"2026-10-27T12:34:56Z"}"""), json())
            }
            take().assertCall("PATCH", "/rest/v1/list_items?list_id=eq.$listPath&deleted_at=is.null", "return=minimal")
        }

    @Test
    fun `an item's liveness check tells unreadable, live and deleted apart`() =
        runBlocking<Unit> {
            reply("[]")
            reply("""[{"deleted_at":null}]""")
            reply("""[{"deleted_at":"2026-10-27T12:00:00+00:00"}]""")
            assertNull(rest.fetchRemoteItemIsLive(item))
            assertEquals(true, rest.fetchRemoteItemIsLive(item))
            assertEquals(false, rest.fetchRemoteItemIsLive(item))
            take().assertCall("GET", "/rest/v1/list_items?id=eq.$itemPath&select=deleted_at")
        }

    @Test
    fun `a list read that returns nothing means access ended`() =
        runBlocking<Unit> {
            reply("[]")
            assertNull(rest.fetchRemoteList(list))
            take().assertCall("GET", "/rest/v1/grocery_lists?id=eq.$listPath&select=*")
        }

    @Test
    fun `item pulls page by keyset after the delta cursor`() =
        runBlocking<Unit> {
            fun rowJson(n: Int) =
                """{"id":"00000000-0000-4000-8000-%012d","list_id":"$listPath","name":"Item $n","quantity":1,"unit":"each",""".format(n) +
                    """"category":"other","sort_order":$n,"is_checked":false,"updated_at":"2026-10-27T12:00:00.123456+00:00"}"""
            reply((0 until 500).joinToString(",", "[", "]") { rowJson(it) })
            reply((500 until 503).joinToString(",", "[", "]") { rowJson(it) })
            val rows = rest.fetchRemoteListItems(list, since = Instant.parse("2026-10-27T11:00:00.999Z"))
            assertEquals(503, rows.size)
            val first =
                "/rest/v1/list_items?list_id=eq.$listPath&select=*&order=updated_at.asc,id.asc&limit=500" +
                    "&updated_at=gt.2026-10-27T11:00:00Z"
            take().assertCall("GET", first)
            val second = take()
            assertEquals(
                first + "&or=(updated_at.gt.\"2026-10-27T12:00:00.123456+00:00\",and(updated_at.eq.\"2026-10-27T12:00:00.123456+00:00\"," +
                    "id.gt.00000000-0000-4000-8000-000000000499))",
                URLDecoder.decode(second.target, Charsets.UTF_8),
            )
            assertFalse(second.target.substringAfter("&or=").any { it in "+\"&," })
        }

    @Test
    fun `a full pull has no cursor filter`() =
        runBlocking<Unit> {
            reply("[]")
            assertTrue(rest.fetchRemoteListItems(list, since = null).isEmpty())
            take().assertCall("GET", "/rest/v1/list_items?list_id=eq.$listPath&select=*&order=updated_at.asc,id.asc&limit=500")
        }

    @Test
    fun `the owner's membership is inserted, an existing one is fine, then the name is refreshed`() =
        runBlocking<Unit> {
            reply("""{"code":"23505","message":"duplicate key value"}""", code = 409)
            reply(code = 204)
            rest.bootstrapOwnerMembership(list, "S".repeat(250))
            take().apply {
                assertCall("POST", "/rest/v1/list_shares", "return=minimal")
                val body = json() as JsonObject
                assertEquals(setOf("list_id", "user_id", "role", "display_name"), body.keys)
                assertEquals(JsonPrimitive("user-a"), body["user_id"])
                assertEquals(JsonPrimitive("owner"), body["role"])
                assertEquals(200, (body["display_name"] as JsonPrimitive).content.length)
            }
            take().apply {
                assertCall("PATCH", "/rest/v1/list_shares?list_id=eq.$listPath&user_id=eq.user-a", "return=minimal")
                assertEquals(setOf("display_name"), (json() as JsonObject).keys)
            }
        }

    @Test
    fun `without a name the owner bootstrap is one insert, and other failures surface`() =
        runBlocking<Unit> {
            reply(code = 201)
            reply("""{"message":"new row violates row-level security policy"}""", code = 403)
            rest.bootstrapOwnerMembership(list, null)
            assertEquals(setOf("list_id", "user_id", "role"), (take().json() as JsonObject).keys)
            assertFailsWith<SupabaseError.Http> { rest.bootstrapOwnerMembership(list, "") }
            take()
            assertEquals(2, server.requestCount)
        }

    @Test
    fun `members are read, changed and removed by list and user`() =
        runBlocking<Unit> {
            reply("""[{"id":"m1","list_id":"$listPath","user_id":"user-a","role":"owner","display_name":"Sam","joined_at":"x"}]""")
            reply("""[{"id":"m2","list_id":"$listPath","user_id":"user-a","role":"editor"}]""")
            reply(code = 204)
            reply(code = 204)
            val members = rest.fetchListMembers(list)
            assertEquals(ListShareMember("m1", listPath, "user-a", "owner", "Sam", null), members.single())
            assertNull(rest.fetchMyShares().single().displayName)
            rest.updateMemberRole(list, "USER-B", "viewer")
            rest.removeMember(list, "USER-B")
            take().assertCall("GET", "/rest/v1/list_shares?list_id=eq.$listPath&order=joined_at.asc&select=*")
            take().assertCall("GET", "/rest/v1/list_shares?user_id=eq.user-a&select=*")
            take().apply {
                assertCall("PATCH", "/rest/v1/list_shares?list_id=eq.$listPath&user_id=eq.user-b")
                assertEquals(json("""{"role":"viewer"}"""), json())
            }
            take().assertCall("DELETE", "/rest/v1/list_shares?list_id=eq.$listPath&user_id=eq.user-b")
        }

    @Test
    fun `leaving logs the departure first, even if that fails`() =
        runBlocking<Unit> {
            reply(code = 500)
            reply(code = 204)
            rest.leaveSharedList(list)
            take().apply {
                assertCall("POST", "/rest/v1/list_activity", "return=minimal")
                assertEquals(JsonPrimitive("left"), (json() as JsonObject)["action"])
            }
            take().assertCall("DELETE", "/rest/v1/list_shares?list_id=eq.$listPath&user_id=eq.user-a")
        }

    @Test
    fun `stop sharing deletes invites before memberships and stops if that fails`() =
        runBlocking<Unit> {
            reply(code = 204)
            reply(code = 204)
            reply("""{"message":"boom"}""", code = 500)
            rest.unshareList(list)
            take().assertCall("DELETE", "/rest/v1/share_invites?list_id=eq.$listPath")
            take().assertCall("DELETE", "/rest/v1/list_shares?list_id=eq.$listPath")
            assertFailsWith<SupabaseError.Http> { rest.unshareList(list) }
            assertEquals(3, server.requestCount)
        }

    @Test
    fun `an invite is created with a fresh token kept on this device`() =
        runBlocking<Unit> {
            reply("""[{"id":"INV-9","list_id":"$listPath","role":"viewer","expires_at":"2026-11-03T12:34:56+00:00"}]""")
            reply("[]")
            reply(code = 204)
            val invite = rest.createShareInvite(list, InviteRole.VIEWER)
            take().apply {
                assertCall("POST", "/rest/v1/share_invites", "return=representation")
                val body = json() as JsonObject
                assertEquals(setOf("list_id", "invited_by", "role", "token", "expires_at"), body.keys)
                assertEquals(JsonPrimitive("user-a"), body["invited_by"])
                assertEquals(JsonPrimitive("viewer"), body["role"])
                assertEquals(JsonPrimitive("2026-11-03T12:34:56Z"), body["expires_at"])
                val token = (body["token"] as JsonPrimitive).content
                assertEquals(token, tokens.token("inv-9"))
                assertEquals("https://clearl1st.mwbm.io/join?token=$token", rest.joinLink(invite))
            }
            assertFailsWith<SupabaseError.DecodingFailed> { rest.createShareInvite(list, InviteRole.EDITOR) }
            take()
            rest.revokeShareInvite("INV-9")
            take()
            assertNull(tokens.token("inv-9"))
            assertNull(rest.joinLink(invite))
        }

    @Test
    fun `active invites are listed and revoked`() =
        runBlocking<Unit> {
            reply("""[{"id":"inv-1","list_id":"$listPath","role":"editor","expires_at":"2026-11-03T12:00:00+00:00","token_hash":"x"}]""")
            reply(code = 204)
            assertEquals(ShareInvite("inv-1", listPath, "editor", "2026-11-03T12:00:00+00:00"), rest.fetchShareInvites(list).single())
            rest.revokeShareInvite("INV-1")
            take().assertCall(
                "GET",
                "/rest/v1/share_invites?list_id=eq.$listPath&used_by=is.null&revoked_at=is.null&expires_at=gt.2026-10-27T12:34:56Z" +
                    "&order=created_at.desc&select=*",
            )
            take().apply {
                assertCall("PATCH", "/rest/v1/share_invites?id=eq.inv-1", "return=minimal")
                assertEquals(json("""{"revoked_at":"2026-10-27T12:34:56Z"}"""), json())
            }
        }

    @Test
    fun `the links of several lists are read with what became of each`() =
        runBlocking<Unit> {
            reply(
                """[{"id":"inv-1","list_id":"$listPath","created_at":"2026-10-20T12:00:00+00:00","expires_at":"2026-10-27T12:00:00+00:00",
                |"used_by":null,"revoked_at":null,"use_count":0,"max_uses":1}]
                """.trimMargin(),
            )
            val row = rest.fetchShareInviteStates(listOf(list, list), Instant.parse("2026-10-20T12:34:56Z")).single()
            assertEquals("inv-1", row.id)
            assertNull(row.usedBy)
            assertEquals(1, row.maxUses)
            take().assertCall(
                "GET",
                "/rest/v1/share_invites?list_id=in.($listPath,$listPath)&expires_at=gt.2026-10-20T12:34:56Z" +
                    "&select=id,list_id,created_at,expires_at,used_by,revoked_at,use_count,max_uses",
            )
        }

    @Test
    fun `activity entries carry bounded names and only the fields given`() =
        runBlocking<Unit> {
            reply(code = 201)
            reply(code = 201)
            reply(
                """[{"id":"a1","user_id":"user-b","user_name":"Jo","action":"assigned","item_name":"Milk","created_at":"t","target_name":"Sam"}]""",
            )
            rest.logActivity(list, ActivityAction.ASSIGNED, "Xavier", "M".repeat(1_200), "🥛", "Sam")
            rest.logActivity(list, ActivityAction.CHECKED, null)
            val feed = rest.fetchActivity(list)
            take().apply {
                assertCall("POST", "/rest/v1/list_activity", "return=minimal")
                val body = json() as JsonObject
                assertEquals(JsonPrimitive("assigned"), body["action"])
                assertEquals(JsonPrimitive("Xavier"), body["user_name"])
                assertEquals(JsonPrimitive(listPath), body["list_id"])
                assertEquals(JsonPrimitive("user-a"), body["user_id"])
                assertEquals(1_000, (body["item_name"] as JsonPrimitive).content.length)
                assertEquals(JsonPrimitive("Sam"), body["target_name"])
            }
            assertEquals(json("""{"list_id":"$listPath","user_id":"user-a","user_name":"Someone","action":"checked"}"""), take().json())
            take().assertCall("GET", "/rest/v1/list_activity?list_id=eq.$listPath&order=created_at.desc&limit=50&select=*")
            assertEquals("Sam", feed.single().targetName)
        }

    @Test
    fun `RSVPs are keyed by lowercase user and the first reply wins`() =
        runBlocking<Unit> {
            reply(
                """[{"user_id":"USER-B","status":"going"},{"user_id":"user-b","status":"maybe"},{"user_id":"user-c","status":"not_going"}]""",
            )
            assertEquals(mapOf("user-b" to "going", "user-c" to "not_going"), rest.fetchRsvps(list))
            take().assertCall("GET", "/rest/v1/list_rsvps?list_id=eq.$listPath&select=user_id,status")
        }

    @Test
    fun `display names are read, a blank one is none, and the server's refusal is explained`() =
        runBlocking<Unit> {
            reply("""[{"display_name":"  "}]""")
            reply("""[{"display_name":"Sam"}]""")
            reply("")
            reply("""{"code":"P0001","message":"INVALID_NAME"}""", code = 400)
            assertNull(rest.fetchMyDisplayName())
            assertEquals("Sam", rest.fetchMyDisplayName())
            assertEquals("Jo", rest.setDisplayName("  Jo "))
            val error = assertFailsWith<SupabaseError.InvalidInput> { rest.setDisplayName("Jo") }
            assertEquals(DisplayNames.RULE, error.message)
            take().assertCall("GET", "/rest/v1/clearlist_profiles?id=eq.user-a&select=display_name")
            take()
            take().apply {
                assertCall("POST", "/rest/v1/rpc/set_display_name")
                assertEquals(json("""{"p_name":"Jo"}"""), json())
            }
        }

    @Test
    fun `an invalid name never reaches the server`() =
        runBlocking<Unit> {
            assertFailsWith<SupabaseError.InvalidInput> { rest.setDisplayName("x".repeat(61)) }
            assertEquals(0, server.requestCount)
        }

    @Test
    fun `NaN and infinity are refused before anything is sent`() =
        runBlocking<Unit> {
            listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY).forEach { bad ->
                assertFailsWith<SupabaseError.EncodingFailed> {
                    rest.upsertListItemRows(listOf(buildJsonObject { put("price", bad) }))
                }
            }
            assertEquals(0, server.requestCount)
        }

    @Test
    fun `errors carry the server's message`() =
        runBlocking<Unit> {
            reply("""{"code":"42501","message":"Account unavailable"}""", code = 403)
            val error = assertFailsWith<SupabaseError.Http> { rest.fetchListMembers(list) }
            assertEquals(SupabaseError.ACCOUNT_UNAVAILABLE_MESSAGE, error.message)
        }

    @Test
    fun `recipe imports are counted best effort`() =
        runBlocking<Unit> {
            reply(code = 500)
            rest.recordRecipeImport("recipe-1", list)
            take().apply {
                assertCall("POST", "/rest/v1/recipe_imports", "return=minimal")
                assertEquals(json("""{"recipe_id":"recipe-1","user_id":"user-a","list_id":"$listPath"}"""), json())
            }
        }

    @Test
    fun `signed out, member calls fail before any request`() =
        runBlocking<Unit> {
            val config = SupabaseConfig(server.url("/").toString().trimEnd('/'), "anon-key")
            val auth = AuthClient(config, OkHttpTransport(), InMemorySessionStore(), scope)
            val guest = SupabaseRest(config, auth, InMemoryInviteTokenStore())
            assertFailsWith<SupabaseError.NotAuthenticated> { guest.fetchMyShares() }
            assertFailsWith<SupabaseError.NotAuthenticated> { guest.fetchListMembers(list) }
            guest.logActivity(list, ActivityAction.ADDED, "Sam")
            assertEquals(0, server.requestCount)
        }

    /**
     * iOS SharedBillsExtrasTests.itemAddersAreAskedFiftyAtATime (ServicesSupabaseManager.swift `itemAdders`): who added each item
     * of a shared list, `list_items.user_id` by item id: 50 ids a request, one after another, 10 s each, each id once and in
     * lowercase; any failure fails the whole ask.
     */
    @Test
    fun `item adders are asked fifty at a time`() =
        runBlocking<Unit> {
            val timeouts = mutableListOf<Duration>()
            val config = SupabaseConfig(server.url("/").toString().trimEnd('/'), "anon-key")
            val okhttp = OkHttpTransport()
            val recording =
                HttpTransport { request, timeout ->
                    timeouts += timeout
                    okhttp.send(request, timeout)
                }
            val session = SupabaseSession("access-1", "refresh-1", now.epochSecond + 3600, "USER-A")
            val auth = AuthClient(config, recording, InMemorySessionStore(session), scope, clock = { now })
            val adders = SupabaseRest(config, auth, tokens, clock = { now })
            val me = "00000000-0000-4000-8000-0000000000a1"
            val sam = "00000000-0000-4000-8000-00000000005a"
            val items = (0 until 120).map { UUID.randomUUID() }
            // The server has rows for all but the last five (still waiting to upload); adders are any case.
            val held =
                items.dropLast(5).withIndex().associate { (index, id) -> id.toString() to if (index % 2 == 0) me.uppercase() else sam }

            fun ids(target: String): List<String> =
                target
                    .substringAfter("&id=in.(")
                    .substringBefore(")")
                    .split(',')
                    .filter { it.isNotEmpty() }
            // Each request is answered from what it asked, in the order they arrive.
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val rows = ids(request.target).mapNotNull { id -> held[id]?.let { """{"id":"$id","user_id":"$it"}""" } }
                        return MockResponse
                            .Builder()
                            .code(200)
                            .body(rows.joinToString(prefix = "[", postfix = "]", separator = ","))
                            .build()
                    }
                }
            val result = adders.itemAdders(list, items + items[0])
            val requests = List(server.requestCount) { take() }
            assertEquals(3, requests.size, "50, 50, then 20 ids, one after another")
            assertEquals(listOf(50, 50, 20), requests.map { ids(it.target).size })
            assertEquals(items.map { it.toString() }, requests.flatMap { ids(it.target) }, "Each id once, in order")
            assertTrue(requests.all { it.method == "GET" })
            assertTrue(requests.all { it.target.startsWith("/rest/v1/list_items?select=id,user_id&list_id=eq.$listPath&id=in.(") })
            assertEquals(List(3) { 10.seconds }, timeouts, "10 s each")
            assertEquals(115, result.size)
            assertEquals(me, result[items[0]])
            assertEquals(sam, result[items[1]])
            assertNull(result[items[119]], "No row on the server: not yet uploaded")

            // Any failure fails the whole ask (the split then reads no adders); nothing to ask, nothing asked.
            server.dispatcher = QueueDispatcher()
            reply("[]")
            reply("""{"message":"unavailable"}""", code = 503)
            assertFailsWith<SupabaseError.Http> { adders.itemAdders(list, items) }
            assertTrue(adders.itemAdders(list, emptyList()).isEmpty())
            assertEquals(5, server.requestCount)
        }
}
