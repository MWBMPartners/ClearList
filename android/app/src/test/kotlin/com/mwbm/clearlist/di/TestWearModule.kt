package com.mwbm.clearlist.di

import com.mwbm.clearlist.core.data.WatchLink
import com.mwbm.clearlist.core.wear.PhoneListsContext
import com.mwbm.clearlist.core.wear.WatchMessage
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Singleton

/** A paired watch as a test sees it: the lists put for it and the answers sent to it. */
class FakeWatchLink : WatchLink {
    var paired = true
    val putLists: MutableList<PhoneListsContext> = CopyOnWriteArrayList()
    val sent: MutableList<Pair<String, WatchMessage>> = CopyOnWriteArrayList()

    override suspend fun canReachWatchApp(): Boolean = paired

    override suspend fun putLists(context: PhoneListsContext) {
        putLists += context
    }

    override suspend fun send(
        node: String,
        message: WatchMessage,
    ): Boolean {
        sent += node to message
        return true
    }
}

/** Robolectric has no Play services: the graph's watch is [FakeWatchLink]. */
@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [WearPlatformModule::class])
object TestWearModule {
    @Provides
    @Singleton
    fun fakeWatchLink(): FakeWatchLink = FakeWatchLink()

    @Provides
    fun watchLink(link: FakeWatchLink): WatchLink = link
}
