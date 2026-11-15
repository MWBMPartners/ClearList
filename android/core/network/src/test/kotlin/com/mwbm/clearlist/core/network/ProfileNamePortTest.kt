package com.mwbm.clearlist.core.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Ports of iOS `ProfileNameTests` (AccountLifecycleTests.swift): the profile's name at sign-in and `set_display_name`.
 * Sign-in is Google's on Android, which shares its name at every sign-in and so fills only a nameless profile in a second
 * write (API_CONTRACT §1.7); the name the profile has is never replaced.
 */
class ProfileNamePortTest {
    private val server = MockWebServer()
    private val scope = CoroutineScope(Job())
    private lateinit var config: SupabaseConfig
    private val now = Instant.ofEpochSecond(1_800_000_000)
    private val family = "👨‍👩‍👧‍👦" // 7 scalars, 1 character

    @BeforeTest
    fun start() {
        server.start()
        config = SupabaseConfig(server.url("/").toString().trimEnd('/'), "anon-key")
    }

    @AfterTest
    fun stop() {
        scope.cancel()
        server.close()
    }

    private fun reply(
        code: Int,
        body: String = "",
    ) = server.enqueue(
        MockResponse
            .Builder()
            .code(code)
            .body(body)
            .build(),
    )

    private fun RecordedRequest.json(): JsonElement = Json.parseToJsonElement(body!!.utf8())

    private fun signedInReply(
        access: String,
        email: String? = "ann@example.com",
    ) = """{"access_token":"$access","refresh_token":"r-$access","expires_in":3600,""" +
        """"user":{"id":"9F1C6A3E-0000-4000-8000-000000000001","email":${email?.let { "\"$it\"" }}}}"""

    private fun client() = AuthClient(config, OkHttpTransport(), InMemorySessionStore(), scope, clock = { now })

    private fun scalars(text: String) = text.codePointCount(0, text.length)

    /**
     * Signing in exchanges the provider's token, then upserts the profile (merging into the row the sign-up trigger made)
     * with the email, then fills the name in a second write: trimmed of spaces and tabs at the ends (inner ones kept) and
     * cut to 200 Unicode scalars at a character boundary, so an emoji that would cross the limit goes whole. The name
     * prompt is offered the whole trimmed name.
     */
    @Test
    fun profileUpsertSendsBoundedName() =
        runBlocking<Unit> {
            reply(200, signedInReply("token-1"))
            reply(201)
            reply(204)
            val tail = "Lee" + "e".repeat(190) + family + "Z"
            val client = client()

            val session = client.signInWithIdToken(IdTokenProvider.GOOGLE, "google-jwt", "nonce-1", " \tAnn $tail")

            assertEquals("token-1", session.accessToken)
            assertEquals("9f1c6a3e-0000-4000-8000-000000000001", client.accountScope)
            val token = server.takeRequest()
            val profile = server.takeRequest()
            val fill = server.takeRequest()
            assertEquals("POST /auth/v1/token?grant_type=id_token", "${token.method} ${token.target}")
            assertEquals(
                Json.parseToJsonElement("""{"provider":"google","id_token":"google-jwt","nonce":"nonce-1"}"""),
                token.json(),
            )
            assertEquals(null, token.headers["Authorization"]?.takeIf { it.startsWith("Bearer token") })
            assertEquals("POST /rest/v1/clearlist_profiles", "${profile.method} ${profile.target}")
            assertEquals(
                Json.parseToJsonElement("""{"id":"9F1C6A3E-0000-4000-8000-000000000001","email":"ann@example.com"}"""),
                profile.json(),
            )
            assertEquals("resolution=merge-duplicates,return=minimal", profile.headers["Prefer"])
            assertEquals("Bearer token-1", profile.headers["Authorization"])
            val bounded = "Ann Lee" + "e".repeat(190)
            assertEquals(197, scalars(bounded))
            assertEquals("PATCH", fill.method)
            assertEquals("/rest/v1/clearlist_profiles?id=eq.9f1c6a3e-0000-4000-8000-000000000001&display_name=is.null", fill.target)
            assertEquals(
                bounded,
                fill
                    .json()
                    .jsonObject["display_name"]!!
                    .jsonPrimitive.content,
            )
            assertEquals("Ann $tail", client.providedName)
            assertEquals(3, server.requestCount)
        }

    /**
     * No name from the provider (a later sign-in), or one of only spaces: the profile write carries the id (and the email
     * only when the provider gives one) and nothing fills the name, so the name the profile has is kept. A failed upsert
     * isn't retried and doesn't fail the sign-in.
     */
    @Test
    fun profileWithoutANameSendsNoneAndItsFailureIsNotFatal() =
        runBlocking<Unit> {
            val client = client()
            reply(200, signedInReply("token-1", email = null))
            reply(201)
            client.signInWithIdToken(IdTokenProvider.GOOGLE, "jwt-1", "n-1", null)
            reply(200, signedInReply("token-2", email = null))
            reply(201)
            client.signInWithIdToken(IdTokenProvider.GOOGLE, "jwt-2", "n-2", "   ")
            assertEquals(null, client.providedName)
            reply(200, signedInReply("token-3", email = null))
            reply(500, """{"message":"unavailable"}""")
            reply(204)
            val session = client.signInWithIdToken(IdTokenProvider.GOOGLE, "jwt-3", "n-3", "Bo")

            val requests = List(server.requestCount) { server.takeRequest() }
            val profiles = requests.filter { it.method == "POST" && it.target == "/rest/v1/clearlist_profiles" }
            assertEquals(3, profiles.size)
            assertEquals(setOf("id"), profiles[0].json().jsonObject.keys)
            assertEquals(setOf("id"), profiles[1].json().jsonObject.keys)
            assertEquals(setOf("id"), profiles[2].json().jsonObject.keys)
            // The name fills only after the third sign-in, once: no write retries the failed upsert.
            val fills = requests.filter { it.method == "PATCH" }
            assertEquals(1, fills.size)
            assertEquals(
                "Bo",
                fills
                    .single()
                    .json()
                    .jsonObject["display_name"]!!
                    .jsonPrimitive.content,
            )
            assertEquals(7, requests.size)
            assertEquals("token-3", session.accessToken)
            assertEquals("token-3", client.currentAccessToken)
            assertEquals("Bo", client.providedName)
            assertTrue(client.isAuthenticated)
        }

    private fun rest(): SupabaseRest {
        val session = SupabaseSession("token-0", "refresh-0", now.epochSecond + 3600, "USER-A")
        val auth = AuthClient(config, OkHttpTransport(), InMemorySessionStore(session), scope, clock = { now })
        return SupabaseRest(config, auth, InMemoryInviteTokenStore(), clock = { now })
    }

    /**
     * Setting the name: trimmed of spaces and newlines, then sent alone to `set_display_name` (which renames the profile
     * and every membership row). A name that's blank or longer than 60 Unicode scalars (Postgres `length`, not characters)
     * is refused in plain words before any request; the server's own `INVALID_NAME` reads the same, and any other failure
     * is passed on.
     */
    @Test
    fun displayNameIsTrimmedAndCheckedBeforeSending() =
        runBlocking<Unit> {
            val rest = rest()
            reply(204)
            assertEquals("Ann Lee", rest.setDisplayName("  Ann Lee \n"))
            val first = server.takeRequest()
            assertEquals("POST /rest/v1/rpc/set_display_name", "${first.method} ${first.target}")
            assertEquals(Json.parseToJsonElement("""{"p_name":"Ann Lee"}"""), first.json())
            assertEquals("Bearer token-0", first.headers["Authorization"])

            val accented = "é".repeat(30) // 30 characters, 60 scalars
            for (refused in listOf("  \n\t ", accented + "é")) {
                val error =
                    assertFailsWith<SupabaseError.InvalidInput>("${scalars(refused)} scalars were sent") { rest.setDisplayName(refused) }
                assertEquals("Your name must be 1 to 60 characters long.", error.message)
            }
            assertEquals(1, server.requestCount)

            reply(204)
            assertEquals(accented, rest.setDisplayName(accented))
            val sent =
                server
                    .takeRequest()
                    .json()
                    .jsonObject["p_name"]!!
                    .jsonPrimitive.content
            assertEquals(60, scalars(sent))

            reply(400, """{"code":"P0001","message":"INVALID_NAME"}""")
            assertEquals(DisplayNames.RULE, assertFailsWith<SupabaseError.InvalidInput> { rest.setDisplayName("Zed") }.message)
            reply(503, """{"message":"unavailable"}""")
            assertEquals(503, assertFailsWith<SupabaseError.Http> { rest.setDisplayName("Zed") }.status)
            assertEquals(4, server.requestCount)
        }
}
