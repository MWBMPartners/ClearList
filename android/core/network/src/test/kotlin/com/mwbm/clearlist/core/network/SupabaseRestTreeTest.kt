package com.mwbm.clearlist.core.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import java.net.URLDecoder
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The tree's PostgREST calls (holiday plan M5, docs/plans/designs/M5-trips.md §4.9; iOS `fetchTree`, `fetchListRows`,
 * `upsertTreeListRows`, `softDeleteListOnly`, `patchListMetadataRow`'s structure `select`, the 23514 refusal;
 * ServicesSupabaseManager.swift:599-616, :854-890, :1383-1438), over real HTTP.
 */
class SupabaseRestTreeTest {
    private val server = MockWebServer()
    private val scope = CoroutineScope(Job())
    private val now = Instant.parse("2026-11-12T09:30:00.250Z")
    private val root = UUID.fromString("C0000000-0000-0000-0000-000000000000")
    private val stop = UUID.fromString("A0000000-0000-0000-0000-000000000000")
    private lateinit var rest: SupabaseRest

    @BeforeTest
    fun start() {
        server.start()
        val config = SupabaseConfig(server.url("/").toString().trimEnd('/'), "anon-key")
        val session = SupabaseSession("access-1", "refresh-1", now.epochSecond + 3600, "USER-A")
        val auth = AuthClient(config, OkHttpTransport(), InMemorySessionStore(session), scope, clock = { now })
        rest = SupabaseRest(config, auth, InMemoryInviteTokenStore(), clock = { now })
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

    private val RecordedRequest.decodedTarget: String get() = URLDecoder.decode(target, Charsets.UTF_8)

    private fun row(
        id: UUID,
        deleted: Boolean = false,
    ) = """{"id":"$id","user_id":"user-a","name":"Rome","emoji":"🧭","list_type":"general","accent_color_hex":"#2DD4BF",""" +
        """"updated_at":"2026-11-12T10:00:00+00:00","layout":"itinerary","parent_list_id":"$root","root_list_id":"$root",""" +
        """"deleted_at":${if (deleted) "\"2026-11-12T09:00:00+00:00\"" else "null"}}"""

    @Test
    fun `a tree pull asks for live rows and the known tombstones, one page`() =
        runBlocking<Unit> {
            reply("[${row(stop)}]")
            val fetched = rest.fetchTree(root, listOf(root, stop))
            assertEquals(
                "/rest/v1/grocery_lists?root_list_id=eq.c0000000-0000-0000-0000-000000000000" +
                    "&or=(deleted_at.is.null,id.in.(a0000000-0000-0000-0000-000000000000))&select=*&order=id.asc&limit=100",
                take().decodedTarget,
            )
            assertEquals(listOf(stop.toString()), fetched.rows.map { it.id })
            assertTrue(fetched.complete)
            assertEquals("itinerary", fetched.rows.single().layout)
            assertEquals(root.toString(), fetched.rows.single().rootListId)

            reply("[]")
            assertTrue(rest.fetchListRows(emptyList()).isEmpty()) // nothing is asked for no ids
            rest.fetchListRows(listOf(stop, root, stop))
            assertEquals(
                "/rest/v1/grocery_lists?id=in.(a0000000-0000-0000-0000-000000000000,c0000000-0000-0000-0000-000000000000)&select=*",
                take().decodedTarget,
            )
        }

    @Test
    fun `tree uploads go parents first and read back the stored rows`() =
        runBlocking<Unit> {
            val child = UUID.fromString("B0000000-0000-0000-0000-000000000000")
            reply("[${row(stop)}]", 201)
            reply("[${row(child, deleted = true)}]", 201)
            val stored =
                rest.upsertTreeListRows(
                    listOf(
                        buildJsonObject {
                            put("id", child.toString())
                            put("parent_list_id", stop.toString())
                        },
                        buildJsonObject {
                            put("id", stop.toString())
                            put("parent_list_id", root.toString())
                        },
                    ),
                )
            val first = take()
            assertEquals("POST", first.method)
            assertEquals("/rest/v1/grocery_lists?select=*", first.target)
            assertEquals("resolution=merge-duplicates,return=representation", first.headers["Prefer"])
            assertEquals(
                JsonPrimitive(stop.toString()),
                (Json.parseToJsonElement(first.body!!.utf8()) as JsonArray).single().let {
                    (it as JsonObject)["id"]
                },
            )
            val second = take()
            assertEquals(
                JsonPrimitive(child.toString()),
                (Json.parseToJsonElement(second.body!!.utf8()) as JsonArray).single().let {
                    (it as JsonObject)["id"]
                },
            )
            assertEquals(listOf(null, "2026-11-12T09:00:00+00:00"), stored.map { it.deletedAt })
        }

    @Test
    fun `a stop delete sends its queued instant and nothing else`() =
        runBlocking<Unit> {
            reply(code = 204)
            rest.softDeleteListOnly(stop.toString().uppercase(), "2026-11-12T09:30:00Z")
            take().apply {
                assertEquals("PATCH", method)
                assertEquals("/rest/v1/grocery_lists?id=eq.a0000000-0000-0000-0000-000000000000", target)
                assertEquals("return=minimal", headers["Prefer"])
                assertEquals(Json.parseToJsonElement("""{"deleted_at":"2026-11-12T09:30:00Z"}"""), Json.parseToJsonElement(body!!.utf8()))
            }
        }

    @Test
    fun `a structure patch asks for the stored shape, and a 23514 tree refusal is TreeRefused`() =
        runBlocking<Unit> {
            reply("""[{"id":"$stop","layout":"itinerary","parent_list_id":"$root","root_list_id":"$root","sort_order_in_parent":2}]""")
            val shape = rest.patchListMetadataRow(stop, buildJsonObject { put("sort_order_in_parent", 2) })
            assertEquals(
                "/rest/v1/grocery_lists?id=eq.a0000000-0000-0000-0000-000000000000&deleted_at=is.null" +
                    "&select=id,layout,parent_list_id,root_list_id,sort_order_in_parent,group_id",
                take().target,
            )
            assertEquals(root.toString(), shape?.rootListId)
            assertEquals(2, shape?.sortOrderInParent)

            // Without structure columns, only the id comes back.
            reply("""[{"id":"$stop"}]""")
            assertNull(rest.patchListMetadataRow(stop, buildJsonObject { put("name", "Roma") }))
            assertTrue(take().target.endsWith("&select=id"))

            reply("""{"code":"23514","message":"clearlist_tree: a stop can't have children moved","hint":"has_children"}""", 400)
            val refused =
                assertFailsWith<SupabaseError.TreeRefused> {
                    rest.patchListMetadataRow(stop, JsonObject(mapOf("parent_list_id" to JsonNull)))
                }
            assertEquals("has_children", refused.hint)
            assertTrue(refused.isTreeRefusal)
            assertTrue(!refused.isHasBillsRefusal)
            take()
            // A stop with bills stays in its trip (20261107160100, seams review S3): the one refusal people are told about.
            reply("""{"code":"23514","message":"clearlist_tree: a list with bills can't change trips","hint":"has_bills"}""", 400)
            val withBills =
                assertFailsWith<SupabaseError.TreeRefused> {
                    rest.patchListMetadataRow(stop, JsonObject(mapOf("parent_list_id" to JsonNull, "root_list_id" to JsonNull)))
                }
            assertTrue(withBills.isTreeRefusal && withBills.isHasBillsRefusal)
            take()
            // A 400 whose message only looks like one isn't one.
            reply("""{"code":"P0001","message":"clearlist_tree: no"}""", 400)
            val other = assertFailsWith<SupabaseError.Http> { rest.patchListMetadataRow(stop, buildJsonObject { put("name", "x") }) }
            assertTrue(!other.isTreeRefusal)
            assertEquals("HTTP 400: clearlist_tree: no", other.serverMessage)
        }

    /**
     * Seams review S3 (iOS `aStopWithBillsRefusalKeepsItsHint`): the guard's refusal of a stop that holds bills (migration
     * 20261107160100) is still a tree refusal, so a structure edit snaps back, and its hint tells it from the others.
     */
    @Test
    fun `a stop with bills refusal keeps its hint`() {
        val refused =
            SupabaseError.http(
                400,
                """{"code":"23514","message":"clearlist_tree: a list with bills can't change trips","hint":"has_bills","details":null}""",
            )
        assertTrue(refused.isTreeRefusal, "Still a tree refusal: the shape snaps back")
        assertTrue(refused is SupabaseError.TreeRefused && refused.hint == SupabaseError.TREE_HINT_HAS_BILLS && refused.isHasBillsRefusal)
        val deep = SupabaseError.http(400, """{"code":"23514","message":"clearlist_tree: trips go three levels deep","hint":"too_deep"}""")
        assertTrue(deep.isTreeRefusal && !deep.isHasBillsRefusal)
        assertTrue(!SupabaseError.http(400, """{"code":"23514","message":"clearlist_tree: refused"}""").isHasBillsRefusal)
        assertTrue(!SupabaseError.http(403, """{"message":"Forbidden","hint":"has_bills"}""").isHasBillsRefusal)
    }
}
