package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.data.LinkPreviewCache
import com.mwbm.clearlist.core.data.LinkPreviews
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.LinkImageFetcher
import com.mwbm.clearlist.core.network.LinkPreviewReply
import com.mwbm.clearlist.core.network.SupabaseRpc
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import okhttp3.OkHttpClient
import java.time.Clock
import java.util.Locale
import javax.inject.Singleton

/**
 * Links on items (holiday plan M1): the previews every screen shares, one per process as iOS has
 * `LinkPreviews.shared` (ServicesLinkPreviewService.swift:201-212), cached in `cacheDir/link-previews` (iOS's
 * Caches folder: the system may purge it, and it's never backed up), and the guarded loader for a preview's picture.
 */
@Module
@InstallIn(SingletonComponent::class)
object LinkPreviewModule {
    /**
     * Previews from `link-preview`, asked for in the device's language (iOS `Locale.current.identifier(.bcp47)`), only
     * while signed in. A call that throws (no connection, no session) counts as offline, as on iOS.
     */
    @Provides
    @Singleton
    fun linkPreviews(
        @ApplicationScope scope: CoroutineScope,
        @ApplicationContext context: Context,
        @IoDispatcher io: CoroutineDispatcher,
        auth: AuthClient,
        rpc: SupabaseRpc,
        clock: Clock,
    ): LinkPreviews =
        LinkPreviews(
            scope = scope,
            isSignedIn = { auth.isAuthenticated },
            fetch = { link -> LinkPreviewReply.outcome(rpc.linkPreview(link, Locale.getDefault().toLanguageTag())) },
            cache = LinkPreviewCache(context.cacheDir.resolve("link-previews")),
            clock = clock::instant,
            io = io,
        )

    /** The app's one connection pool, as the recipe fetcher has it (NetworkModule). */
    @Provides
    @Singleton
    fun linkImageFetcher(client: OkHttpClient): LinkImageFetcher = LinkImageFetcher(client)
}
