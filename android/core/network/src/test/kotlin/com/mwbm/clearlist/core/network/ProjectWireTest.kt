package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.model.ProjectRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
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

/** The project link RPCs and a server without the projects migration (API_CONTRACT §14; iOS `ProjectWireTests`). */
class ProjectWireTest {
    private val server = MockWebServer()
    private val scope = CoroutineScope(Job())
    private val now = Instant.parse("2026-12-22T09:30:00Z")
    private lateinit var rest: SupabaseRest

    private val missingColumn =
        """{"code":"PGRST204","message":"Could not find the 'project_type' column of 'grocery_lists' in the schema cache"}"""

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

    private fun sentBody(): String = server.takeRequest(5, TimeUnit.SECONDS)!!.body!!.utf8()

    private val row =
        JsonObject(
            mapOf(
                "id" to JsonPrimitive("a0000000-0000-0000-0000-000000000000"),
                "name" to JsonPrimitive("Party"),
                "layout" to JsonPrimitive("project"),
                "project_type" to JsonPrimitive("general"),
            ),
        )

    @Test
    fun `a backup on an old server drops only the project columns`() =
        runBlocking {
            reply(missingColumn, 400)
            reply(code = 201)
            rest.upsertBackupListRows(listOf(row))
            assertTrue("project_type" in sentBody())
            val second = sentBody()
            assertFalse("project_" in second.replace("\"project\"", ""))
            assertTrue("\"layout\":\"project\"" in second && "Party" in second)

            // A share is not retried without them: it says so.
            reply(missingColumn, 400)
            val error = assertFailsWith<SupabaseError.Http> { rest.upsertListRows(listOf(row)) }
            assertTrue(error.isMissingProjectColumns)
        }

    @Test
    fun `another missing column is not taken for a project's`() {
        val other = SupabaseError.http(400, """{"code":"PGRST204","message":"Could not find the 'colour' column of 'grocery_lists'"}""")
        assertFalse(other.isMissingProjectColumns)
    }

    @Test
    fun `a private or unknown state reads as nothing but private`() {
        val hidden = UUID.randomUUID()
        val links =
            ProjectWire
                .links(
                    """{"projectId":"$hidden","canEdit":true,"links":[""" +
                        """{"id":"${UUID.randomUUID()}","role":"menu","state":"secret",""" +
                        """"kind":"list","targetId":"$hidden","name":"Hidden",""" +
                        """"emoji":"x"},""" +
                        """{"id":"${UUID.randomUUID()}","role":"nonsense","state":"open",""" +
                        """"kind":"list","targetId":"$hidden",""" +
                        """"name":"Shop","emoji":"🛒"},""" +
                        """{"id":"${UUID.randomUUID()}","role":"menu","state":"private","kind":null,"targetId":null,"name":null}]}""",
                )!!
                .links
        val private = ProjectWire.Link.State.PRIVATE
        assertEquals(ProjectWire.Link(links[0].id, ProjectRole.MENU, private), links[0])
        assertEquals(ProjectRole.OTHER, links[1].role)
        assertEquals("Shop", links[1].name)
        assertEquals(ProjectWire.Link(links[2].id, ProjectRole.MENU, private), links[2])
        assertNull(ProjectWire.links("[]"))
    }

    @Test
    fun `refusals are named`() {
        fun refusal(
            status: Int,
            code: String,
            hint: String = "",
        ) = ProjectWire.refusal(status, """{"code":"$code","hint":"$hint"}""")
        assertEquals(ProjectWire.Refusal.Unavailable, refusal(404, "PGRST202"))
        assertEquals(ProjectWire.Refusal.ReadOnly, refusal(403, "42501", "read_only"))
        assertEquals(ProjectWire.Refusal.TargetUnavailable, refusal(403, "42501", "target_unavailable"))
        assertEquals(ProjectWire.Refusal.Forbidden, refusal(403, "42501", "forbidden"))
        assertEquals(ProjectWire.Refusal.TooMany, refusal(400, "23514", "too_many"))
        assertEquals(ProjectWire.Refusal.NotLinkable, refusal(400, "23514", "not_linkable"))
        assertEquals(ProjectWire.Refusal.NotAProject, refusal(400, "23514", "not_a_project"))
    }
}
