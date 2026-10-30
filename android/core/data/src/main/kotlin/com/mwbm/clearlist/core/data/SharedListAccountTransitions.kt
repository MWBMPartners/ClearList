package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.network.AccountTransitions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * What an account change means for shared lists (iOS
 * `prepareIdentityTransition` / `commitIdentityTransition`): the old account's
 * queues are written first and the shopping notification goes (its rows tick the
 * old account's lists), then the engine forgets it, and once the change is
 * complete it starts again for the new account. Pass this to `AuthClient`;
 * [engine] is read lazily because the engine itself needs the `AuthClient`.
 */
public class SharedListAccountTransitions(
    private val scope: CoroutineScope,
    /** The shopping notification, which goes with the account (iOS `ShoppingActivityService.shared.endAll()`). */
    private val shoppingActivities: () -> ShoppingActivityService? = { null },
    private val engine: () -> SharedListSyncEngine,
) : AccountTransitions {
    override fun prepare() {
        engine().saveBeforeAccountTransition()
        shoppingActivities()?.endAll()
    }

    override suspend fun removeDeletedAccountData(scope: String) {
        engine().removeDeletedAccountData(scope)
    }

    override fun deletionStarted() {
        engine().suspendNetworking()
    }

    /** The refused proof is gone and the account works again: catch up as on a foreground (iOS `handleScenePhaseActive`). */
    override fun deletionProofDiscarded() {
        engine().handleForeground()
    }

    /** The old account's lease is still current here, so its queues are saved under its own scope. */
    override fun commit(scope: String) {
        engine().resetForAccountTransition()
    }

    /**
     * Only now are the new lease and session in place. [scope] is the main-thread scope: on `Main.immediate` a
     * launch from the main thread runs at once, so configuring from [commit] would configure the old account.
     */
    override fun completed() {
        val current = engine()
        scope.launch { current.configure() }
    }
}
