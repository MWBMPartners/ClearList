package com.mwbm.clearlist.di

import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.data.AisleMemoryStore
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.BarcodeLookup
import com.mwbm.clearlist.core.data.CustomEmojiStore
import com.mwbm.clearlist.core.data.DateReminderStore
import com.mwbm.clearlist.core.data.GroupExpansion
import com.mwbm.clearlist.core.data.GroupRepository
import com.mwbm.clearlist.core.data.ItemDeleteUndoFactory
import com.mwbm.clearlist.core.data.LinkedItemImports
import com.mwbm.clearlist.core.data.ListDeleterFactory
import com.mwbm.clearlist.core.data.ListLinkImports
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PendingItemDelete
import com.mwbm.clearlist.core.data.PurchaseHistoryRecorder
import com.mwbm.clearlist.core.data.PurchaseHistoryStore
import com.mwbm.clearlist.core.data.ReceiptSuggestionStore
import com.mwbm.clearlist.core.data.RecipeAdoption
import com.mwbm.clearlist.core.data.RecipeImports
import com.mwbm.clearlist.core.data.RecipeLinkImports
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.SharedListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.SupabaseSharedRecipes
import com.mwbm.clearlist.core.data.TripHubRepository
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.data.UserCustomItemStore
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.data.inbox.FilingMemory
import com.mwbm.clearlist.core.data.inbox.RecipeStore
import com.mwbm.clearlist.core.data.isLinked
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomAisleMemoryStore
import com.mwbm.clearlist.core.database.RoomCustomEmojiStore
import com.mwbm.clearlist.core.database.RoomPurchaseHistoryStore
import com.mwbm.clearlist.core.database.RoomReceiptSuggestionStore
import com.mwbm.clearlist.core.database.RoomUserCustomItemStore
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.BarcodeLookupClient
import com.mwbm.clearlist.core.network.RecipePageFetcher
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.sync.PreferenceStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import java.time.Clock
import javax.inject.Singleton

/**
 * The list and item write path (SYNC_SPEC §2.9): one [ListRepository] that every screen writes through, telling
 * the sync engine after each local write, and the Undo deleters built on it. Deletions a window ends run on the
 * main-thread [ApplicationScope], where the engine is confined, so they finish even if their screen goes.
 */
@Module
@InstallIn(SingletonComponent::class)
object ListsModule {
    @Provides
    @Singleton
    fun listRepository(
        store: ListStore,
        engine: SharedListSyncEngine,
        auth: AuthClient,
        clock: Clock,
        adoption: RecipeAdoption,
        recorder: PurchaseHistoryRecorder,
        prefs: PreferenceStore,
    ): ListRepository =
        ListRepository(store, engine, auth, clock::instant, adoption::run, recorder::record, DateReminderStore(prefs)::move) { list, old ->
            FilingMemory(prefs, auth.accountScope).renamedHere(list.id.toString(), old, list.name)
        }

    /** V2's recipes stay off lists. */
    @Provides
    @Singleton
    fun recipeAdoption(
        v2: V2Switch,
        recipes: RecipeStore,
        auth: AuthClient,
    ): RecipeAdoption = RecipeAdoption(v2, recipes) { auth.accountScope }

    /** Groups: creating, filling, sharing and deleting them, and the List Rules (docs/groups/DESIGN.md §5.2). */
    @Provides
    @Singleton
    fun groupRepository(
        store: ListStore,
        repository: ListRepository,
        engine: SharedListSyncEngine,
    ): GroupRepository = GroupRepository(store, repository, engine)

    /** Which group cards Home shows collapsed, per device. */
    @Provides
    @Singleton
    fun groupExpansion(prefs: PreferenceStore): GroupExpansion = GroupExpansion(prefs)

    /** A trip's shape (holiday plan M5, design §8): stops added, moved and deleted, plans moved between stops. */
    @Provides
    @Singleton
    fun tripRepository(
        store: SharedListStore,
        engine: SharedListSyncEngine,
        auth: AuthClient,
        clock: Clock,
        deviceZone: DeviceZone,
        lists: ListRepository,
    ): TripRepository = TripRepository(store, engine, auth, clock::instant, deviceZone::current, lists::handingOver)

    /** What a trip's V2 screens read and write (API_CONTRACT §18). */
    @Provides
    @Singleton
    fun tripHubRepository(
        store: SharedListStore,
        lists: ListStore,
        engine: SharedListSyncEngine,
        auth: AuthClient,
        clock: Clock,
        deviceZone: DeviceZone,
        repository: ListRepository,
    ): TripHubRepository =
        TripHubRepository(store, lists::observeItemIdsWithPhotos, engine, auth, clock::instant, deviceZone::current, repository::editItem)

    @Provides
    @Singleton
    fun listDeleterFactory(
        repository: ListRepository,
        @ApplicationScope writes: CoroutineScope,
        trips: TripRepository,
    ): ListDeleterFactory = ListDeleterFactory(repository, writes, trips)

    @Provides
    @Singleton
    fun itemDeleteUndoFactory(
        repository: ListRepository,
        pendingItemDelete: PendingItemDelete,
        @ApplicationScope writes: CoroutineScope,
    ): ItemDeleteUndoFactory = ItemDeleteUndoFactory(repository, pendingItemDelete, writes)

    /** `clearlist://addItems` adds to its list; `clearlist://recipe` imports the shared recipe ([RecipeLinkImports]). */
    @Provides
    @Singleton
    fun linkedItemImports(
        store: ListStore,
        repository: ListRepository,
        auth: AuthClient,
        emoji: RememberedEmoji,
        recipes: RecipeLinkImports,
        clock: Clock,
    ): LinkedItemImports = ListLinkImports(store, repository, auth, emoji, recipes, clock::instant)

    /** A shared recipe's link: its ingredients into the primary list, which opens; "Couldn't Import Recipe" when it can't. */
    @Provides
    @Singleton
    fun recipeLinkImports(
        rpc: SupabaseRpc,
        rest: SupabaseRest,
        store: ListStore,
        repository: ListRepository,
        auth: AuthClient,
        settings: AppSettings,
        emoji: RememberedEmoji,
        @ApplicationScope scope: CoroutineScope,
        clock: Clock,
    ): RecipeLinkImports =
        RecipeLinkImports(SupabaseSharedRecipes(rpc, rest), store, repository, auth, settings, emoji, scope, clock::instant)

    /** More ▸ Import Recipe: a recipe page fetched safely and read, its ingredients added with the recipe kept. */
    @Provides
    @Singleton
    fun recipeImports(
        fetcher: RecipePageFetcher,
        repository: ListRepository,
        emoji: RememberedEmoji,
        clock: Clock,
    ): RecipeImports = RecipeImports(fetcher, repository, emoji, clock::instant)

    /** Purchases ticked off on this device (iOS `PurchaseHistory`), recorded as grocery items are ticked. */
    @Provides
    @Singleton
    fun purchaseHistoryStore(db: ClearlistDatabase): PurchaseHistoryStore = RoomPurchaseHistoryStore(db)

    @Provides
    @Singleton
    fun purchaseHistoryRecorder(
        store: PurchaseHistoryStore,
        clock: Clock,
        lists: ListStore,
        auth: AuthClient,
    ): PurchaseHistoryRecorder = PurchaseHistoryRecorder(store, { item -> lists.isLinked(item, auth.accountScope) }, clock::instant)

    /** Store routes learned from shopping trips, which order a list's aisles. */
    @Provides
    @Singleton
    fun aisleMemoryStore(db: ClearlistDatabase): AisleMemoryStore = RoomAisleMemoryStore(db)

    /** The items a person typed that the bank doesn't know, learned for the Quick Add chips and "Your Items". */
    @Provides
    @Singleton
    fun userCustomItemStore(db: ClearlistDatabase): UserCustomItemStore = RoomUserCustomItemStore(db)

    /** The receipts the add panel suggests from: "From receipts:" and frequently bought together. */
    @Provides
    @Singleton
    fun receiptSuggestionStore(db: ClearlistDatabase): ReceiptSuggestionStore = RoomReceiptSuggestionStore(db)

    /** The add bar's barcode scanner looks a code up on Open Food Facts (iOS `BarcodeScannerService`). */
    @Provides
    @Singleton
    fun barcodeLookup(client: BarcodeLookupClient): BarcodeLookup = BarcodeLookup(client)

    /** The emoji a person picks for an item in Item Details, remembered for its name on this device. */
    @Provides
    @Singleton
    fun customEmojiStore(
        db: ClearlistDatabase,
        clock: Clock,
    ): CustomEmojiStore = RoomCustomEmojiStore(db, clock::instant)
}
