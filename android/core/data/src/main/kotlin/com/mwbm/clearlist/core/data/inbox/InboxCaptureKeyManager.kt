package com.mwbm.clearlist.core.data.inbox

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.network.inbox.InboxApi
import com.mwbm.clearlist.core.network.inbox.InboxApiError
import com.mwbm.clearlist.core.network.inbox.InboxCaptureKey
import com.mwbm.clearlist.core.network.inbox.InboxCaptureKeyStore
import com.mwbm.clearlist.core.sync.PreferenceStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID

/**
 * Keeps this device's capture key alive for an account (iOS `InboxCaptureKeyManager`, ServicesInboxAPI.swift): registers on
 * sign-in (no key stored) and again when the uploader flagged a 401 ([InboxCaptureKeyFlag]), and revokes it on sign-out.
 *
 * Order after a rejection (S1-10): register, save in the [InboxCaptureKeyStore], clear the flag, then drain the outbox. The
 * flag is cleared only after the new key is saved, so the uploader never sends with a dead key.
 */
public class InboxCaptureKeyManager(
    private val api: InboxApi,
    private val keys: InboxCaptureKeyStore,
    private val flag: InboxCaptureKeyFlag,
    private val deviceId: () -> UUID,
    /** A plain device name (1 to 60 characters, no control characters), shown in the account's list of keys. */
    private val label: String = LABEL,
    /** Sends what the outbox holds (the uploader's `drain`). */
    private val drain: suspend (scope: String) -> Unit = {},
    /** The key store blocks on the Keystore, so it is used here. */
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /**
     * Whether [scope] should have a key at all (P1-L5): only once smart filing is on, or while a capture waits in its outbox, as iOS
     * registers only once smart filing is on. Someone who never opts in gets no submit credential.
     */
    private val wanted: suspend (scope: String) -> Boolean = { true },
) {
    public constructor(
        api: InboxApi,
        keys: InboxCaptureKeyStore,
        prefs: PreferenceStore,
        drain: suspend (scope: String) -> Unit,
        wanted: suspend (scope: String) -> Boolean = { true },
    ) : this(api, keys, InboxCaptureKeyFlag(prefs), { InboxDeviceId.current(prefs) }, LABEL, drain, wanted = wanted)

    public sealed interface Result {
        public data object AlreadyRegistered : Result

        public data object Registered : Result

        /** Smart filing is off and nothing waits to be sent: no key is registered. */
        public data object NotWanted : Result

        public data class Failed(
            val error: InboxApiError,
        ) : Result
    }

    /** Registers when there is no key for [scope] or the flag says the server refused it. Drains after a new key. */
    public suspend fun ensureRegistered(scope: String): Result {
        if (scope == ClearList.GUEST_SCOPE) return Result.AlreadyRegistered
        if (loadKey(scope) != null && !flag.isFlagged(scope)) return Result.AlreadyRegistered
        if (!wanted(scope)) return Result.NotWanted
        val registration =
            try {
                api.registerCaptureKey(deviceId(), label)
            } catch (e: Throwable) {
                return Result.Failed(InboxApiError.from(e))
            }
        val key = InboxCaptureKey.parse(registration.token) ?: return Result.Failed(InboxApiError.Malformed)
        try {
            withContext(io) { keys.save(key, scope) }
        } catch (_: IOException) {
            return Result.Failed(InboxApiError.Offline)
        }
        flag.clear(scope)
        drain(scope)
        return Result.Registered
    }

    /**
     * Before sign-out (the session is still valid): revokes this device's key and forgets it. The stored key goes even when the
     * server can't be reached, so the share target stops sending at once; the key then lapses at its expiry (and registering
     * again on this device revokes the old one).
     */
    public suspend fun revoke(scope: String) {
        val keyId = loadKey(scope)?.keyId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        forget(scope)
        if (keyId != null) {
            try {
                api.revokeCaptureKey(keyId)
            } catch (e: Throwable) {
                // Best effort: the key is already gone from this device. Cancellation still cancels.
                InboxApiError.from(e)
            }
        }
    }

    /** Local only: the account's key and its flag (sign-out, account deletion). */
    public suspend fun forget(scope: String) {
        withContext(io) {
            keys.delete(scope)
            flag.clear(scope)
        }
    }

    private suspend fun loadKey(scope: String): InboxCaptureKey? = withContext(io) { keys.load(scope) }

    public companion object {
        public const val LABEL: String = "Android"
    }
}
