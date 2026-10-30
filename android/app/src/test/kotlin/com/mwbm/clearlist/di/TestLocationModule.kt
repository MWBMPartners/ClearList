package com.mwbm.clearlist.di

import com.mwbm.clearlist.core.data.FakeGeofencing
import com.mwbm.clearlist.core.data.FakeLocationProvider
import com.mwbm.clearlist.core.data.Geofencing
import com.mwbm.clearlist.core.data.LocationProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import javax.inject.Singleton

/**
 * Robolectric has no Play services: the graph's location access, positions and geofences are fakes a test sets
 * ([FakeLocationProvider], whose access the geofences follow as Android's do).
 */
@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [LocationPlatformModule::class])
object TestLocationModule {
    @Provides
    @Singleton
    fun fakeLocationProvider(): FakeLocationProvider = FakeLocationProvider()

    @Provides
    @Singleton
    fun fakeGeofencing(provider: FakeLocationProvider): FakeGeofencing = FakeGeofencing(provider)

    @Provides
    fun locationProvider(provider: FakeLocationProvider): LocationProvider = provider

    @Provides
    fun geofencing(geofencing: FakeGeofencing): Geofencing = geofencing
}
