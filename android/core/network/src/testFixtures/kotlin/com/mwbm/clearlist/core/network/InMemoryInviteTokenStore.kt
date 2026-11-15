package com.mwbm.clearlist.core.network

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
