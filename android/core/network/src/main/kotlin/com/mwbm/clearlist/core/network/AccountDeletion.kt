package com.mwbm.clearlist.core.network

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Request
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The fresh proof of identity a deletion is sent with (iOS
 * `AccountDeletionAttempt`, extended for Android's Google accounts). It is
 * stored with the session before the first send, and every retry resends it
 * unchanged, with the same bearer, even after the server has revoked that
 * session (API_CONTRACT §3.11).
 */
@Serializable
public data class AccountDeletionAttempt(
    val scope: String,
    val bearer: String,
    /** Apple's single-use code; empty for Google. */
    val authorizationCode: String,
    val identityToken: String,
    /** The raw nonce whose SHA-256 the identity token carries. */
    val nonce: String,
    val provider: IdTokenProvider = IdTokenProvider.APPLE,
) {
    public companion object {
        public val TIMEOUT: Duration = 60.seconds
    }

    /** The `delete-account` request: Apple's body exactly as the iPhone sends it, or Google's with `provider`. Keys sorted. */
    public fun request(config: SupabaseConfig): Request {
        val body =
            buildJsonObject {
                if (provider == IdTokenProvider.APPLE) put("authorizationCode", authorizationCode)
                put("identityToken", identityToken)
                put("nonce", nonce)
                if (provider == IdTokenProvider.GOOGLE) put("provider", provider.raw)
            }
        return SupabaseRequests
            .function(config, "delete-account", bearer, body)
            .newBuilder()
            .header("apikey", config.anonKey)
            .build()
    }

    override fun toString(): String = "AccountDeletionAttempt(scope=$scope, provider=$provider)"
}

/**
 * The session and any pending deletion proof, stored as one record so they
 * change together (iOS `PersistedAuthState`, version 2). An explicit
 * signed-out record means signed out, never "fall back to an older session".
 */
@Serializable
public data class PersistedAuthState(
    val session: SupabaseSession? = null,
    val deletionAttempt: AccountDeletionAttempt? = null,
    val version: Int = VERSION,
) {
    public companion object {
        public const val VERSION: Int = 2
        public val SIGNED_OUT: PersistedAuthState = PersistedAuthState()
    }
}

/**
 * Finishing a confirmed deletion (iOS `AccountDeletionFinalizer`): the proof is
 * kept until local cleanup and the signed-out write have both succeeded, so a
 * failure can be retried; [commit] runs last and must not fail.
 */
public object AccountDeletionFinalizer {
    public suspend fun finish(
        prepare: suspend () -> Unit,
        persistSignedOutState: () -> Unit,
        commit: () -> Unit,
    ) {
        prepare()
        persistSignedOutState()
        commit()
    }
}

/**
 * One deletion request at a time (iOS `AccountDeletionFlight`): a second one is
 * refused before anything suspends (a token refresh included), so it can't
 * replace the proof of one already running.
 */
public class AccountDeletionFlight {
    private val inFlight = AtomicBoolean(false)

    public suspend fun <T> run(operation: suspend () -> T): T {
        if (!inFlight.compareAndSet(false, true)) {
            throw SupabaseError.AccountLifecycle("A deletion request is already running. Please wait for it to finish.")
        }
        try {
            return operation()
        } finally {
            inFlight.set(false)
        }
    }
}
