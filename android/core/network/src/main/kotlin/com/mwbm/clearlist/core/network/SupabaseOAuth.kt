package com.mwbm.clearlist.core.network

import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * PKCE (RFC 7636) for sign-in through Supabase's OAuth flow in the browser, which Android uses for Sign in with Apple
 * (iOS signs in natively; API_CONTRACT §1.7). The verifier stays on the device; Supabase gets only its [challenge]
 * with the sign-in and the verifier with the code, so a code another app intercepts or sends is no use without it.
 */
public object Pkce {
    private val random = SecureRandom()
    private val base64Url = Base64.getUrlEncoder().withoutPadding()

    /** 32 random bytes as unpadded base64url: 43 characters from RFC 7636's unreserved set. */
    public fun verifier(): String = base64Url.encodeToString(ByteArray(32).also(random::nextBytes))

    /** The S256 challenge: the unpadded base64url SHA-256 of the verifier's ASCII. */
    public fun challenge(verifier: String): String =
        base64Url.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

    /** RFC 7636 §4.1: 43 to 128 of `A–Z a–z 0–9 - . _ ~`. */
    public fun isVerifier(value: String): Boolean = value.length in 43..128 && value.all { it.isUnreserved() }

    private fun Char.isUnreserved() = this in 'A'..'Z' || this in 'a'..'z' || this in '0'..'9' || this in "-._~"
}

/** What Supabase sent back to [SupabaseOAuth.REDIRECT] at the end of a browser sign-in. */
public sealed interface OAuthCallback {
    /** The one-time code to exchange with the verifier ([AuthClient.signInWithPkce]). */
    public data class Code(
        val code: String,
    ) : OAuthCallback

    /** The provider or Supabase refused: [error] is the OAuth error code, [description] its wording when given. */
    public data class Failure(
        val error: String,
        val description: String?,
    ) : OAuthCallback

    /** The callback came with neither a code nor an error (or with one that can't be read). */
    public data object Incomplete : OAuthCallback
}

/**
 * Supabase's browser sign-in with PKCE (Supabase Auth `GET /auth/v1/authorize` and `grant_type=pkce`; API_CONTRACT
 * §1.7): the page to open, and the link it returns to.
 */
public object SupabaseOAuth {
    /** Where Supabase sends the browser back; it must be in the project's allowed redirect URLs (`supabase/config.toml`). */
    public const val REDIRECT: String = "clearlist://auth/callback"

    /** The page that starts signing in with [provider], the code bound to [codeChallenge] (S256). */
    public fun authorizeUrl(
        config: SupabaseConfig,
        provider: IdTokenProvider,
        codeChallenge: String,
    ): String =
        "${config.authUrl}/authorize?provider=${encode(provider.raw)}&redirect_to=${encode(REDIRECT)}" +
            "&code_challenge=${encode(codeChallenge)}&code_challenge_method=s256"

    /**
     * What [link] reports, or null when it isn't the sign-in callback (`clearlist://auth/callback`, scheme and host in
     * any case). Supabase puts the code in the query, and an error in the query or the fragment.
     */
    public fun callback(link: String): OAuthCallback? {
        // Read by hand rather than with java.net.URI, which refuses a whole link over one bad escape: a broken
        // callback is still the callback, and reads as incomplete.
        val fragmentStart = link.indexOf('#').takeIf { it >= 0 } ?: link.length
        val queryStart = link.indexOf('?').takeIf { it in 0 until fragmentStart } ?: fragmentStart
        val base = link.substring(0, queryStart)
        if (base.length != PREFIX.length + PATH.length) return null
        if (!base.substring(0, PREFIX.length).equals(PREFIX, ignoreCase = true) || !base.endsWith(PATH)) return null
        val query = link.substring(queryStart, fragmentStart).removePrefix("?")
        val fragment = link.substring(fragmentStart).removePrefix("#")
        val params = (form(fragment) ?: return OAuthCallback.Incomplete) + (form(query) ?: return OAuthCallback.Incomplete)
        val error = params["error"]?.takeIf { it.isNotBlank() } ?: params["error_code"]?.takeIf { it.isNotBlank() }
        if (error != null) return OAuthCallback.Failure(error, params["error_description"]?.takeIf { it.isNotBlank() })
        return params["code"]?.takeIf { it.isNotBlank() }?.let(OAuthCallback::Code) ?: OAuthCallback.Incomplete
    }

    /** Form-encoded pairs (`+` is a space); null when an escape is malformed. */
    private fun form(raw: String?): Map<String, String>? {
        if (raw.isNullOrEmpty()) return emptyMap()
        val params = HashMap<String, String>()
        for (part in raw.split('&')) {
            if (part.isEmpty()) continue
            try {
                params[decode(part.substringBefore('='))] = decode(part.substringAfter('=', ""))
            } catch (_: IllegalArgumentException) {
                return null
            }
        }
        return params
    }

    /** [REDIRECT]'s scheme and host, read in any case as the app's other links are, then its path. */
    private const val PREFIX = "clearlist://auth"
    private const val PATH = "/callback"

    // By charset name: the Charset overloads are API 33 (M7h).
    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8")

    private fun decode(value: String) = URLDecoder.decode(value, "UTF-8")
}
