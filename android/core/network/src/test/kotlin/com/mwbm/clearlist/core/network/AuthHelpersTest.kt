package com.mwbm.clearlist.core.network

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Display names (port of iOS DisplayNameValidationTests), nonces, error wording and session storage. */
class AuthHelpersTest {
    @Test
    fun `names outside the server's limit get a plain explanation`() {
        assertEquals("Sam", DisplayNames.validated("  Sam  "))
        assertEquals(60, DisplayNames.validated("a".repeat(60)).length)
        listOf("", "   \n", "a".repeat(61), "👨‍👩‍👧".repeat(13)).forEach { bad ->
            assertFailsWith<SupabaseError.InvalidInput>(bad) { DisplayNames.validated(bad) }
        }
        val error = assertFailsWith<SupabaseError.InvalidInput> { DisplayNames.validated("x".repeat(61)) }
        assertEquals("Your name must be 1 to 60 characters long.", error.message)
        assertFalse(error.message!!.contains("INVALID_NAME"))
    }

    @Test
    fun `nonces are 64 random hex characters and hashed as lowercase hex SHA-256`() {
        val raw = Nonce.raw()
        assertTrue(Regex("^[0-9a-f]{64}$").matches(raw))
        assertNotEquals(raw, Nonce.raw())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Nonce.sha256("abc"))
    }

    @Test
    fun `server errors read message, then error, then msg`() {
        assertEquals("a", SupabaseError.http(400, """{"message":"a","error":"b","msg":"c"}""").serverMessage)
        assertEquals("b", SupabaseError.http(400, """{"error":"b","msg":"c"}""").serverMessage)
        assertEquals("c", SupabaseError.http(400, """{"msg":"c"}""").serverMessage)
        assertEquals("Unknown Supabase error", SupabaseError.http(400, """{"code":"x"}""").serverMessage)
        assertEquals("HTTP 502", SupabaseError.http(502, "<html>Bad gateway</html>").serverMessage)
        assertEquals("HTTP 500", SupabaseError.http(500, "").serverMessage)
        assertEquals("Supabase error 409: duplicate", SupabaseError.http(409, """{"message":"duplicate"}""").message)
    }

    @Test
    fun `a deleting account's refusal is explained for people`() {
        assertEquals(
            "Account deletion is in progress, so this account can't do that. Your personal data remains available.",
            SupabaseError.http(403, """{"code":"42501","message":"Account unavailable"}""").message,
        )
        assertEquals("Supabase error 401: Account unavailable", SupabaseError.http(401, """{"message":"Account unavailable"}""").message)
    }

    @Test
    fun `the production project matches the iOS app's`() {
        assertEquals("https://awflqeelefizohkgcopn.supabase.co", SupabaseConfig.PRODUCTION.url)
        assertEquals(
            "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6ImF3ZmxxZWVsZWZpem9oa2djb3BuIiwic" +
                "m9sZSI6ImFub24iLCJpYXQi" +
                "OjE3NzQ1NTYxMTAsImV4cCI6MjA5MDEzMjExMH0.HcuCph7ASp6ct330gjTTiL5qgTDcHUNJLToOzJfJQ5M",
            SupabaseConfig.PRODUCTION.anonKey,
        )
        assertEquals("https://awflqeelefizohkgcopn.supabase.co/functions/v1", SupabaseConfig.PRODUCTION.functionsUrl)
    }

    /** iOS Cycle1SyncEngineTests.validBodiesRoundTrip. */
    @Test
    fun `valid bodies round-trip`() {
        val body =
            buildJsonObject {
                put("quantity", 2.5)
                put("notes", JsonNull)
                put("is_checked", true)
                put("name", "NaN")
            }
        SupabaseRest.requireFinite(body)
        val decoded = Json.parseToJsonElement(body.toString()).jsonObject
        assertEquals(2.5, decoded.getValue("quantity").jsonPrimitive.double)
        assertEquals(JsonNull, decoded["notes"])
        assertEquals(true, decoded.getValue("is_checked").jsonPrimitive.boolean)
        assertEquals("NaN", decoded.getValue("name").jsonPrimitive.content)
    }

    /** iOS Cycle3CollabTests.accountUnavailableReadsAsPlainLanguage. */
    @Test
    fun `account unavailable reads as plain language`() {
        val error = SupabaseError.Http(403, "Account unavailable")
        assertEquals("Account deletion is in progress, so this account can't do that. Your personal data remains available.", error.message)
        assertFalse(error.message!!.contains("Supabase error"))
    }

    /** iOS Cycle3CollabTests.otherFailuresKeepTheirStatusAndServerMessage. */
    @Test
    fun `other failures keep their status and server message`() {
        assertEquals(
            "Supabase error 403: This shared list is no longer editable.",
            SupabaseError.Http(403, "This shared list is no longer editable.").message,
        )
        assertEquals("Supabase error 500: Account unavailable", SupabaseError.Http(500, "Account unavailable").message)
    }

    /** iOS Cycle3CollabTests.lifecycleRefusalsShowTheirGuidanceButServerConflictsKeepContext. */
    @Test
    fun `lifecycle refusals show their guidance but server conflicts keep context`() {
        val guidance = "Account deletion is in progress. Open Settings to retry deletion."
        assertEquals(guidance, SupabaseError.AccountLifecycle(guidance).message)
        assertEquals("Supabase error 409: duplicate key value", SupabaseError.Http(409, "duplicate key value").message)
    }

    /** iOS Round2SyncTests CollaborationListIdentity.aCreatedInviteAlreadyFetchedIsNotListedTwice. */
    @Test
    fun `a created invite already fetched is not listed twice`() {
        fun invite(id: String) = ShareInvite(id, "l", "editor", "2026-10-13T12:00:00Z")
        val loaded = listOf(invite("b"), invite("a"))
        assertEquals(listOf("b", "a"), ShareInviteList.inserting(invite("a"), loaded).map { it.id })
        assertEquals(listOf("c", "b", "a"), ShareInviteList.inserting(invite("c"), loaded).map { it.id })
        assertEquals(listOf("a", "b"), ShareInviteList.unique(listOf(invite("a"), invite("b"), invite("a"))).map { it.id })
    }

    @Test
    fun `saved sessions round-trip, damaged ones read as signed out, and tokens never print`() {
        val session = SupabaseSession("secret-access", "secret-refresh", 1_800_000_000, "USER-A")
        val proof = AccountDeletionAttempt("user-a", "secret-bearer", "secret-code", "secret-token", "n".repeat(16), IdTokenProvider.GOOGLE)
        val state = PersistedAuthState(session, proof)
        assertEquals(state, SessionStore.decode(SessionStore.encode(state)))
        assertEquals(2, state.version)
        // A bare session, as stored before proofs were kept with it.
        val bare = """{"accessToken":"a","refreshToken":"r","expiresAtEpochSecond":1,"userId":"u"}"""
        assertEquals(PersistedAuthState(SupabaseSession("a", "r", 1, "u")), SessionStore.decode(bare))
        assertEquals("user-a", session.scope)
        listOf("", "not json", "{}", """{"accessToken":"a"}""", "[1]", """{"version":"x"}""").forEach {
            assertEquals(PersistedAuthState.SIGNED_OUT, SessionStore.decode(it), it)
        }
        assertFalse(proof.toString().contains("secret"))
        assertFalse(state.toString().contains("secret"))
        assertFalse(session.toString().contains("secret"))
    }
}
