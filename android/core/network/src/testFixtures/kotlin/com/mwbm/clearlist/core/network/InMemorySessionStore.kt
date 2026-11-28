package com.mwbm.clearlist.core.network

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
