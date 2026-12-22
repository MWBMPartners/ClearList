package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.data.DueReminders
import com.mwbm.clearlist.core.data.Geofencing
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.LocationPrompt
import com.mwbm.clearlist.core.data.LocationProvider
import com.mwbm.clearlist.core.data.LocationService
import com.mwbm.clearlist.core.data.PhotoPlaces
import com.mwbm.clearlist.core.data.StoreArrivalNotices
import com.mwbm.clearlist.core.data.StoreLocationStore
import com.mwbm.clearlist.core.data.WhenWhere
import com.mwbm.clearlist.core.database.ClearlistDatabase
import com.mwbm.clearlist.core.database.RoomStoreLocationStore
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.platform.AndroidPhotoPlaces
import com.mwbm.clearlist.core.platform.ClearlistNotifications
import com.mwbm.clearlist.core.platform.FusedLocationProvider
import com.mwbm.clearlist.core.platform.GmsGeofencing
import com.mwbm.clearlist.core.sync.PreferenceStore
import com.mwbm.clearlist.startup.StoreArrivalReceiver
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Clock
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Saved stores and their arrival alerts (iOS `LocationService.shared`): the stores on Room, the alert on Store arrival,
 * and the service over them, one per process. Where the device is and the geofences come from [LocationPlatformModule].
 */
@Module
@InstallIn(SingletonComponent::class)
object LocationModule {
    @Provides
    @Singleton
    fun locationPrompt(prefs: PreferenceStore): LocationPrompt = LocationPrompt(prefs)

    @Provides
    @Singleton
    fun storeLocationStore(db: ClearlistDatabase): StoreLocationStore = RoomStoreLocationStore(db)

    @Provides
    @Singleton
    fun storeArrivalNotices(
        @ApplicationContext context: Context,
    ): StoreArrivalNotices = StoreArrivalNotices { ClearlistNotifications.postStoreArrival(context, it) }

    /** The account is read through a [Provider], as the alert names only a list the account signed in then sees. */
    @Provides
    @Singleton
    fun locationService(
        stores: StoreLocationStore,
        provider: LocationProvider,
        geofencing: Geofencing,
        notices: StoreArrivalNotices,
        lists: ListStore,
        auth: Provider<AuthClient>,
        clock: Clock,
    ): LocationService = LocationService(stores, provider, geofencing, notices, lists::copies, { auth.get().accountScope }, clock::instant)

    /** V2: a photo's place. Play services is only reached when it is used, so tests need no replacement. */
    @Provides
    @Singleton
    fun photoPlaces(
        @ApplicationContext context: Context,
    ): PhotoPlaces = AndroidPhotoPlaces(context)

    @Provides
    @Singleton
    fun whenWhere(
        prefs: PreferenceStore,
        auth: Provider<AuthClient>,
        places: PhotoPlaces,
        reminders: Provider<DueReminders>,
        @ApplicationScope scope: CoroutineScope,
    ): WhenWhere =
        WhenWhere(prefs, { auth.get().accountScope }, places, myUserId = { auth.get().currentUserId }) {
            // [DueReminders] is used from the main thread.
            scope.launch(Dispatchers.Main) { reminders.get().refresh() }
        }
}

/**
 * Play services' fused location provider and geofences, whose entries go to [StoreArrivalReceiver]. Robolectric has no
 * Play services: the app's tests replace this module.
 */
@Module
@InstallIn(SingletonComponent::class)
object LocationPlatformModule {
    @Provides
    @Singleton
    fun locationProvider(
        @ApplicationContext context: Context,
        prompt: LocationPrompt,
    ): LocationProvider = FusedLocationProvider(context, prompt)

    @Provides
    @Singleton
    fun geofencing(
        @ApplicationContext context: Context,
    ): Geofencing = GmsGeofencing(context, StoreArrivalReceiver::class.java)
}
