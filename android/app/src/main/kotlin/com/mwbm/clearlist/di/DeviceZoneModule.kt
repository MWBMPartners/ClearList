package com.mwbm.clearlist.di

import android.content.Context
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.platform.DeviceZoneChanges
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent

/**
 * The phone's time zone and when it changes (M9b §3.3). The injected `Clock` is UTC and gives instants only; every screen that
 * needs "the phone's zone" takes [DeviceZone].
 */
@Module
@InstallIn(SingletonComponent::class)
object DeviceZoneModule {
    @Provides
    fun deviceZone(): DeviceZone = DeviceZone.system

    @Provides
    fun deviceZoneChanges(
        @ApplicationContext context: Context,
    ): DeviceZoneChanges = DeviceZoneChanges.of(context)
}
