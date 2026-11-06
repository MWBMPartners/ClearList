package com.mwbm.clearlist.core.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The exact auth requests over real HTTP (API_CONTRACT §1.1–1.3). */
class AuthRequestShapeTest {
    private val server = MockWebServer()
    private val scope = CoroutineScope(Job())
    private lateinit var config: SupabaseConfig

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
        body: String,
    ) = server.enqueue(
        MockResponse
            .Builder()
            .code(code)
            .body(body)
            .build(),
    )

    private fun RecordedRequest.json(): JsonObject = Json.parseToJsonElement(body!!.utf8()).jsonObject

    private fun client(store: SessionStore = InMemorySessionStore()) =
        AuthClient(config, OkHttpTransport(), store, scope, clock = { Instant.ofEpochSecond(1_800_000_000) })

    private val signedIn =
        """{"access_token":"access-1","refresh_token":"refresh-1","expires_in":3600,"user":{"id":"9F1C6A3E-0000-4000-8000-000000000001","email":"sam@example.com"}}"""

    @Test
    fun `sign-in exchanges the ID token, then fills in the profile`() =
        runBlocking<Unit> {
            reply(200, signedIn)
            reply(201, "")
            reply(204, "")
            val store = InMemorySessionStore()
            val session = client(store).signInWithIdToken(IdTokenProvider.GOOGLE, "google-jwt", "raw-nonce", "  ${"n".repeat(250)} ")

            val exchange = server.takeRequest()
            assertEquals("POST", exchange.method)
            assertEquals("/auth/v1/token?grant_type=id_token", exchange.target)
            assertEquals("anon-key", exchange.headers["apikey"])
            assertTrue(exchange.headers["Content-Type"]!!.startsWith("application/json"))
            assertNull(exchange.headers["Authorization"])
            assertEquals(
                Json.parseToJsonElement("""{"provider":"google","id_token":"google-jwt","nonce":"raw-nonce"}"""),
                exchange.json(),
            )

            val profile = server.takeRequest()
            assertEquals("POST", profile.method)
            assertEquals("/rest/v1/clearlist_profiles", profile.target)
            assertEquals("anon-key", profile.headers["apikey"])
            assertEquals("Bearer access-1", profile.headers["Authorization"])
            assertEquals("resolution=merge-duplicates,return=minimal", profile.headers["Prefer"])
            val body = profile.json()
            assertEquals(setOf("id", "email"), body.keys)
            assertEquals("9F1C6A3E-0000-4000-8000-000000000001", body["id"]!!.jsonPrimitive.content)
            assertEquals("sam@example.com", body["email"]!!.jsonPrimitive.content)
            // The name, cut to the server's bound, fills a nameless profile.
            val fill = server.takeRequest()
            assertEquals("PATCH", fill.method)
            val filled = fill.json()["display_name"]!!.jsonPrimitive.content
            assertEquals(200, filled.length)

            assertEquals("9f1c6a3e-0000-4000-8000-000000000001", session.scope)
            assertEquals(1_800_003_600, store.load()?.expiresAtEpochSecond)
        }

    @Test
    fun `without a name or email the profile carries only the id`() =
        runBlocking<Unit> {
            reply(200, signedIn.replace("\"sam@example.com\"", "null"))
            reply(500, """{"message":"boom"}""")
            val client = client()
            client.signInWithIdToken(IdTokenProvider.GOOGLE, "google-jwt", "raw-nonce")
            assertEquals(
                "google",
                server
                    .takeRequest()
                    .json()["provider"]!!
                    .jsonPrimitive.content,
            )
            assertEquals(setOf("id"), server.takeRequest().json().keys)
            // A failed profile write doesn't undo the sign-in.
            assertTrue(client.isAuthenticated)
        }

    @Test
    fun `Google's name, shared at every sign-in, only fills a profile without one`() =
        runBlocking<Unit> {
            reply(200, signedIn)
            reply(201, "")
            reply(204, "")
            val client = client()
            client.signInWithIdToken(IdTokenProvider.GOOGLE, "google-jwt", "raw-nonce", "  Sam Jones ")
            assertEquals("/auth/v1/token?grant_type=id_token", server.takeRequest().target)

            // The profile write iOS makes, without the name …
            val profile = server.takeRequest()
            assertEquals("POST", profile.method)
            assertEquals("/rest/v1/clearlist_profiles", profile.target)
            assertEquals(
                Json.parseToJsonElement("""{"id":"9F1C6A3E-0000-4000-8000-000000000001","email":"sam@example.com"}"""),
                profile.json(),
            )

            // … then the name, which changes only a profile that has none (a name chosen since stays).
            val fill = server.takeRequest()
            assertEquals("PATCH", fill.method)
            assertEquals("/rest/v1/clearlist_profiles?id=eq.9f1c6a3e-0000-4000-8000-000000000001&display_name=is.null", fill.target)
            assertEquals("Bearer access-1", fill.headers["Authorization"])
            assertEquals("anon-key", fill.headers["apikey"])
            assertEquals("return=minimal", fill.headers["Prefer"])
            assertEquals(Json.parseToJsonElement("""{"display_name":"Sam Jones"}"""), fill.json())
            assertEquals("Sam Jones", client.providedName)
        }

    @Test
    fun `without a name from Google, the one Supabase keeps in the user's metadata only fills a nameless profile`() =
        runBlocking<Unit> {
            val withMetadata =
                signedIn.replace(
                    "\"email\":\"sam@example.com\"",
                    "\"email\":\"sam@example.com\",\"user_metadata\":{\"full_name\":\"Sam Jones\",\"provider_id\":\"001\"}",
                )
            reply(200, withMetadata)
            reply(201, "")
            reply(204, "")
            val store = InMemorySessionStore()
            val client = client(store)
            val session = client.signInWithIdToken(IdTokenProvider.GOOGLE, "google-jwt", "raw-nonce")

            assertEquals("/auth/v1/token?grant_type=id_token", server.takeRequest().target)
            assertEquals(setOf("id", "email"), server.takeRequest().json().keys)
            val fill = server.takeRequest()
            assertEquals("PATCH", fill.method)
            assertTrue(fill.target.endsWith("&display_name=is.null"), fill.target)
            assertEquals(Json.parseToJsonElement("""{"display_name":"Sam Jones"}"""), fill.json())
            assertEquals("Sam Jones", client.providedName)
            assertEquals("9f1c6a3e-0000-4000-8000-000000000001", session.scope)
            assertEquals(session, store.load())
        }

    @Test
    fun `refresh sends only the refresh token`() =
        runBlocking<Unit> {
            reply(200, signedIn)
            val store = InMemorySessionStore(SupabaseSession("expired", "refresh-0", 1_799_999_000, "9f1c6a3e-0000-4000-8000-000000000001"))
            assertEquals("access-1", client(store).validToken())
            val request = server.takeRequest()
            assertEquals("/auth/v1/token?grant_type=refresh_token", request.target)
            assertEquals("anon-key", request.headers["apikey"])
            assertNull(request.headers["Authorization"])
            assertEquals(Json.parseToJsonElement("""{"refresh_token":"refresh-0"}"""), request.json())
        }

    @Test
    fun `a refused sign-in reports the server's message and stays signed out`() =
        runBlocking<Unit> {
            reply(400, """{"error":"invalid_request","error_description":"Bad ID token","msg":"Bad ID token"}""")
            val client = client()
            val error = assertFailsWith<SupabaseError.Http> { client.signInWithIdToken(IdTokenProvider.GOOGLE, "bad", "nonce") }
            assertEquals("invalid_request", error.serverMessage)
            assertEquals(false, client.isAuthenticated)
        }

    @Test
    fun `an unreadable sign-in reply is a decoding failure`() =
        runBlocking<Unit> {
            reply(200, """{"access_token":"a"}""")
            assertFailsWith<SupabaseError.DecodingFailed> { client().signInWithIdToken(IdTokenProvider.GOOGLE, "jwt", "nonce") }
        }
}
