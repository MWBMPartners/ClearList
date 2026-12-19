package com.mwbm.clearlist.wear.standalone

import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant

/** Google's ID token for a nonce (Credential Manager's `GetGoogleIdOption`), which a test supplies by hand. */
fun interface GoogleIdTokenSource {
    /** The token for [hashedNonce] (SHA-256 of the raw nonce as lowercase hex); throws when the person cancels or none is available. */
    suspend fun idToken(hashedNonce: String): String
}

/** Credential Manager on Wear: "Sign in with Google" for the project's Google web client (API_CONTRACT §1.7). */
class CredentialManagerGoogle(
    private val context: Context,
    private val webClientId: String,
) : GoogleIdTokenSource {
    override suspend fun idToken(hashedNonce: String): String {
        check(webClientId.isNotEmpty()) { "Google sign-in isn't set up" }
        val option =
            GetGoogleIdOption
                .Builder()
                .setServerClientId(
                    webClientId,
                ).setFilterByAuthorizedAccounts(false)
                .setNonce(hashedNonce)
                .build()
        val result = CredentialManager.create(context).getCredential(context, GetCredentialRequest(listOf(option)))
        return GoogleIdTokenCredential.createFrom(result.credential.data).idToken
    }
}

/** Why signing in or reaching the server with the session failed. */
sealed class WearAuthError(
    message: String,
) : Exception(message) {
    /** No session, or the server revoked it: sign in again. */
    class SignedOut : WearAuthError("Signed out")

    class Refused(
        val status: Int,
    ) : WearAuthError("The server refused ($status)")
}

/**
 * The standalone watch's session (docs/widgets/DESIGN.md W42; API_CONTRACT §1.7, §1.2): "Sign in with Google" ends in the §1.1
 * token exchange (`provider: google`, the raw nonce, its SHA-256 given to Google), and the session is kept in [vault]. [accessToken]
 * refreshes on demand when it ends within 60 s, one refresh at a time (the server rotates refresh tokens), retries once when no answer
 * came, and on a 400 or 401 signs out. Sign Out forgets it.
 */
class WearAuth(
    private val vault: SessionVault,
    private val http: HttpTransport,
    private val google: GoogleIdTokenSource,
    private val clock: () -> Instant = Instant::now,
    private val random: SecureRandom = SecureRandom(),
) {
    private val refreshing = Mutex()
    private var session: WearSession? = null
    private var loaded = false

    /** Signed in now. */
    val isSignedIn: Boolean get() = current() != null

    /** The account's id, lowercase, when signed in. */
    val userId: String? get() = current()?.userId?.lowercase()

    @Synchronized
    private fun current(): WearSession? {
        if (!loaded) {
            session = vault.read()
            loaded = true
        }
        return session
    }

    @Synchronized
    private fun store(next: WearSession?) {
        session = next
        loaded = true
        if (next == null) vault.clear() else vault.write(next)
    }

    /** API_CONTRACT §1.7: a nonce, Google's token for it, the exchange. */
    suspend fun signIn() {
        val raw = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        val token = google.idToken(sha256Hex(raw))
        val body =
            JsonObject(
                mapOf("provider" to JsonPrimitive("google"), "id_token" to JsonPrimitive(token), "nonce" to JsonPrimitive(raw)),
            ).toString()
        val reply = http.send(HttpRequest("POST", "${WearBackend.URL}/auth/v1/token?grant_type=id_token", authHeaders(), body))
        if (reply.status != 200) throw WearAuthError.Refused(reply.status)
        store(parse(reply.body) ?: throw WearAuthError.Refused(reply.status))
    }

    fun signOut() = store(null)

    /** A valid access token, refreshed first when it ends within 60 s (§0.1); [WearAuthError.SignedOut] when there is none. */
    suspend fun accessToken(): String {
        val now = current() ?: throw WearAuthError.SignedOut()
        if (now.expiresAt.isAfter(clock().plusSeconds(REFRESH_MARGIN))) return now.accessToken
        return refresh(now).accessToken
    }

    /** §1.2: one at a time; a caller that waited finds the new session and uses it. */
    private suspend fun refresh(stale: WearSession): WearSession =
        refreshing.withLock {
            val latest = current() ?: throw WearAuthError.SignedOut()
            if (latest.refreshToken != stale.refreshToken && latest.expiresAt.isAfter(clock().plusSeconds(REFRESH_MARGIN))) return latest
            val request =
                HttpRequest(
                    "POST",
                    "${WearBackend.URL}/auth/v1/token?grant_type=refresh_token",
                    authHeaders(),
                    JsonObject(mapOf("refresh_token" to JsonPrimitive(latest.refreshToken))).toString(),
                )
            // Once more at once when no answer came, to stay inside the server's reuse window.
            val reply =
                try {
                    http.send(request)
                } catch (_: IOException) {
                    http.send(request)
                }
            if (reply.status == 400 || reply.status == 401) {
                store(null)
                throw WearAuthError.SignedOut()
            }
            if (reply.status != 200) throw WearAuthError.Refused(reply.status)
            (parse(reply.body) ?: throw WearAuthError.Refused(reply.status)).also(::store)
        }

    private fun parse(body: String): WearSession? =
        runCatching {
            val o = Json.parseToJsonElement(body).jsonObject
            WearSession(
                accessToken = (o["access_token"] as JsonPrimitive).content,
                refreshToken = (o["refresh_token"] as JsonPrimitive).content,
                expiresAt = clock().plusSeconds((o["expires_in"] as JsonPrimitive).intOrNull?.toLong() ?: 3_600),
                userId = (o["user"]!!.jsonObject["id"] as JsonPrimitive).contentOrNull ?: return null,
            )
        }.getOrNull()

    private fun authHeaders() = mapOf("apikey" to WearBackend.ANON_KEY, "Content-Type" to "application/json")

    companion object {
        const val REFRESH_MARGIN: Long = 60

        fun sha256Hex(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
