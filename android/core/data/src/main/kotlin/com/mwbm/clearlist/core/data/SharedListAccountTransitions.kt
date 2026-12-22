package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.ask.AskAppliedLedger
import com.mwbm.clearlist.core.data.inbox.InboxAccountLifecycle
import com.mwbm.clearlist.core.network.AccountTransitions
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.core.sync.PushKeyRing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * What an account change means for shared lists (iOS
 * `prepareIdentityTransition` / `commitIdentityTransition`): the old account's
 * queues are written first, the list asked to open is forgotten and the shopping
 * notification goes (its rows tick the old account's lists), then the engine
 * forgets it, and once the change is complete it starts again for the new
 * account. Pass this to `AuthClient`; [engine] is read lazily because the engine
 * itself needs the `AuthClient`.
 */
public class SharedListAccountTransitions(
    private val scope: CoroutineScope,
    /** The shopping notification, which goes with the account (iOS `ShoppingActivityService.shared.endAll()`). */
    private val shoppingActivities: () -> ShoppingActivityService? = { null },
    /** Where `clearlist.openListID`, `clearlist.openBillID` and `clearlist.openSettlementID` are kept, which the change clears. */
    private val settings: AppSettings? = null,
    /** The stored travel times and call counts (their coordinates are the account's trips'), which go when the account is deleted. */
    private val travelEtas: () -> TravelEtaStore? = { null },
    /** The Smart Inbox's outbox and capture key, which go when the account is deleted (iOS `InboxStore.forget`). */
    private val inbox: () -> InboxAccountLifecycle? = { null },
    /** The end-to-end push keys, which go when the account is deleted (PUSH_E2E.md section 4.1). */
    private val pushKeys: () -> PushKeyRing? = { null },
    /** The AI scan consent record, which goes with the deleted account. */
    private val aiScanNotice: () -> AiScanNoticeStore? = { null },
    /** Where Ask ClearList keeps the approvals it applied, and the pantry is kept: both go with the deleted account. */
    private val askPrefs: () -> PreferenceStore? = { null },
    private val engine: () -> SharedListSyncEngine,
) : AccountTransitions {
    override fun prepare() {
        engine().saveBeforeAccountTransition()
        // A list or bill asked for just before the change was the old account's: the next account mustn't open it, even
        // one it can see (iOS `forgetOpenRequests`, ServicesSupabaseManager.swift `prepareIdentityTransition`). A sign-in that opens a
        // list asks for it once the change is complete (SignInFlow).
        settings?.let { stored -> scope.launch { forgetOpenRequests(stored) } }
        // Home's dismissals and most-used lists name the account's lists and items (iOS `HomeFeedStore.shared.forget()`).
        settings?.let { stored -> scope.launch { HomeFeedStore.forget(stored) } }
        shoppingActivities()?.endAll()
    }

    override suspend fun removeDeletedAccountData(scope: String) {
        engine().removeDeletedAccountData(scope)
        travelEtas()?.clear()
        inbox()?.forget(scope)
        pushKeys()?.deleteAll()
        aiScanNotice()?.forget(scope.lowercase())
        askPrefs()?.let {
            AskAppliedLedger(it, scope).forget()
            PantryStore(it, scope).forget()
        }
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

    public companion object {
        /**
         * The list and the bill a notification, widget or link asked to open: the old account's, so an account transition
         * forgets them (M7 review N8: the bill was left behind; iOS `forgetOpenRequests(in:)`,
         * ServicesSupabaseManager.swift `forgetOpenRequests`).
         */
        public suspend fun forgetOpenRequests(stored: AppSettings) {
            for (setting in listOf(
                AppSetting.OPEN_LIST_ID,
                AppSetting.OPEN_LIST_ACTION,
                AppSetting.OPEN_BILL_ID,
                AppSetting.OPEN_SETTLEMENT_ID,
                AppSetting.OPEN_GROUP_ID,
                AppSetting.INVITES_DISMISSED,
            )) {
                try {
                    stored.remove(setting)
                } catch (_: IOException) {
                    // Kept: Home drops a request it can't open after 30 s, as before; a bill's waits for its list.
                }
            }
        }
    }
}
