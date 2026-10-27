package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.ServerBounds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import java.io.IOException
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The OIDC providers Supabase exchanges tokens for. Android signs in with Google, or with Apple through its Services ID. */
public enum class IdTokenProvider(
    public val raw: String,
) {
    APPLE("apple"),
    GOOGLE("google"),
}

/**
 * What else must happen when the signed-in account changes (iOS
 * `prepareIdentityTransition` / `commitIdentityTransition`): the sync engine
 * saves its queues, widgets and notifications for the old account go.
 */
public interface AccountTransitions {
    /** Before the switch. Throwing stops it, and the old session stays. */
    public fun prepare() {}

    /** After the new state is saved. Must not fail. */
    public fun commit(scope: String) {}

    public companion object {
        public val NONE: AccountTransitions = object : AccountTransitions {}
    }
}

/**
 * Sign-in, the session and its refresh (iOS `SupabaseManager`, API_CONTRACT
 * §1). Confine it to one dispatcher, as iOS keeps it on the main actor.
 *
 * - One refresh at a time: Supabase rotates refresh tokens, so concurrent
 *   refreshes would invalidate all but the first.
 * - A lost refresh reply is retried once at once, within the server's reuse window.
 * - HTTP 400/401 on refresh means the token was revoked or rotated elsewhere: sign out.
 * - Tokens are refreshed when they expire within 60 s, and proactively 120 s
 *   before expiry so realtime sockets stay authorised.
 */
public class AuthClient(
    private val config: SupabaseConfig,
    transport: HttpTransport,
    private val store: SessionStore,
    scope: CoroutineScope,
    private val transitions: AccountTransitions = AccountTransitions.NONE,
    private val clock: () -> Instant = Instant::now,
) {
    private var session: SupabaseSession? = store.load()
    private val gate = AccountRequestGate(session?.scope ?: GUEST_SCOPE, transport)

    /** Refreshes outlive the caller that started them: a rotated token must be saved even if that caller is cancelled. */
    private val background = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
    private var refreshJob: Deferred<SupabaseSession>? = null
    private var proactiveRefresh: Job? = null
    private val refreshes = MutableSharedFlow<SupabaseSession>(extraBufferCapacity = 8)

    /** The name the identity provider shared at this sign-in (Apple: first authorisation only); the name prompt offers it. */
    public var providedName: String? = null
        private set

    init {
        session?.let(::scheduleProactiveRefresh)
    }

    /** A stored session counts as signed in even after the access token lapses; requests refresh on demand. */
    public val isAuthenticated: Boolean get() = session != null
    public val currentUserId: String? get() = session?.userId

    /** The stored access token, as realtime joins with it (it may be about to expire; refreshes push a new one). */
    public val currentAccessToken: String? get() = session?.accessToken
    public val accountScope: String get() = gate.lease.scope
    public val accountLease: AccountLease get() = gate.lease

    /** Every new session, from sign-in or refresh. Realtime pushes the new JWT to its channels (API_CONTRACT §4.4). */
    public val sessionRefreshed: SharedFlow<SupabaseSession> get() = refreshes.asSharedFlow()

    /** Exchanges a provider's ID token for a session, then fills in the profile (API_CONTRACT §1.1, §1.3). */
    public suspend fun signInWithIdToken(
        provider: IdTokenProvider,
        idToken: String,
        rawNonce: String,
        providedName: String? = null,
    ): SupabaseSession {
        val lease = gate.lease
        val body =
            buildJsonObject {
                put("provider", provider.raw)
                put("id_token", idToken)
                put("nonce", rawNonce)
            }
        val (signedIn, email) = authRequest("id_token", body)
        gate.validate(lease)
        persist(signedIn)
        val name = providedName?.trim()?.takeIf { it.isNotEmpty() }
        this.providedName = name
        upsertProfile(signedIn.userId, name, email)
        return signedIn
    }

    /** Signs out locally. There is no server call (API_CONTRACT §1.5). */
    public fun signOut() {
        transitions.prepare()
        store.save(null)
        commitTransition(GUEST_SCOPE)
        session = null
    }

    /** A current access token, refreshed first when it expires within 60 s. */
    public suspend fun validToken(): String {
        gate.validate(gate.lease)
        val current = session ?: throw SupabaseError.NotAuthenticated()
        if (current.expiresAt < clock().plusSeconds(REFRESH_MARGIN_SECONDS)) return refreshSession().accessToken
        return current.accessToken
    }

    /** Refreshes when needed; failures keep the session so the next attempt can succeed. */
    public suspend fun refreshIfNeeded(): String? =
        try {
            validToken()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    /** Refreshes the session. Concurrent callers share one refresh. */
    public suspend fun refreshSession(): SupabaseSession {
        val lease = gate.lease
        gate.validate(lease)
        val job = refreshJob ?: startRefresh(lease)
        val refreshed = job.await()
        gate.validate(lease)
        return refreshed
    }

    /** Sends a request as the current account; see [AccountRequestGate]. */
    public suspend fun send(
        request: Request,
        timeout: Duration = HttpTransport.DEFAULT_TIMEOUT,
    ): HttpResponse = gate.send(request, timeout)

    public suspend fun validate(lease: AccountLease) {
        gate.validate(lease)
    }

    private fun startRefresh(lease: AccountLease): Deferred<SupabaseSession> {
        val current = session ?: throw SupabaseError.NotAuthenticated()
        val job =
            background.async(start = CoroutineStart.LAZY) {
                // Detach before anything that can cancel refreshJob (persist, sign-out), so this never cancels itself.
                val self = currentCoroutineContext().job
                val fresh =
                    try {
                        retryingOnceOnNetworkLoss {
                            authRequest("refresh_token", buildJsonObject { put("refresh_token", current.refreshToken) })
                        }.first.also { gate.validate(lease) }
                    } catch (e: SupabaseError.Http) {
                        if (refreshJob === self) refreshJob = null
                        // The refresh token was revoked or already rotated elsewhere.
                        if (e.status in 400..401 && gate.lease == lease && session?.refreshToken == current.refreshToken) signOut()
                        throw e
                    } finally {
                        if (refreshJob === self) refreshJob = null
                    }
                persist(fresh)
                fresh
            }
        refreshJob = job
        return job
    }

    private suspend fun authRequest(
        grantType: String,
        body: JsonObject,
    ): Pair<SupabaseSession, String?> {
        val response = gate.send(SupabaseRequests.auth(config, grantType, body))
        if (response.status != 200) throw SupabaseError.http(response.status, response.body)
        val auth =
            try {
                AuthJson.decodeFromString<AuthResponse>(response.body)
            } catch (e: IllegalArgumentException) {
                throw SupabaseError.DecodingFailed(e.message ?: "invalid auth response")
            }
        val expiresAt = clock().plusSeconds(auth.expiresIn).epochSecond
        return SupabaseSession(auth.accessToken, auth.refreshToken, expiresAt, auth.user.id) to auth.user.email
    }

    /** Adds the provider's name and email to the profile row the server's trigger created. Failures are ignored. */
    private suspend fun upsertProfile(
        userId: String,
        displayName: String?,
        email: String?,
    ) {
        val body =
            buildJsonObject {
                put("id", userId)
                if (!displayName.isNullOrEmpty()) put("display_name", ServerBounds.text(displayName, ServerBounds.DISPLAY_NAME_LENGTH))
                if (!email.isNullOrEmpty()) put("email", email)
            }
        try {
            val lease = gate.lease
            val token = validToken()
            gate.validate(lease)
            val request =
                SupabaseRequests.rest(
                    config,
                    "/rest/v1/clearlist_profiles",
                    "POST",
                    token,
                    body,
                    prefer = "resolution=merge-duplicates,return=minimal",
                )
            gate.send(request)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Non-fatal: the user is still signed in.
        }
    }

    private fun persist(fresh: SupabaseSession) {
        val changesAccount = fresh.scope != accountScope
        if (changesAccount) transitions.prepare()
        store.save(fresh)
        if (changesAccount) commitTransition(fresh.scope)
        session = fresh
        refreshes.tryEmit(fresh)
        scheduleProactiveRefresh(fresh)
    }

    private fun commitTransition(scope: String) {
        transitions.commit(scope)
        refreshJob?.cancel()
        refreshJob = null
        proactiveRefresh?.cancel()
        proactiveRefresh = null
        providedName = null
        gate.transition(scope)
    }

    private fun scheduleProactiveRefresh(scheduled: SupabaseSession) {
        proactiveRefresh?.cancel()
        val remaining = scheduled.expiresAtEpochSecond - clock().epochSecond - PROACTIVE_LEAD_SECONDS
        val delaySeconds = remaining.coerceIn(30L, 86_400L)
        proactiveRefresh =
            background.launch {
                delay(delaySeconds.seconds)
                // Detach first, so the refresh it starts can schedule the next one without cancelling this.
                if (proactiveRefresh === currentCoroutineContext().job) proactiveRefresh = null
                if (session?.refreshToken != scheduled.refreshToken) return@launch
                try {
                    refreshSession()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The next request refreshes on demand.
                }
            }
    }

    @Serializable
    private data class AuthResponse(
        @SerialName("access_token") val accessToken: String,
        @SerialName("refresh_token") val refreshToken: String,
        @SerialName("expires_in") val expiresIn: Long,
        val user: AuthUser,
    )

    @Serializable
    private data class AuthUser(
        val id: String,
        val email: String? = null,
    )

    public companion object {
        public const val GUEST_SCOPE: String = "guest"
        private const val REFRESH_MARGIN_SECONDS = 60L
        private const val PROACTIVE_LEAD_SECONDS = 120L
        private val AuthJson = Json { ignoreUnknownKeys = true }

        /**
         * Supabase rotates the refresh token as it answers. When the reply is
         * lost the server may already have rotated it and honours the old one
         * only within a short reuse window, so retry once at once. HTTP
         * refusals and cancellation are not retried.
         */
        public suspend fun <T> retryingOnceOnNetworkLoss(operation: suspend () -> T): T =
            try {
                operation()
            } catch (_: IOException) {
                currentCoroutineContext().ensureActive()
                operation()
            }
    }
}
