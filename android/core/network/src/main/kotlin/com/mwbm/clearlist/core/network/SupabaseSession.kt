package com.mwbm.clearlist.core.network

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.time.Instant

/** A signed-in session (iOS `SupabaseSession`). [expiresAtEpochSecond] is local: now + `expires_in` when it arrived. */
@Serializable
public data class SupabaseSession(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtEpochSecond: Long,
    val userId: String,
) {
    val expiresAt: Instant get() = Instant.ofEpochSecond(expiresAtEpochSecond)

    /** Queues, cursors and caches are kept per account under this (lowercase user id). */
    val scope: String get() = userId.lowercase()

    override fun toString(): String = "SupabaseSession(userId=$userId, expiresAt=$expiresAt)"
}

/**
 * Durable storage for the session and any pending deletion proof, written as
 * one record (iOS keeps it in one Keychain item). The app backs it with
 * encrypted storage; it holds credentials, so it's never logged or backed up.
 */
public interface SessionStore {
    public fun loadState(): PersistedAuthState

    /** Saves the record. Throws if it couldn't be written, so a sign-in, sign-out or deletion isn't half done. */
    public fun saveState(state: PersistedAuthState)

    public fun load(): SupabaseSession? = loadState().session

    public companion object {
        // Defaults are written too: `version` marks the record, and a provider must never be read back as another.
        private val SessionJson =
            Json {
                ignoreUnknownKeys = true
                encodeDefaults = true
            }

        public fun encode(state: PersistedAuthState): String = SessionJson.encodeToString(PersistedAuthState.serializer(), state)

        /**
         * The saved record. A bare session (written before deletion proofs were
         * stored with it) is read as that session; anything unreadable means
         * signed out, not a crash.
         */
        public fun decode(saved: String): PersistedAuthState {
            val element =
                try {
                    SessionJson.parseToJsonElement(saved) as? JsonObject
                } catch (_: IllegalArgumentException) {
                    null
                } ?: return PersistedAuthState.SIGNED_OUT
            return try {
                if ("version" in element) {
                    SessionJson.decodeFromJsonElement(PersistedAuthState.serializer(), element)
                } else {
                    PersistedAuthState(SessionJson.decodeFromJsonElement(SupabaseSession.serializer(), element))
                }
            } catch (_: IllegalArgumentException) {
                PersistedAuthState.SIGNED_OUT
            }
        }
    }
}

public class InMemorySessionStore(
    session: SupabaseSession? = null,
    deletionAttempt: AccountDeletionAttempt? = null,
) : SessionStore {
    private var state = PersistedAuthState(session, deletionAttempt)

    /** Set to make the next writes fail, as a full or locked disk would. */
    public var failWrites: Boolean = false

    override fun loadState(): PersistedAuthState = state

    override fun saveState(state: PersistedAuthState) {
        if (failWrites) throw java.io.IOException("Secure storage is unavailable")
        this.state = state
    }
}
