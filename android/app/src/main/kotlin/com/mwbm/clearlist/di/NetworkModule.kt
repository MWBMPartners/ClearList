package com.mwbm.clearlist.di

import com.mwbm.clearlist.core.data.SharedListAccountTransitions
import com.mwbm.clearlist.core.featureslogic.RecipeImport
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.BarcodeLookupClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InviteTokenStore
import com.mwbm.clearlist.core.network.OkHttpRealtimeSockets
import com.mwbm.clearlist.core.network.OkHttpTransport
import com.mwbm.clearlist.core.network.OpenFoodFactsClient
import com.mwbm.clearlist.core.network.RealtimeClient
import com.mwbm.clearlist.core.network.RealtimeSocketFactory
import com.mwbm.clearlist.core.network.RecipePageFetcher
import com.mwbm.clearlist.core.network.SessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseRest
import com.mwbm.clearlist.core.network.SupabaseRpc
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import okhttp3.OkHttpClient
import java.time.Clock
import javax.inject.Singleton

/**
 * The backend clients, one of each per process as iOS has one
 * `SupabaseManager` and one realtime client. The project and its public anon
 * key come from [SupabaseConfig.PRODUCTION] (PLAN §3, API_CONTRACT §0); RLS
 * enforces access, and no service-role key is ever in the app.
 */
@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    @Provides
    @Singleton
    fun supabaseConfig(): SupabaseConfig = SupabaseConfig.PRODUCTION

    /** One connection pool for every client; realtime runs its own heartbeat, so OkHttp's pings stay off (its default). */
    @Provides
    @Singleton
    fun okHttpClient(): OkHttpClient = OkHttpClient()

    @Provides
    @Singleton
    fun authClient(
        config: SupabaseConfig,
        transport: HttpTransport,
        sessions: SessionStore,
        @ApplicationScope scope: CoroutineScope,
        transitions: SharedListAccountTransitions,
        clock: Clock,
    ): AuthClient = AuthClient(config, transport, sessions, scope, transitions, clock::instant)

    @Provides
    @Singleton
    fun supabaseRest(
        config: SupabaseConfig,
        auth: AuthClient,
        inviteTokens: InviteTokenStore,
        clock: Clock,
    ): SupabaseRest = SupabaseRest(config, auth, inviteTokens, clock::instant)

    @Provides
    @Singleton
    fun supabaseRpc(
        config: SupabaseConfig,
        auth: AuthClient,
        rest: SupabaseRest,
    ): SupabaseRpc = SupabaseRpc(config, auth, rest)

    @Provides
    @Singleton
    fun realtimeClient(
        @ApplicationScope scope: CoroutineScope,
        sockets: RealtimeSocketFactory,
        config: SupabaseConfig,
        auth: AuthClient,
    ): RealtimeClient = RealtimeClient(scope, sockets, config.url, config.anonKey) { auth.currentAccessToken }

    @Provides
    @Singleton
    fun openFoodFactsClient(transport: HttpTransport): OpenFoodFactsClient = OpenFoodFactsClient(transport)

    @Provides
    @Singleton
    fun barcodeLookupClient(transport: HttpTransport): BarcodeLookupClient = BarcodeLookupClient(transport)

    @Provides
    @Singleton
    fun recipePageFetcher(client: OkHttpClient): RecipePageFetcher = RecipePageFetcher(RecipeImport::isPublicHost, client)
}

/**
 * How every REST, auth and function call reaches the server: its own module, so tests never reach it (their graph
 * replaces it with an offline server, or a test scripts one).
 */
@Module
@InstallIn(SingletonComponent::class)
object HttpTransportModule {
    @Provides
    @Singleton
    fun httpTransport(client: OkHttpClient): HttpTransport = OkHttpTransport(client)
}

/** How the realtime client opens its socket to the server: its own module, so tests use a fake socket instead. */
@Module
@InstallIn(SingletonComponent::class)
object RealtimeSocketsModule {
    @Provides
    @Singleton
    fun realtimeSockets(client: OkHttpClient): RealtimeSocketFactory = OkHttpRealtimeSockets(client)
}
