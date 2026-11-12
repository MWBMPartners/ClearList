package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.data.ServiceGate
import com.mwbm.clearlist.core.data.TravelCache
import com.mwbm.clearlist.core.data.TravelEtaStore
import com.mwbm.clearlist.core.data.TravelQuota
import com.mwbm.clearlist.core.data.WeatherCache
import com.mwbm.clearlist.core.data.WeatherStore
import com.mwbm.clearlist.core.featureslogic.WeatherRequest
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.SupabaseRpc
import com.mwbm.clearlist.core.network.WeatherMarkFetcher
import com.mwbm.clearlist.core.sync.PreferenceStore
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
 * Places, dates and weather on lists (holiday plan M4, docs/plans/designs/M4-places-weather.md §5): the forecasts every
 * screen shares, one per process as iOS has `WeatherStore.shared` (ServicesWeatherService.swift:492-504), cached in
 * `cacheDir/weather` (iOS's Caches folder: the system may purge it, and it's never backed up); Android's place search
 * over the `places` function; and the guarded loader for Apple's Weather mark. Both functions need an account, and
 * each has a device-only gate (a 503's `retryAfter`) in the sync-state preferences, which are never backed up.
 */
@Module
@InstallIn(SingletonComponent::class)
object WeatherModule {
    /** Forecasts from `weather`, only while signed in; a call that throws (no connection, no session) counts as offline. */
    @Provides
    @Singleton
    fun weatherStore(
        @ApplicationScope scope: CoroutineScope,
        @ApplicationContext context: Context,
        @IoDispatcher io: CoroutineDispatcher,
        auth: AuthClient,
        rpc: SupabaseRpc,
        prefs: PreferenceStore,
        marks: WeatherMarkFetcher,
        clock: Clock,
    ): WeatherStore =
        WeatherStore(
            scope = scope,
            fetch = { body -> rpc.weather(body) },
            isSignedIn = { auth.isAuthenticated },
            gate = ServiceGate(prefs, WeatherStore.GATE_KEY, clock::instant),
            cache = WeatherCache(context.cacheDir.resolve("weather")),
            markFetch = { url -> marks.fetch(url) },
            clock = clock::instant,
            language = { WeatherRequest.language(Locale.getDefault()) },
            io = io,
        )

    /** Find a Place: autocomplete and geocode from `places`, debounced, only while signed in. */
    @Provides
    @Singleton
    fun placeSearch(
        @ApplicationScope scope: CoroutineScope,
        auth: AuthClient,
        rpc: SupabaseRpc,
        prefs: PreferenceStore,
        clock: Clock,
    ): PlaceSearch =
        PlaceSearch(
            scope = scope,
            fetch = { body -> rpc.places(body) },
            isSignedIn = { auth.isAuthenticated },
            gate = ServiceGate(prefs, PlaceSearch.GATE_KEY, clock::instant),
            clock = clock::instant,
            language = { WeatherRequest.language(Locale.getDefault()) },
            signInChanges = auth.account,
        )

    /**
     * Travel times between plans (holiday plan M6): `places`' `eta` op, cached and counted in `cacheDir/travel` (never backed up;
     * deleted with the account), only while signed in, behind the same device-only gate as place search.
     */
    @Provides
    @Singleton
    fun travelEtaStore(
        @ApplicationScope scope: CoroutineScope,
        @ApplicationContext context: Context,
        @IoDispatcher io: CoroutineDispatcher,
        auth: AuthClient,
        rpc: SupabaseRpc,
        prefs: PreferenceStore,
        clock: Clock,
    ): TravelEtaStore {
        val directory = context.cacheDir.resolve("travel")
        return TravelEtaStore(
            scope = scope,
            fetch = { body -> rpc.places(body) },
            isSignedIn = { auth.isAuthenticated },
            gate = ServiceGate(prefs, PlaceSearch.GATE_KEY, clock::instant),
            cache = TravelCache(directory),
            quota = TravelQuota(directory),
            clock = clock::instant,
            io = io,
        )
    }

    /** The app's one connection pool, as the link image fetcher has it (NetworkModule). */
    @Provides
    @Singleton
    fun weatherMarkFetcher(client: OkHttpClient): WeatherMarkFetcher = WeatherMarkFetcher(client)
}
