package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.AccountTransitions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * What an account change means for shared lists (iOS
 * `prepareIdentityTransition` / `commitIdentityTransition`): the old account's
 * queues are written first, then the engine forgets it and starts again for
 * the new account. Pass this to `AuthClient`; [engine] is read lazily because
 * the engine itself needs the `AuthClient`.
 */
public class SharedListAccountTransitions(
    private val scope: CoroutineScope,
    private val engine: () -> SharedListSyncEngine,
) : AccountTransitions {
    override fun prepare() {
        engine().saveBeforeAccountTransition()
    }

    override suspend fun removeDeletedAccountData(scope: String) {
        engine().removeDeletedAccountData(scope)
    }

    override fun deletionStarted() {
        engine().suspendNetworking()
    }

    override fun commit(scope: String) {
        val current = engine()
        current.resetForAccountTransition()
        this.scope.launch { current.configure() }
    }
}
