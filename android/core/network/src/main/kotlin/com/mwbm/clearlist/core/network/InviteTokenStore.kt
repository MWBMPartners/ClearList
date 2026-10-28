package com.mwbm.clearlist.core.network

/**
 * Raw invite tokens, kept only on the device that created them: the server
 * stores a hash, so an invite made elsewhere can't be re-shared (iOS
 * `InviteTokenStore`, Keychain account `inviteToken.<id>`). The app backs it
 * with encrypted storage.
 */
public interface InviteTokenStore {
    public fun save(
        token: String,
        inviteId: String,
    )

    public fun token(inviteId: String): String?

    public fun remove(inviteId: String)

    public companion object {
        public fun key(inviteId: String): String = "inviteToken.${inviteId.lowercase()}"
    }
}

public class InMemoryInviteTokenStore : InviteTokenStore {
    private val tokens = HashMap<String, String>()

    override fun save(
        token: String,
        inviteId: String,
    ) {
        tokens[InviteTokenStore.key(inviteId)] = token
    }

    override fun token(inviteId: String): String? = tokens[InviteTokenStore.key(inviteId)]

    override fun remove(inviteId: String) {
        tokens.remove(InviteTokenStore.key(inviteId))
    }
}
