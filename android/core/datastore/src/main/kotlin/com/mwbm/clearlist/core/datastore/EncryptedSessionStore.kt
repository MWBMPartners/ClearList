package com.mwbm.clearlist.core.datastore

import com.mwbm.clearlist.core.network.AnthropicKeyStore
import com.mwbm.clearlist.core.network.InviteTokenStore
import com.mwbm.clearlist.core.network.PersistedAuthState
import com.mwbm.clearlist.core.network.PkceVerifierStore
import com.mwbm.clearlist.core.network.SessionStore
import java.io.IOException

/**
 * The session and any pending deletion proof, as one encrypted record (iOS
 * Keychain account `supabaseSession`). Signing out writes an explicit
 * signed-out record, so an older session can never come back.
 */
public class EncryptedSessionStore(
    private val secrets: EncryptedSecretStore,
) : SessionStore {
    override fun loadState(): PersistedAuthState = secrets.get(ACCOUNT)?.let(SessionStore::decode) ?: PersistedAuthState.SIGNED_OUT

    override fun saveState(state: PersistedAuthState) {
        secrets.set(ACCOUNT, SessionStore.encode(state))
    }

    public companion object {
        public const val ACCOUNT: String = "supabaseSession"
    }
}

/**
 * The personal Anthropic key, encrypted on this device (iOS Keychain account
 * `anthropicAPIKey`). [save] throws `IOException` when it can't be stored, so
 * Settings never says "Saved" for a key that wasn't.
 */
public class EncryptedAnthropicKeyStore(
    private val secrets: EncryptedSecretStore,
) : AnthropicKeyStore {
    override val apiKey: String? get() = secrets.get(AnthropicKeyStore.ACCOUNT)

    override fun save(entered: String) {
        secrets.set(AnthropicKeyStore.ACCOUNT, AnthropicKeyStore.trimmed(entered))
    }
}

/**
 * Raw invite tokens, encrypted on the device that made them (iOS Keychain
 * account `inviteToken.<id>`). As on iOS, a token that couldn't be stored
 * only means that invite can't be shared again from here.
 */
public class EncryptedInviteTokenStore(
    private val secrets: EncryptedSecretStore,
) : InviteTokenStore {
    override fun save(
        token: String,
        inviteId: String,
    ) {
        try {
            secrets.set(InviteTokenStore.key(inviteId), token)
        } catch (_: IOException) {
            // iOS ignores a failed Keychain write here too.
        }
    }

    override fun token(inviteId: String): String? = secrets.get(InviteTokenStore.key(inviteId))

    override fun remove(inviteId: String) {
        try {
            secrets.set(InviteTokenStore.key(inviteId), null)
        } catch (_: IOException) {
            // Likewise: the stale token stays until the next removal.
        }
    }
}

/**
 * The PKCE verifier of a browser sign-in under way (Sign in with Apple on Android), encrypted like the session it
 * becomes, so a sign-in survives Android stopping the app while the browser is open. [save] throws `IOException`
 * when it can't be stored; the sign-in flow then keeps it in memory only.
 */
public class EncryptedPkceVerifierStore(
    private val secrets: EncryptedSecretStore,
) : PkceVerifierStore {
    override fun save(verifier: String?) {
        secrets.set(PkceVerifierStore.KEY, verifier)
    }

    override fun load(): String? = secrets.get(PkceVerifierStore.KEY)
}
