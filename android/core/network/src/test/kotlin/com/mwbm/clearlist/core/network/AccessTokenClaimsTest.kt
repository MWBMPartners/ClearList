package com.mwbm.clearlist.core.network

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The providers read from a Supabase access token (Delete Account's choice of proof). The tokens are shaped as Supabase
 * Auth issues them; the first one's payload is unpadded base64url with a `_` and a non-ASCII name, so it pins java.util's
 * URL decoder on the JDK and on ART (`:compat:device`) to one answer.
 */
class AccessTokenClaimsTest {
    private fun token(payload: String) = "$HEADER.$payload.c2lnbmF0dXJl"

    @Test
    fun `a Google account linked to Apple too names both`() {
        assertEquals(setOf("google", "apple"), AccessTokenClaims.providers(token(GOOGLE_AND_APPLE)))
    }

    @Test
    fun `an Apple account names Apple`() {
        assertEquals(setOf("apple"), AccessTokenClaims.providers(token(APPLE)))
    }

    @Test
    fun `the first provider counts when there's no list, lowercased`() {
        assertEquals(setOf("apple"), AccessTokenClaims.providers(token(PROVIDER_ONLY)))
    }

    @Test
    fun `anything unreadable names none`() {
        assertEquals(emptySet(), AccessTokenClaims.providers(token(NO_METADATA)))
        assertEquals(emptySet(), AccessTokenClaims.providers("not-a-jwt"))
        assertEquals(emptySet(), AccessTokenClaims.providers("a.b.c.d"))
        assertEquals(emptySet(), AccessTokenClaims.providers("$HEADER.***.sig"))
        // Base64url of `[1,2]`: JSON, but not an object.
        assertEquals(emptySet(), AccessTokenClaims.providers("$HEADER.WzEsMl0.sig"))
        // A padded payload reads as an unpadded one.
        assertEquals(setOf("apple"), AccessTokenClaims.providers(token("$PROVIDER_ONLY=")))
    }

    private companion object {
        const val HEADER = "eyJhbGciOiJIUzI1NiIsImtpZCI6IktxOHhSMiIsInR5cCI6IkpXVCJ9"

        /** `app_metadata: {provider: google, providers: [google, apple]}`, with iss, sub, amr, a name "Sam Ø'Brien ~?>"… */
        const val GOOGLE_AND_APPLE =
            "eyJpc3MiOiJodHRwczovL2F3ZmxxZWVsZWZpem9oa2djb3BuLnN1cGFiYXNlLmNvL2F1dGgvdjEiLCJzdWIiOiI5ZjFjNmEzZS0wMDAwLTQwMDAtODAw" +
                "MC0wMDAwMDAwMDAwMGEiLCJhdWQiOiJhdXRoZW50aWNhdGVkIiwiZXhwIjoxNzkzNDA0ODAwLCJpYXQiOjE3OTM0MDEyMDAsImVtYWlsIjoic2FtQGV4" +
                "YW1wbGUuY29tIiwicGhvbmUiOiIiLCJhcHBfbWV0YWRhdGEiOnsicHJvdmlkZXIiOiJnb29nbGUiLCJwcm92aWRlcnMiOlsiZ29vZ2xlIiwiYXBwbGUi" +
                "XX0sInVzZXJfbWV0YWRhdGEiOnsiZnVsbF9uYW1lIjoiU2FtIMOYJ0JyaWVuIH4_PiIsImVtYWlsX3ZlcmlmaWVkIjp0cnVlfSwicm9sZSI6ImF1dGhl" +
                "bnRpY2F0ZWQiLCJhYWwiOiJhYWwxIiwiYW1yIjpbeyJtZXRob2QiOiJvYXV0aCIsInRpbWVzdGFtcCI6MTc5MzQwMTIwMH1dLCJzZXNzaW9uX2lkIjoi" +
                "NWIwZTlkMmEtMTExMS00MjIyLTgzMzMtNDQ0NDU1NTU2NjY2IiwiaXNfYW5vbnltb3VzIjpmYWxzZX0"

        /** `app_metadata: {provider: apple, providers: [apple]}`. */
        const val APPLE =
            "eyJzdWIiOiJ4IiwiYXBwX21ldGFkYXRhIjp7InByb3ZpZGVyIjoiYXBwbGUiLCJwcm92aWRlcnMiOlsiYXBwbGUiXX0sInJvbGUiOiJhdXRoZW50aWNhdGVkIn0"

        /** `app_metadata: {provider: Apple}`. */
        const val PROVIDER_ONLY = "eyJzdWIiOiJ4IiwiYXBwX21ldGFkYXRhIjp7InByb3ZpZGVyIjoiQXBwbGUifX0"

        /** `{sub: x}`. */
        const val NO_METADATA = "eyJzdWIiOiJ4In0"
    }
}
