package com.mwbm.clearlist.core.network

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * PKCE and Supabase's browser sign-in (API_CONTRACT §1.7), which Sign in with Apple uses on Android, and the wording
 * for a request that got no reply. These run on ART too (`:compat:device`): base64url, SHA-256 and URL decoding.
 */
class SupabaseOAuthTest {
    @Test
    fun `the challenge is RFC 7636's S256 of the verifier`() {
        // RFC 7636 Appendix B.
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", Pkce.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }

    @Test
    fun `verifiers are 43 random unreserved characters`() {
        val verifiers = List(50) { Pkce.verifier() }
        for (verifier in verifiers) {
            assertEquals(43, verifier.length)
            assertTrue(Pkce.isVerifier(verifier), verifier)
            assertTrue(Regex("^[A-Za-z0-9_-]+$").matches(verifier), verifier)
        }
        assertEquals(verifiers.size, verifiers.toSet().size)
        assertNotEquals(Pkce.challenge(verifiers[0]), Pkce.challenge(verifiers[1]))
    }

    @Test
    fun `only 43 to 128 unreserved characters make a verifier`() {
        assertTrue(Pkce.isVerifier("a".repeat(43)))
        assertTrue(Pkce.isVerifier("A-b.C_d~".repeat(16)))
        assertFalse(Pkce.isVerifier("a".repeat(42)))
        assertFalse(Pkce.isVerifier("a".repeat(129)))
        listOf("+", "/", "=", " ", "é", "%").forEach { assertFalse(Pkce.isVerifier("a".repeat(42) + it), it) }
    }

    @Test
    fun `the sign-in page is Supabase's authorize for the provider, returning to the app with an S256 challenge`() {
        val config = SupabaseConfig("https://awflqeelefizohkgcopn.supabase.co", "anon")
        assertEquals(
            "https://awflqeelefizohkgcopn.supabase.co/auth/v1/authorize?provider=apple" +
                "&redirect_to=clearlist%3A%2F%2Fauth%2Fcallback&code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM" +
                "&code_challenge_method=s256",
            SupabaseOAuth.authorizeUrl(config, IdTokenProvider.APPLE, "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"),
        )
    }

    @Test
    fun `the callback's code is read from its query`() {
        assertEquals(OAuthCallback.Code("3f1c-AB_9"), SupabaseOAuth.callback("clearlist://auth/callback?code=3f1c-AB_9"))
        // Scheme and host in any case, as the app's other links.
        assertEquals(OAuthCallback.Code("x"), SupabaseOAuth.callback("CLEARLIST://Auth/callback?code=x"))
        assertEquals(OAuthCallback.Code("a b"), SupabaseOAuth.callback("clearlist://auth/callback?code=a%20b&state=ignored"))
    }

    @Test
    fun `an error is read from the query or the fragment, form-encoded`() {
        assertEquals(
            OAuthCallback.Failure("server_error", "Unable to exchange external code: 4/0AQ"),
            SupabaseOAuth.callback(
                "clearlist://auth/callback?error=server_error&error_code=unexpected_failure" +
                    "&error_description=Unable+to+exchange+external+code%3A+4%2F0AQ",
            ),
        )
        assertEquals(
            OAuthCallback.Failure("access_denied", null),
            SupabaseOAuth.callback("clearlist://auth/callback#error=access_denied&error_description="),
        )
        assertEquals(
            OAuthCallback.Failure("bad_oauth_state", null),
            SupabaseOAuth.callback("clearlist://auth/callback?error_code=bad_oauth_state"),
        )
        // An error wins over a code beside it.
        assertEquals(
            OAuthCallback.Failure("access_denied", null),
            SupabaseOAuth.callback("clearlist://auth/callback?code=x&error=access_denied"),
        )
    }

    @Test
    fun `a callback without a usable code or error is incomplete`() {
        listOf(
            "clearlist://auth/callback",
            "clearlist://auth/callback?",
            "clearlist://auth/callback?code=",
            "clearlist://auth/callback?code=%20",
            "clearlist://auth/callback?code=%zz",
            "clearlist://auth/callback#error_description=%",
        ).forEach { assertEquals(OAuthCallback.Incomplete, SupabaseOAuth.callback(it), it) }
    }

    @Test
    fun `other links aren't the callback`() {
        listOf(
            "clearlist://list?id=8c2a",
            "clearlist://joinList?token=abc",
            "clearlist://auth/other?code=x",
            "clearlist://auth/callback/more?code=x",
            "clearlist://authx/callback?code=x",
            "https://clearl1st.mwbm.io/auth/callback?code=x",
            "not a link",
        ).forEach { assertNull(SupabaseOAuth.callback(it), it) }
    }

    @Test
    fun `a request that got no reply reads as iOS words it`() {
        assertEquals("The Internet connection appears to be offline.", NetworkErrorText.of(UnknownHostException("Unable to resolve host")))
        assertEquals("The request timed out.", NetworkErrorText.of(SocketTimeoutException("timeout")))
        assertEquals("The request timed out.", NetworkErrorText.of(InterruptedIOException("timeout")))
        assertEquals("Could not connect to the server.", NetworkErrorText.of(ConnectException("Failed to connect")))
        assertEquals("The network connection was lost.", NetworkErrorText.of(IOException("unexpected end of stream")))
        assertEquals("The network connection was lost.", NetworkErrorText.of(SSLHandshakeException("handshake")))
    }
}
