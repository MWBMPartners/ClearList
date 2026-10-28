package com.mwbm.clearlist.di

import com.mwbm.clearlist.core.data.ItemDeleteUndoFactory
import com.mwbm.clearlist.core.data.LinkedItemImports
import com.mwbm.clearlist.core.data.ListDeleterFactory
import com.mwbm.clearlist.core.data.ListLinkImports
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PendingItemDelete
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.network.AuthClient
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
    ): ListRepository = ListRepository(store, engine, auth, clock::instant)

    @Provides
    @Singleton
    fun listDeleterFactory(
        repository: ListRepository,
        @ApplicationScope writes: CoroutineScope,
    ): ListDeleterFactory = ListDeleterFactory(repository, writes)

    @Provides
    @Singleton
    fun itemDeleteUndoFactory(
        repository: ListRepository,
        pendingItemDelete: PendingItemDelete,
        @ApplicationScope writes: CoroutineScope,
    ): ItemDeleteUndoFactory = ItemDeleteUndoFactory(repository, pendingItemDelete, writes)

    /** `clearlist://addItems` adds to its list; recipe links come with recipes (M12). */
    @Provides
    @Singleton
    fun linkedItemImports(
        store: ListStore,
        repository: ListRepository,
        auth: AuthClient,
        emoji: RememberedEmoji,
        clock: Clock,
    ): LinkedItemImports = ListLinkImports(store, repository, auth, emoji, clock = clock::instant)
}
