package com.mwbm.clearlist.core.network

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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
 * Durable storage for the session (iOS keeps it in the Keychain). The app
 * backs it with encrypted storage; it holds credentials, so it's never logged
 * or backed up.
 */
public interface SessionStore {
    public fun load(): SupabaseSession?

    /** Saves the session, or clears it when null. Throws if it couldn't be written, so a sign-in isn't half done. */
    public fun save(session: SupabaseSession?)

    public companion object {
        private val SessionJson = Json { ignoreUnknownKeys = true }

        public fun encode(session: SupabaseSession): String = SessionJson.encodeToString(SupabaseSession.serializer(), session)

        /** Null for anything unreadable: a damaged store means signed out, not a crash. */
        public fun decode(saved: String): SupabaseSession? =
            try {
                SessionJson.decodeFromString(SupabaseSession.serializer(), saved)
            } catch (_: IllegalArgumentException) {
                null
            }
    }
}

public class InMemorySessionStore(
    private var session: SupabaseSession? = null,
) : SessionStore {
    override fun load(): SupabaseSession? = session

    override fun save(session: SupabaseSession?) {
        this.session = session
    }
}
