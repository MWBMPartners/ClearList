package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.BuildConfig
import com.mwbm.clearlist.core.data.AiScanNoticeStore
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.FxRates
import com.mwbm.clearlist.core.data.InviteSharing
import com.mwbm.clearlist.core.data.NutritionCacheStore
import com.mwbm.clearlist.core.data.NutritionRepository
import com.mwbm.clearlist.core.data.PaymentLinksRepository
import com.mwbm.clearlist.core.data.PendingItemDelete
import com.mwbm.clearlist.core.data.RpcWatchCodes
import com.mwbm.clearlist.core.data.SharedBills
import com.mwbm.clearlist.core.data.SharedListAccountTransitions
import com.mwbm.clearlist.core.data.SharedListBackend
import com.mwbm.clearlist.core.data.SharedListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.SharedVotes
import com.mwbm.clearlist.core.data.ShoppingActivityService
import com.mwbm.clearlist.core.data.SupabaseSharedListBackend
import com.mwbm.clearlist.core.data.TravelEtaStore
import com.mwbm.clearlist.core.data.TripAiCache
import com.mwbm.clearlist.core.data.TripAiLocalApply
import com.mwbm.clearlist.core.data.TripAiStore
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.data.VoteCache
import com.mwbm.clearlist.core.data.VoteOutbox
import com.mwbm.clearlist.core.data.WatchCodes
import com.mwbm.clearlist.core.data.inbox.InboxAccountLifecycle
import com.mwbm.clearlist.core.data.inbox.RecipeStore
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.InviteTokenStore
import com.mwbm.clearlist.core.network.OpenFoodFactsClient
import com.mwbm.clearlist.core.network.OutgoingShare
import com.mwbm.clearlist.core.network.RealtimeClient
import com.mwbm.clearlist.core.network.SupabaseListAlertsHost
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.network.TripAiClient
import com.mwbm.clearlist.core.sync.ListAlerts
import com.mwbm.clearlist.core.sync.ListAlertsHost
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.core.sync.PushKeyRing
import com.mwbm.clearlist.core.sync.PushKeyVault
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File
import java.time.Clock
import javax.inject.Provider
import javax.inject.Singleton

/**
 * The shared-list engine and the services around it, one per process as on
 * iOS (`SharedListSyncEngine.shared`, `ListAlerts.shared`, …), all confined to
 * the main-thread [ApplicationScope]. The engine needs the auth client, whose
 * account transitions and alert host call back into the engine: those read it
 * through a [Provider], so it's made once and only when first used.
 */
@Module
@InstallIn(SingletonComponent::class)
object SyncModule {
    @Provides
    @Singleton
    fun accountTransitions(
        @ApplicationScope scope: CoroutineScope,
        engine: Provider<SharedListSyncEngine>,
        shoppingActivities: Provider<ShoppingActivityService>,
        settings: AppSettings,
        travelEtas: Provider<TravelEtaStore>,
        inbox: Provider<InboxAccountLifecycle>,
        pushKeys: Provider<PushKeyRing>,
        aiScanNotice: Provider<AiScanNoticeStore>,
        prefs: Provider<PreferenceStore>,
    ): SharedListAccountTransitions =
        SharedListAccountTransitions(
            scope,
            { shoppingActivities.get() },
            settings,
            travelEtas = { travelEtas.get() },
            inbox = { inbox.get() },
            pushKeys = { pushKeys.get() },
            aiScanNotice = { aiScanNotice.get() },
            askPrefs = { prefs.get() },
        ) {
            engine.get()
        }

    @Provides
    @Singleton
    fun sharedListBackend(
        rest: SupabaseRest,
        rpc: SupabaseRpc,
    ): SharedListBackend = SupabaseSharedListBackend(rest, rpc)

    @Provides
    @Singleton
    fun listAlertsHost(
        auth: AuthClient,
        rpc: SupabaseRpc,
        engine: Provider<SharedListSyncEngine>,
    ): ListAlertsHost = SupabaseListAlertsHost(auth, rpc) { listId -> engine.get().hasUnsentItems(listId) }

    @Provides
    @Singleton
    fun pushKeyRing(vault: PushKeyVault): PushKeyRing = PushKeyRing(vault)

    /** Android registers FCM tokens as `production` (API_CONTRACT §3.4). */
    @Provides
    @Singleton
    fun listAlerts(
        prefs: PreferenceStore,
        host: ListAlertsHost,
        @ApplicationScope scope: CoroutineScope,
        pushKeys: PushKeyRing,
    ): ListAlerts = ListAlerts(prefs, host, scope, keys = pushKeys)

    @Provides
    @Singleton
    fun sharedListSyncEngine(
        auth: AuthClient,
        backend: SharedListBackend,
        store: SharedListStore,
        prefs: PreferenceStore,
        @ApplicationScope scope: CoroutineScope,
        alerts: ListAlerts,
        realtime: RealtimeClient,
        bills: SharedBills,
        paymentLinks: PaymentLinksRepository,
        fxRates: FxRates,
        votes: SharedVotes,
        tripAi: TripAiStore,
        recipes: RecipeStore,
    ): SharedListSyncEngine =
        SharedListSyncEngine(
            auth,
            backend,
            store,
            prefs,
            scope,
            alerts,
            realtime,
            bills = bills,
            paymentLinks = paymentLinks,
            fxRates = fxRates,
            votes = votes,
            tripAi = tripAi,
            recipes = recipes,
        )

    /**
     * The Ideas board's votes (M9c §A4; iOS `SharedVotes.shared`): their read cache in `cacheDir/votes/`, their outbox in
     * `filesDir/vote-outbox.json`, on the main-thread [ApplicationScope] as the engine that feeds them.
     */
    @Provides
    @Singleton
    fun sharedVotes(
        auth: AuthClient,
        rest: SupabaseRest,
        @ApplicationScope scope: CoroutineScope,
        @ApplicationContext context: Context,
        clock: Clock,
    ): SharedVotes =
        SharedVotes(
            auth,
            rest,
            scope,
            VoteOutbox(File(context.filesDir, VoteOutbox.FILE_NAME)),
            VoteCache(File(context.cacheDir, VoteCache.DIRECTORY_NAME)),
            now = clock::instant,
        )

    /** The AI trip calls (AI trips A1; iOS `TripAIClient`). */
    @Provides
    @Singleton
    fun tripAiClient(rest: SupabaseRest): TripAiClient = TripAiClient(rest)

    /**
     * AI trip suggestions (AI trips A1; iOS `TripAIStore.shared`): their state cache in `cacheDir/trip-ai/`, on the main-thread
     * [ApplicationScope] as the engine that resets them with the account.
     */
    @Provides
    @Singleton
    fun tripAiStore(
        auth: AuthClient,
        client: TripAiClient,
        @ApplicationScope scope: CoroutineScope,
        @ApplicationContext context: Context,
        prefs: PreferenceStore,
        clock: Clock,
        localApply: Provider<TripAiLocalApply>,
    ): TripAiStore =
        TripAiStore(
            auth,
            client,
            scope,
            TripAiCache(File(context.cacheDir, TripAiCache.DIRECTORY_NAME)),
            prefs,
            clock::instant,
        ).also { store ->
            // A local trip's accepted AI suggestions become plans on this device, once each (AI trips A2; iOS `installTripAIApplier`).
            // Provider: the apply needs the trip repository, which needs the engine, which needs this store.
            store.onLocalState = { state -> scope.launch { localApply.get().applyAndRecord(state) } }
        }

    /** A local trip's accepted AI suggestions becoming plans (AI trips A1; iOS `TripAILocalApply`). */
    @Provides
    @Singleton
    fun tripAiLocalApply(
        trips: TripRepository,
        store: SharedListStore,
        auth: AuthClient,
        prefs: PreferenceStore,
    ): TripAiLocalApply = TripAiLocalApply(trips, store, auth, prefs)

    @Provides
    @Singleton
    fun nutritionRepository(
        openFoodFacts: OpenFoodFactsClient,
        store: NutritionCacheStore,
        prefs: PreferenceStore,
        clock: Clock,
    ): NutritionRepository = NutritionRepository(openFoodFacts::search, store, prefs, clock::instant)

    @Provides
    @Singleton
    fun pendingItemDelete(prefs: PreferenceStore): PendingItemDelete = PendingItemDelete(prefs)

    @Provides
    @Singleton
    fun outgoingShare(): OutgoingShare = OutgoingShare()

    /** The share sheet's invite links: their tokens on this device, and the echo held back on the app's scope. */
    @Provides
    @Singleton
    fun inviteSharing(
        tokens: InviteTokenStore,
        outgoing: OutgoingShare,
        @ApplicationScope scope: CoroutineScope,
    ): InviteSharing = InviteSharing(tokens, outgoing, scope)

    /** "Code for a Watch" in the share sheet, behind the build's `WATCH_STANDALONE` switch (off until the owner decides, DESIGN §13). */
    @Provides
    @Singleton
    fun watchCodes(rpc: SupabaseRpc): WatchCodes = RpcWatchCodes(rpc, BuildConfig.WATCH_STANDALONE)
}
