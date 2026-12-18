package com.mwbm.clearlist.core.sync

import java.security.SecureRandom
import java.util.Base64

/** One end-to-end push key and what the app records beside it (PUSH_E2E.md section 4.1). */
public class PushKeyRecord(
    /** [PushE2E.kid] of [key]. */
    public val kid: String,
    /** 32 random bytes. */
    public val key: ByteArray,
    /** Epoch milliseconds. */
    public val createdAt: Long,
    /** When a newer key took over (epoch milliseconds); null for the current key. */
    public val supersededAt: Long?,
    /** The account the key was registered for. */
    public val scope: String,
)

/** Where the keys are kept: on a device, wrapped by the Android Keystore, in a file backups never include. */
public interface PushKeyVault {
    /** Every key held. Throws when the vault can't be read now (the Keystore is unavailable). */
    public fun readAll(): List<PushKeyRecord>

    /** Replaces everything held with [records]. Throws when it can't be written. */
    public fun writeAll(records: List<PushKeyRecord>)
}

/** A vault in memory, for tests. */
public class InMemoryPushKeyVault : PushKeyVault {
    private var records: List<PushKeyRecord> = emptyList()

    override fun readAll(): List<PushKeyRecord> = records

    override fun writeAll(records: List<PushKeyRecord>) {
        this.records = records
    }
}

/**
 * The device's push keys (iOS `PushKeyRing`, ServicesPushKeys.swift; PUSH_E2E.md section 4.1): the current key, made at
 * random, and superseded ones kept for [KEEP_SUPERSEDED_MS] so alerts in flight, or arriving after the phone was off, still
 * open. A key is never logged, backed up or sent anywhere but the registration call.
 */
public class PushKeyRing(
    private val vault: PushKeyVault,
    private val clock: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    /**
     * The key to send with this registration (standard base64 of 32 bytes), or null when the vault can't keep one (the
     * device then gets today's behaviour). A new key is saved as current before it is returned, so an alert sealed the
     * moment the server has it can be opened; one that was never sent is sent next time. A new key is made when there is
     * none, [force] (a new token), another account is signed in, or the current one is [ROTATE_AFTER_MS] old.
     */
    @Synchronized
    public fun keyForRegistration(
        force: Boolean,
        scope: String,
    ): String? {
        val now = clock()
        val all =
            try {
                vault.readAll()
            } catch (_: Exception) {
                return null
            }
        val held = all.filterNot { it.supersededAt?.let { at -> now - at >= KEEP_SUPERSEDED_MS } ?: false }
        val current = held.firstOrNull { it.supersededAt == null }
        if (!shouldRotate(current, force, scope, now)) {
            // Superseded keys older than 7 days go now, not only when the next key is made.
            if (held.size != all.size) {
                try {
                    vault.writeAll(held)
                } catch (_: Exception) {
                    // Kept until the next registration.
                }
            }
            return current?.let { encode(it.key) }
        }
        val bytes = ByteArray(KEY_BYTES).also(random::nextBytes)
        val fresh = PushKeyRecord(PushE2E.kid(bytes), bytes, now, null, scope)
        val superseded = held.map { if (it === current) PushKeyRecord(it.kid, it.key, it.createdAt, now, it.scope) else it }
        return try {
            vault.writeAll(superseded + fresh)
            encode(bytes)
        } catch (_: Exception) {
            current?.let { encode(it.key) }
        }
    }

    /** The key whose kid this is, or null (no such key, or the vault can't be read). */
    @Synchronized
    public fun key(kid: String): ByteArray? =
        try {
            vault
                .readAll()
                .firstOrNull { it.kid == kid }
                ?.key
                ?.takeIf { it.size == KEY_BYTES }
        } catch (_: Exception) {
            null
        }

    /** Sign-out and account deletion: every key of this device goes. */
    @Synchronized
    public fun deleteAll() {
        try {
            vault.writeAll(emptyList())
        } catch (_: Exception) {
            // Nothing readable is nothing to leak; the next write replaces the file.
        }
    }

    /** The kids held, current first (tests and diagnostics; never the keys). */
    @Synchronized
    public fun kids(): List<String> =
        try {
            vault.readAll().sortedBy { it.supersededAt != null }.map { it.kid }
        } catch (_: Exception) {
            emptyList()
        }

    public companion object {
        public const val KEY_BYTES: Int = 32
        public const val ROTATE_AFTER_MS: Long = 30L * 24 * 3600 * 1000
        public const val KEEP_SUPERSEDED_MS: Long = 7L * 24 * 3600 * 1000

        /** The rule for making a new key. */
        public fun shouldRotate(
            current: PushKeyRecord?,
            force: Boolean,
            scope: String,
            now: Long,
        ): Boolean = current == null || force || current.scope != scope || now - current.createdAt >= ROTATE_AFTER_MS

        private fun encode(key: ByteArray): String = Base64.getEncoder().encodeToString(key)
    }
}
