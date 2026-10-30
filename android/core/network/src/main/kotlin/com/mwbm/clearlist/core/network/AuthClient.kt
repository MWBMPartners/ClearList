package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.common.Ids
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import java.io.IOException
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The OIDC providers Supabase exchanges tokens for. Android signs in with Google, or with Apple through its Services ID. */
@Serializable
public enum class IdTokenProvider(
    public val raw: String,
) {
    @SerialName("apple")
    APPLE("apple"),

    @SerialName("google")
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

    /** After the new state is saved, while the old account's lease and session are still current. Must not fail. */
    public fun commit(scope: String) {}

    /**
     * The change is complete: the new lease and session are in place and [AuthClient.account] has published them.
     * Work for the new account starts here, never in [commit] (iOS starts it from the screens rebuilt for the new
     * `accountGeneration`, ContentView.swift:91, ClearlistApp.swift:200). Must not fail.
     */
    public fun completed() {}

    /**
     * The server confirmed the account's deletion: remove its data from this
     * device. Throwing keeps the proof and the session, so it can be retried.
     */
    public suspend fun removeDeletedAccountData(scope: String) {}

    /** A deletion proof was stored: stop the account's networking until the deletion finishes (iOS `suspendNetworking`). */
    public fun deletionStarted() {}

    /**
     * The server refused the stored proof and it was discarded: the account works again, so its networking starts
     * again (iOS ContentView.swift:119-122, `.onChange(of: hasPendingAccountDeletion)` running `handleScenePhaseActive`
     * while the account is still current). Must not fail.
     */
    public fun deletionProofDiscarded() {}

    public companion object {
        public val NONE: AccountTransitions = object : AccountTransitions {}
    }
}

/**
 * Who the app is working for: the account's lease, and whether anyone is
 * signed in (iOS `SupabaseManager.accountLease`, `isAuthenticated`). A new
 * lease is a new account generation (iOS `accountGeneration`): the app shell
 * rebuilds its screens for it.
 */
public data class AccountState(
    val lease: AccountLease,
    val isAuthenticated: Boolean,
)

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
 * - While an account deletion is pending, nothing else is sent for the
 *   account and it can't sign out or switch: only the deletion can be retried.
 */
public class AuthClient(
    private val config: SupabaseConfig,
    transport: HttpTransport,
    private val store: SessionStore,
    scope: CoroutineScope,
    private val transitions: AccountTransitions = AccountTransitions.NONE,
    private val clock: () -> Instant = Instant::now,
) {
    private val loaded = store.loadState()
    private var session: SupabaseSession? = loaded.session

    /** The stored proof of a deletion the server hasn't confirmed (iOS `pendingDeletionAttempt`). */
    public var pendingDeletion: AccountDeletionAttempt? = loaded.deletionAttempt
        private set
    private val deletionFlight = AccountDeletionFlight()
    private val gate = AccountRequestGate(session?.scope ?: GUEST_SCOPE, transport)

    /** Refreshes outlive the caller that started them: a rotated token must be saved even if that caller is cancelled. */
    private val background = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
    private var refreshJob: Deferred<SupabaseSession>? = null
    private var proactiveRefresh: Job? = null
    private val refreshes = MutableSharedFlow<SupabaseSession>(extraBufferCapacity = 8)
    private val accountState = MutableStateFlow(AccountState(gate.lease, session != null))
    private val pendingDeletionState = MutableStateFlow(pendingDeletion?.scope == gate.lease.scope)

    /** The name the identity provider shared at this sign-in (Apple: first authorisation only); the name prompt offers it. */
    public var providedName: String? = null
        private set

    init {
        if (!hasPendingAccountDeletion) session?.let(::scheduleProactiveRefresh)
    }

    /** Settings shows "Retry Account Deletion" while this is true. */
    public val hasPendingAccountDeletion: Boolean get() = pendingDeletion?.scope == gate.lease.scope

    /**
     * [hasPendingAccountDeletion] now, then each change (iOS's `@Published pendingDeletionAttempt`): a proof stored, a
     * refused one discarded, the deletion confirmed, another account's stray proof becoming this account's.
     */
    public val pendingAccountDeletion: StateFlow<Boolean> get() = pendingDeletionState.asStateFlow()

    /**
     * The identity providers the signed-in account is linked to, read from its access token ([AccessTokenClaims]):
     * Delete Account asks the one Android can confirm. Empty when signed out or unreadable.
     */
    public val accountProviders: Set<String> get() = session?.accessToken?.let(AccessTokenClaims::providers).orEmpty()

    /** A stored session counts as signed in even after the access token lapses; requests refresh on demand. */
    public val isAuthenticated: Boolean get() = session != null
    public val currentUserId: String? get() = session?.userId

    /** The stored access token, as realtime joins with it (it may be about to expire; refreshes push a new one). */
    public val currentAccessToken: String? get() = session?.accessToken
    public val accountScope: String get() = gate.lease.scope
    public val accountLease: AccountLease get() = gate.lease

    /**
     * The account now, then each change: signing in, signing out (also when a
     * refresh is refused) and account deletion. Published once the change is
     * complete, so [isAuthenticated] and [accountLease] already agree with it.
     */
    public val account: StateFlow<AccountState> get() = accountState.asStateFlow()

    /** Every new session, from sign-in or refresh. Realtime pushes the new JWT to its channels (API_CONTRACT §4.4). */
    public val sessionRefreshed: SharedFlow<SupabaseSession> get() = refreshes.asSharedFlow()

    /**
     * Exchanges a provider's ID token for a session, then fills in the profile (API_CONTRACT §1.1, §1.3). Apple shares
     * the person's name only at their first authorisation, which becomes the profile's name as on iOS; Google shares it
     * at every sign-in, so it only fills a profile that has no name yet (§1.7), never replacing one chosen since.
     */
    public suspend fun signInWithIdToken(
        provider: IdTokenProvider,
        idToken: String,
        rawNonce: String,
        providedName: String? = null,
    ): SupabaseSession {
        val body =
            buildJsonObject {
                put("provider", provider.raw)
                put("id_token", idToken)
                put("nonce", rawNonce)
            }
        return signIn("id_token", body, providedName, onlyIfNameless = provider == IdTokenProvider.GOOGLE)
    }

    /**
     * Exchanges the code a browser sign-in returned ([SupabaseOAuth]) and the PKCE verifier it was started with for a
     * session (Supabase `grant_type=pkce`, API_CONTRACT §1.7), then fills in the profile. The name is the one the
     * provider shared, which Supabase keeps in the user's metadata and returns at every sign-in, so it only fills a
     * profile that has none.
     */
    public suspend fun signInWithPkce(
        authCode: String,
        codeVerifier: String,
    ): SupabaseSession {
        val body =
            buildJsonObject {
                put("auth_code", authCode)
                put("code_verifier", codeVerifier)
            }
        return signIn("pkce", body, providedName = null, onlyIfNameless = true)
    }

    private suspend fun signIn(
        grantType: String,
        body: JsonObject,
        providedName: String?,
        onlyIfNameless: Boolean,
    ): SupabaseSession {
        val lease = gate.lease
        val reply = authRequest(grantType, body)
        gate.validate(lease)
        persist(reply.session)
        // Supabase's stored provider name only ever fills a nameless profile: iOS saves Apple's only when Apple shares it.
        val name = (providedName ?: reply.metadataName?.takeIf { onlyIfNameless })?.trim()?.takeIf { it.isNotEmpty() }
        this.providedName = name
        upsertProfile(reply.session.userId, name, reply.email, onlyIfNameless)
        return reply.session
    }

    /** Signs out locally. There is no server call (API_CONTRACT §1.5). */
    public fun signOut() {
        if (hasPendingAccountDeletion) throw SupabaseError.AccountLifecycle(TRANSITION_BLOCKED)
        transitions.prepare()
        saveAuthState(PersistedAuthState.SIGNED_OUT)
        commitTransition(GUEST_SCOPE)
        session = null
        publishAccount()
        transitions.completed()
    }

    /** A current access token, refreshed first when it expires within 60 s. */
    public suspend fun validToken(): String {
        if (hasPendingAccountDeletion) {
            throw SupabaseError.AccountLifecycle(
                "Account deletion is in progress. Open Settings to retry deletion.",
            )
        }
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
        if (hasPendingAccountDeletion) throw CancellationException("Account deletion is pending")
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

    /**
     * Deletes the account with a fresh proof from its provider (Apple: the
     * single-use [authorizationCode] and identity token; Google: the ID
     * token). The proof and current bearer are stored before the first send,
     * so [retryAccountDeletion] can resend them after a failure or a restart.
     */
    public suspend fun deleteAccount(
        provider: IdTokenProvider,
        identityToken: String,
        nonce: String,
        authorizationCode: String = "",
    ): Unit =
        deletionFlight.run {
            if (hasPendingAccountDeletion) {
                throw SupabaseError.AccountLifecycle("Account deletion is already in progress. Use Retry Account Deletion to resume it.")
            }
            val lease = gate.lease
            val token = validToken()
            gate.validate(lease)
            storeDeletionAttempt(AccountDeletionAttempt(lease.scope, token, authorizationCode, identityToken, nonce, provider))
            sendPendingAccountDeletion()
        }

    /** Resends the stored proof unchanged. */
    public suspend fun retryAccountDeletion(): Unit = deletionFlight.run { sendPendingAccountDeletion() }

    private suspend fun sendPendingAccountDeletion() {
        val lease = gate.lease
        val attempt = pendingDeletion?.takeIf { it.scope == lease.scope } ?: throw SupabaseError.NotAuthenticated()
        val response = gate.send(attempt.request(config), AccountDeletionAttempt.TIMEOUT)
        gate.validate(lease)
        if (pendingDeletion != attempt) throw CancellationException("The deletion proof changed")
        if (response.status != 200) {
            val failure =
                try {
                    AuthJson.decodeFromString<DeletionFailure>(response.body)
                } catch (_: IllegalArgumentException) {
                    null
                }
            // Only a refused proof is discarded; anything else is retried with the same one.
            if (failure?.retryWithFreshAppleAuthorization == true) storeDeletionAttempt(null)
            throw SupabaseError.Http(response.status, failure?.error ?: "Deletion could not be completed. Retry to continue.")
        }
        val deleted =
            try {
                AuthJson.decodeFromString<DeletionResult>(response.body).deleted
            } catch (_: IllegalArgumentException) {
                false
            }
        if (!deleted) throw SupabaseError.DecodingFailed("Account deletion was not confirmed.")
        gate.validate(lease)
        AccountDeletionFinalizer.finish(
            prepare = {
                transitions.removeDeletedAccountData(lease.scope)
                transitions.prepare()
            },
            persistSignedOutState = { saveAuthState(PersistedAuthState.SIGNED_OUT) },
            commit = {
                pendingDeletion = null
                commitTransition(GUEST_SCOPE)
                session = null
                publishAccount()
                transitions.completed()
            },
        )
    }

    private fun storeDeletionAttempt(attempt: AccountDeletionAttempt?) {
        saveAuthState(PersistedAuthState(session, attempt))
        pendingDeletion = attempt
        publishPendingDeletion()
        if (attempt != null) {
            proactiveRefresh?.cancel()
            proactiveRefresh = null
            refreshJob?.cancel()
            refreshJob = null
            transitions.deletionStarted()
        } else {
            session?.let(::scheduleProactiveRefresh)
            transitions.deletionProofDiscarded()
        }
    }

    private fun publishPendingDeletion() {
        pendingDeletionState.value = hasPendingAccountDeletion
    }

    /** One write for the session and any proof; a failure keeps what was stored before. */
    private fun saveAuthState(state: PersistedAuthState) {
        try {
            store.saveState(state)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw SupabaseError.Http(500, STORAGE_FAILED)
        }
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
                        }.session.also { gate.validate(lease) }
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

    /** A token reply: the session, and the account's email and provider name (`user_metadata`) when it has them. */
    private class AuthReply(
        val session: SupabaseSession,
        val email: String?,
        val metadataName: String?,
    )

    private suspend fun authRequest(
        grantType: String,
        body: JsonObject,
    ): AuthReply {
        val response = gate.send(SupabaseRequests.auth(config, grantType, body))
        if (response.status != 200) throw SupabaseError.http(response.status, response.body)
        val auth =
            try {
                AuthJson.decodeFromString<AuthResponse>(response.body)
            } catch (e: IllegalArgumentException) {
                throw SupabaseError.DecodingFailed(e.message ?: "invalid auth response")
            }
        val expiresAt = clock().plusSeconds(auth.expiresIn).epochSecond
        val metadata = auth.user.metadata
        val name =
            listOf("full_name", "name").firstNotNullOfOrNull { key ->
                (metadata?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
            }
        return AuthReply(SupabaseSession(auth.accessToken, auth.refreshToken, expiresAt, auth.user.id), auth.user.email, name)
    }

    /**
     * Adds the provider's name and email to the profile row the server's trigger created (API_CONTRACT §1.3). With
     * [onlyIfNameless] the name goes in a second write that changes only a profile without one (§1.7). Failures are
     * ignored.
     */
    private suspend fun upsertProfile(
        userId: String,
        displayName: String?,
        email: String?,
        onlyIfNameless: Boolean,
    ) {
        val name = displayName?.takeIf { it.isNotEmpty() }?.let { ServerBounds.text(it, ServerBounds.DISPLAY_NAME_LENGTH) }
        val body =
            buildJsonObject {
                put("id", userId)
                if (name != null && !onlyIfNameless) put("display_name", name)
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
            // The id is the server's own, a UUID; anything else isn't put in a URL.
            val id = Ids.parse(userId)?.let(Ids::wire)
            if (name != null && onlyIfNameless && id != null) {
                gate.validate(lease)
                val fill =
                    SupabaseRequests.rest(
                        config,
                        "/rest/v1/clearlist_profiles?id=eq.$id&display_name=is.null",
                        "PATCH",
                        token,
                        buildJsonObject { put("display_name", name) },
                        prefer = "return=minimal",
                    )
                gate.send(fill)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Non-fatal: the user is still signed in.
        }
    }

    private fun persist(fresh: SupabaseSession) {
        val changesAccount = fresh.scope != accountScope
        if (changesAccount) {
            if (hasPendingAccountDeletion) throw SupabaseError.AccountLifecycle(TRANSITION_BLOCKED)
            transitions.prepare()
        }
        saveAuthState(PersistedAuthState(fresh, pendingDeletion))
        if (changesAccount) commitTransition(fresh.scope)
        session = fresh
        publishAccount()
        refreshes.tryEmit(fresh)
        scheduleProactiveRefresh(fresh)
        if (changesAccount) transitions.completed()
    }

    /** A refresh of the same account changes neither, so it publishes nothing. */
    private fun publishAccount() {
        publishPendingDeletion()
        accountState.value = AccountState(gate.lease, session != null)
    }

    /** The old account's work ends while its lease is still current (so it saves under its own scope), then the lease moves. */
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
    private data class DeletionFailure(
        val error: String,
        val retryWithFreshAppleAuthorization: Boolean? = null,
    )

    @Serializable
    private data class DeletionResult(
        val deleted: Boolean,
    )

    @Serializable
    private data class AuthUser(
        val id: String,
        val email: String? = null,
        @SerialName("user_metadata") val metadata: JsonObject? = null,
    )

    public companion object {
        public const val GUEST_SCOPE: String = "guest"
        private const val REFRESH_MARGIN_SECONDS = 60L
        private const val PROACTIVE_LEAD_SECONDS = 120L
        private const val TRANSITION_BLOCKED =
            "Account deletion is in progress. Retry deletion before signing out or changing accounts; your personal data remains available."
        private const val STORAGE_FAILED =
            "Secure account storage could not be updated. Your previous session and deletion retry have been retained; try again."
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
